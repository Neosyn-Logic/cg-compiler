/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementBreak;
import com.neosyn.cg.cg.StatementContinue;
import com.neosyn.cg.cg.StatementGoto;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementReturn;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.validation.ValueRanges.Interval;
import com.neosyn.models.ir.util.ValueUtil;
import java.math.BigInteger;
import java.util.Iterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/** The values an array index takes when it is the counter of a constant-bound {@code for} loop. */
final class LoopCounterRanges {

	private final TypeContext context;

	LoopCounterRanges(TypeContext context) {
		this.context = context;
	}

	/**
	 * The values {@code i}, {@code i + C} or {@code i - C} take when {@code i} is the counter of a
	 * {@code for (i = A; i < B; i++)} (or {@code <=}) loop whose bounds are constants and whose body
	 * does not assign {@code i}; null for anything else. The loop runs i = A..B-1, so an array
	 * smaller than that is read past its end whatever the data.
	 */
	Interval loopIndexRange(CgExpression index) {
		// `i`, `i + C` or `i - C`: the counter, and the constant added to it.
		BigInteger offset = constantOffset(index);
		CgExpression base = offset == null ? index : ((ExpressionBinary) index).getLeft();
		Variable counter = ValueRanges.plainVariable(base);
		if (counter == null) {
			return null;
		}

		Interval values = counterValues(countingLoopOf(base), counter);
		return values == null ? null : values.shiftedBy(offset == null ? BigInteger.ZERO : offset);
	}

	/** The values {@code counter} takes in {@code loop}; null when the loop is not a constant-bound count up. */
	private Interval counterValues(StatementLoop loop, Variable counter) {
		if (!hasCountingHeader(loop, counter)) {
			return null;
		}

		CgExpression startExpr = startValueOf(loop, counter);
		ExpressionBinary condition = boundConditionOf(loop, counter);
		if (startExpr == null || condition == null) {
			return null;
		}

		Object start = context.evaluate(startExpr);
		Object bound = context.evaluate(condition.getRight());
		if (!ValueUtil.isInt(start) || !ValueUtil.isInt(bound) || !bodyKeepsCounter(loop, counter)) {
			return null;
		}
		return counted((BigInteger) start, (BigInteger) bound, "<".equals(condition.getOperator()));
	}

	/** A loop with a condition and a step, where the step is {@code counter++}. */
	private static boolean hasCountingHeader(StatementLoop loop, Variable counter) {
		boolean hasCondition = loop != null && loop.getCondition() != null && loop.getAfter() != null;
		return hasCondition && isPlainIncrement(loop.getAfter(), counter);
	}

	/** The values from {@code first} up to {@code bound}, excluded when {@code strict}; null if the loop never runs. */
	private static Interval counted(BigInteger first, BigInteger bound, boolean strict) {
		BigInteger last = strict ? bound.subtract(BigInteger.ONE) : bound;
		return last.compareTo(first) < 0 ? null : new Interval(first, last);
	}

	/** C of `x + C` or `x - C` (negated for `-`), else null. */
	private BigInteger constantOffset(CgExpression index) {
		if (!(index instanceof ExpressionBinary binary)) {
			return null;
		}

		Object constant = binary.getRight() == null ? null : context.evaluate(binary.getRight());
		boolean isPlus = "+".equals(binary.getOperator());
		boolean isPlusOrMinus = isPlus || "-".equals(binary.getOperator());
		if (!isPlusOrMinus || !ValueUtil.isInt(constant)) {
			return null;
		}
		return isPlus ? (BigInteger) constant : ((BigInteger) constant).negate();
	}

	/**
	 * The {@code for} loop whose body holds {@code base}; null when there is none, or when an
	 * {@code if} or {@code ?:} in between guards the access (a guard such as {@code if (t < 63) { W[t + 1] }}
	 * narrows the range, so no claim is made).
	 */
	private static StatementLoop countingLoopOf(CgExpression base) {
		for (EObject o = base.eContainer(); o != null; o = o.eContainer()) {
			if (o instanceof StatementIf || o instanceof ExpressionIf) {
				return null;
			}
			if (o instanceof StatementLoop loop && loop.getInit() != null && loop.getBody() != null
					&& EcoreUtil.isAncestor(loop.getBody(), base)) {
				return loop;
			}
		}
		return null;
	}

	/** {@code i++} is the only step recognised. */
	private static boolean isPlainIncrement(StatementAssign after, Variable counter) {
		return "++".equals(after.getOp()) && ValueRanges.plainVariable(after.getTarget()) == counter;
	}

	/** The initial value in {@code int i = A} or {@code i = A}, else null. */
	private static CgExpression startValueOf(StatementLoop loop, Variable counter) {
		if (loop.getInit() instanceof StatementVariable declaration) {
			CgExpression start = null;
			for (Variable declared : declaration.getVariables()) {
				if (declared == counter) {
					start = declared.getValue();
				}
			}
			return start;
		}
		if (loop.getInit() instanceof StatementAssign init && "=".equals(init.getOp())
				&& ValueRanges.plainVariable(init.getTarget()) == counter) {
			return init.getValue();
		}
		return null;
	}

	/** The loop condition when it reads {@code i < B} or {@code i <= B}, else null. */
	private static ExpressionBinary boundConditionOf(StatementLoop loop, Variable counter) {
		if (!(loop.getCondition() instanceof ExpressionBinary condition)) {
			return null;
		}

		boolean isLessOrLessEqual = "<".equals(condition.getOperator()) || "<=".equals(condition.getOperator());
		return isLessOrLessEqual && ValueRanges.plainVariable(condition.getLeft()) == counter ? condition : null;
	}

	/**
	 * Whether the body leaves the counter alone and always reaches the access: a body that assigns the
	 * counter breaks the arithmetic, and a jump (continue, break, return, goto) may skip the access for
	 * some counter values.
	 */
	private static boolean bodyKeepsCounter(StatementLoop loop, Variable counter) {
		for (Iterator<EObject> it = loop.getBody().eAllContents(); it.hasNext();) {
			EObject o = it.next();
			boolean isJump = o instanceof StatementContinue || o instanceof StatementBreak
					|| o instanceof StatementReturn || o instanceof StatementGoto;
			if (isJump) {
				return false;
			}
			if (o instanceof StatementAssign assign && ValueRanges.plainVariable(assign.getTarget()) == counter) {
				return false;
			}
		}
		return true;
	}
}
