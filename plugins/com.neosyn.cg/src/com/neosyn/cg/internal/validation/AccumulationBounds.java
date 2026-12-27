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
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.validation.ValueRanges.Interval;
import com.neosyn.models.ir.TypeInt;
import java.math.BigInteger;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;

/** Decides whether an accumulator such as {@code acc = acc + x} provably stays inside the range of its type. */
final class AccumulationBounds {

	private static final String ADD_ASSIGN = "+=";

	private final TypeContext context;

	private final ValueRanges ranges;

	AccumulationBounds(TypeContext context, ValueRanges ranges) {
		this.context = context;
		this.ranges = ranges;
	}

	/**
	 * Whether {@code acc = acc + x} is provably bounded by the target's range, so the wrap warning stays
	 * silent for it. The rule is conservative: {@code acc} is a local declared with a constant initial
	 * value, and every write to it in its block is {@code acc = const}, {@code acc = acc + x} or
	 * {@code acc += x} (x a different expression) whose enclosing loops up to the block are all
	 * constant-bound {@code for} loops. The bound is the largest initial value plus (trips * the range of
	 * x) for each accumulation. Anything else (a field, a {@code while}, a {@code ++}, a second kind of
	 * write) keeps the warning.
	 */
	boolean isBounded(StatementAssign assign, TypeInt target) {
		Variable accumulator = accumulatorOf(assign);
		if (accumulator == null) {
			return false;
		}

		// The accumulator is a plain local of a block, not of a loop header.
		EObject scope = accumulator.eContainer().eContainer();
		if (scope == null || scope instanceof StatementLoop) {
			return false;
		}

		Interval initial = ranges.range(accumulator.getValue());
		if (initial == null || !ranges.isConstant(accumulator.getValue())) {
			return false;
		}

		Interval reachable = reachableRange(accumulator, scope, initial);
		return reachable != null && reachable.isInside(ValueRanges.rangeOf(target));
	}

	/** The local scalar variable {@code assign} accumulates into, or null when it is not such an accumulation. */
	private static Variable accumulatorOf(StatementAssign assign) {
		if (assign.getTarget() == null || assign.getTarget().getSource() == null
				|| !assign.getTarget().getIndexes().isEmpty()) {
			return null;
		}

		Variable variable = assign.getTarget().getSource().getVariable();
		boolean initializedLocalScalar = variable != null && variable.eContainer() instanceof StatementVariable
				&& variable.getValue() != null && variable.getDimensions().isEmpty();
		return initializedLocalScalar && addend(assign, variable) != null ? variable : null;
	}

	/**
	 * The values the accumulator can reach through every write in {@code scope}; null when a write is not
	 * a reset to a constant or a bounded accumulation.
	 */
	private Interval reachableRange(Variable accumulator, EObject scope, Interval initial) {
		LoopTripCounter loops = new LoopTripCounter(context.instantiator(), context.entity());
		Interval base = initial;
		Interval added = Interval.of(BigInteger.ZERO);
		for (StatementAssign write : EcoreUtil2.eAllOfType(scope, StatementAssign.class)) {
			if (write.getTarget() == null || write.getTarget().getSource() == null
					|| write.getTarget().getSource().getVariable() != accumulator) {
				continue;
			}

			CgExpression step = addend(write, accumulator);
			if (step == null) {
				// The only other write allowed is a reset to a constant.
				boolean resetToConstant = "=".equals(write.getOp()) && write.getValue() != null
						&& ranges.isConstant(write.getValue());
				if (!resetToConstant) {
					return null;
				}
				base = base.union(ranges.range(write.getValue()));
				continue;
			}

			Interval stepRange = ranges.range(step);
			BigInteger trips = tripsOf(write, scope, loops);
			if (stepRange == null || trips == null) {
				return null;
			}
			// Only the growth counts: a negative step never helps stay inside the range.
			BigInteger lowest = trips.multiply(stepRange.low().min(BigInteger.ZERO));
			BigInteger highest = trips.multiply(stepRange.high().max(BigInteger.ZERO));
			added = added.plus(new Interval(lowest, highest));
		}
		return base.plus(added);
	}

	/** How many times {@code write} runs per entry into {@code scope}; null when a loop has no constant bound. */
	private static BigInteger tripsOf(StatementAssign write, EObject scope, LoopTripCounter loops) {
		BigInteger trips = BigInteger.ONE;
		for (EObject o = write.eContainer(); o != null && o != scope; o = o.eContainer()) {
			if (o instanceof StatementLoop loop) {
				long count = loops.constantTrips(loop);
				if (count < 0) {
					return null;
				}
				trips = trips.multiply(BigInteger.valueOf(count));
			}
		}
		return trips;
	}

	/** Returns the x of `v = v + x`, `v = x + v` or `v += x` where x does not read v; null for any other write. */
	private static CgExpression addend(StatementAssign write, Variable variable) {
		boolean indexedTarget = write.getTarget() != null && !write.getTarget().getIndexes().isEmpty();
		if (write.getValue() == null || write.getOp() == null || indexedTarget) {
			return null;
		}

		CgExpression x = addendCandidate(write, variable);
		if (x == null) {
			return null;
		}

		for (ExpressionVariable ref : EcoreUtil2.eAllOfType(x, ExpressionVariable.class)) {
			if (ref.getSource() != null && ref.getSource().getVariable() == variable) {
				return null;
			}
		}
		return readsVariable(x, variable) ? null : x;
	}

	/** The other operand of `v += x`, `v = v + x` or `v = x + v`; null for any other shape. */
	private static CgExpression addendCandidate(StatementAssign write, Variable variable) {
		if (ADD_ASSIGN.equals(write.getOp())) {
			return write.getValue();
		}

		boolean plainSum = "=".equals(write.getOp()) && write.getValue() instanceof ExpressionBinary sum
				&& "+".equals(sum.getOperator());
		if (!plainSum) {
			return null;
		}

		ExpressionBinary sum = (ExpressionBinary) write.getValue();
		if (ChainDepthChecker.pathOps(sum.getLeft(), variable) == 0 && sum.getLeft() instanceof ExpressionVariable) {
			return sum.getRight();
		}
		if (ChainDepthChecker.pathOps(sum.getRight(), variable) == 0 && sum.getRight() instanceof ExpressionVariable) {
			return sum.getLeft();
		}
		return null;
	}

	/** Whether {@code x} is a bare reference to {@code variable}. */
	private static boolean readsVariable(CgExpression x, Variable variable) {
		return x instanceof ExpressionVariable ref && ref.getSource() != null
				&& ref.getSource().getVariable() == variable;
	}
}
