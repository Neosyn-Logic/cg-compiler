/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;
import java.math.BigInteger;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;

/**
 * Counts the iterations of {@code for} loops with constant bounds, as the loop unroller would.
 */
class LoopTripCounter {

	/** The unroller gives up beyond this many iterations. */
	private static final int MAX_UNROLL = 1024;

	private final IInstantiator instantiator;

	private final Entity entity;

	LoopTripCounter(IInstantiator instantiator, Entity entity) {
		this.instantiator = instantiator;
		this.entity = entity;
	}

	/**
	 * Iterations the unrolled loops around {@code node} run in one cycle (the product of their
	 * trip counts, 1 when none), and their loop variables in {@code loopVars}. -1 when an enclosing
	 * loop is unrolled but its trip count cannot be told here.
	 */
	long enclosingTrips(EObject node, List<Variable> loopVars) {
		long product = 1;
		for (EObject o = node.eContainer(); o != null && !(o.eContainer() instanceof VarDecl); o = o.eContainer()) {
			if (!(o instanceof StatementLoop) || o == node) {
				continue;
			}
			StatementLoop loop = (StatementLoop) o;
			if (loop.getInit() == null || !CgUtil.isLoopSimple(instantiator, entity, loop)
					|| CgUtil.loopSubtreeHasLoopControl(loop)) {
				continue; // a while loop, or one the scheduler spreads over several cycles
			}
			Variable loopVar = loopVariable(loop);
			long trips = tripCount(loop, loopVar);
			if (loopVar == null || trips < 0) {
				return -1;
			}
			loopVars.add(loopVar);
			product *= trips;
		}
		return product;
	}

	/**
	 * Trips of one loop that the unroller flattens into a single cycle; 0 for a loop that is not
	 * (a fence, idle, break or continue inside, or a while loop); -1 when it is but cannot be counted.
	 */
	long unrolledTrips(StatementLoop loop) {
		if (loop.getInit() == null || !CgUtil.isLoopSimple(instantiator, entity, loop)
				|| CgUtil.loopSubtreeHasLoopControl(loop)) {
			return 0;
		}
		return tripCount(loop, loopVariable(loop));
	}

	/**
	 * Iterations of a {@code for} loop with constant bounds, whether or not it is unrolled; -1 for a
	 * {@code while}, a loop with any other shape, or one whose body assigns its own counter.
	 */
	long constantTrips(StatementLoop loop) {
		Variable v = loop.getInit() == null ? null : loopVariable(loop);
		if (v == null) {
			return -1;
		}
		for (StatementAssign a : EcoreUtil2.eAllOfType(loop.getBody(), StatementAssign.class)) {
			boolean assignsLoopVar = a.getTarget() != null && a.getTarget().getSource() != null
					&& a.getTarget().getSource().getVariable() == v;
			if (assignsLoopVar) {
				return -1;
			}
		}
		return tripCount(loop, v);
	}

	private static Variable loopVariable(StatementLoop loop) {
		if (loop.getInit() instanceof StatementVariable) {
			List<Variable> vars = ((StatementVariable) loop.getInit()).getVariables();
			return vars.size() == 1 ? vars.get(0) : null;
		}
		if (loop.getInit() instanceof StatementAssign) {
			StatementAssign assign = (StatementAssign) loop.getInit();
			return assign.getTarget() == null || assign.getTarget().getSource() == null ? null
					: assign.getTarget().getSource().getVariable();
		}
		return null;
	}

	/**
	 * Trip count of {@code for (v = a; v OP b; v++ / v-- / v += c / v -= c)} with constant a, b and
	 * c; -1 for any other shape or more than {@value #MAX_UNROLL} iterations.
	 */
	private long tripCount(StatementLoop loop, Variable loopVar) {
		if (loopVar == null || loop.getAfter() == null || !(loop.getCondition() instanceof ExpressionBinary)) {
			return -1;
		}

		CgExpression startExpr = loop.getInit() instanceof StatementVariable ? loopVar.getValue()
				: ((StatementAssign) loop.getInit()).getValue();
		BigInteger start = asInt(startExpr);
		BigInteger step = loopStep(loop.getAfter(), loopVar);
		if (start == null || step == null || step.signum() == 0) {
			return -1;
		}

		// The condition must compare the loop variable itself with a constant.
		ExpressionBinary cond = (ExpressionBinary) loop.getCondition();
		if (!isPlainReferenceTo(cond.getLeft(), loopVar)) {
			return -1;
		}
		BigInteger bound = asInt(cond.getRight());
		if (bound == null) {
			return -1;
		}

		// Count by running the loop; the unroller gives up past MAX_UNROLL anyway.
		String cmp = cond.getOperator();
		long trips = 0;
		BigInteger current = start;
		while (holds(cmp, current, bound)) {
			trips++;
			if (trips > MAX_UNROLL) {
				return -1;
			}
			current = current.add(step);
		}
		return isOrderingOrInequality(cmp) ? trips : -1;
	}

	private static boolean isOrderingOrInequality(String cmp) {
		return "<".equals(cmp) || "<=".equals(cmp) || ">".equals(cmp) || ">=".equals(cmp) || "!=".equals(cmp);
	}

	private static boolean isPlainReferenceTo(CgExpression expr, Variable variable) {
		if (!(expr instanceof ExpressionVariable)) {
			return false;
		}
		ExpressionVariable ref = (ExpressionVariable) expr;
		return ref.getSource().getVariable() == variable && ref.getIndexes().isEmpty();
	}

	/** The constant step of the loop's {@code after} statement ({@code v++}, {@code v -= 2}, ...), or null. */
	private BigInteger loopStep(StatementAssign after, Variable loopVar) {
		boolean updatesLoopVar = after.getTarget() != null && after.getTarget().getSource() != null
				&& after.getTarget().getSource().getVariable() == loopVar;
		if (!updatesLoopVar) {
			return null;
		}

		String op = after.getOp();
		if ("++".equals(op)) {
			return BigInteger.ONE;
		}
		if ("--".equals(op)) {
			return BigInteger.ONE.negate();
		}

		BigInteger amount = asInt(after.getValue());
		if (amount == null) {
			return null;
		}
		if ("+=".equals(op)) {
			return amount;
		}
		return "-=".equals(op) ? amount.negate() : null;
	}

	private static boolean holds(String cmp, BigInteger a, BigInteger b) {
		return switch (cmp) {
			case "<" -> a.compareTo(b) < 0;
			case "<=" -> a.compareTo(b) <= 0;
			case ">" -> a.compareTo(b) > 0;
			case ">=" -> a.compareTo(b) >= 0;
			case "!=" -> a.compareTo(b) != 0;
			default -> false;
		};
	}

	private BigInteger asInt(CgExpression expr) {
		if (expr == null) {
			return null;
		}
		Object value = instantiator.evaluate(entity, expr);
		return value instanceof BigInteger ? (BigInteger) value : null;
	}
}
