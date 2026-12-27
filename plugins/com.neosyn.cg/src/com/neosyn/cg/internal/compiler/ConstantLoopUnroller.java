/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.internal.TransformerUtil.getStartLine;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgFactory;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionBoolean;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.AstUtil;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.ValueUtil;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * Unrolls a {@code for} loop with a constant trip count into straight-line IR, so it lowers to
 * synthesizable Verilog. The init value, the condition and the step must all evaluate to compile-time
 * constants (the loop variable being the only "moving" symbol), the trip count must be at most
 * {@link #MAX_UNROLL}, and the body must not reassign the loop variable. Anything else (a data-dependent
 * bound or step, a {@code while}, an oversized trip count) is left to the {@code while} lowering.
 */
final class ConstantLoopUnroller {

	/** Hard cap on the number of iterations a constant loop is unrolled into. */
	private static final int MAX_UNROLL = 1024;

	/** The loop variable and its constant start value. */
	private record Counter(Variable variable, BigInteger start) {
	}

	private final IrBuilder builder;

	/** Emits a statement of the loop into the IR; the function transformer's own dispatch. */
	private final Consumer<EObject> emit;

	ConstantLoopUnroller(IrBuilder builder, Consumer<EObject> emit) {
		this.builder = builder;
		this.emit = emit;
	}

	/**
	 * Unrolls {@code loop} when it is a constant-bound {@code for}: the loop variable is declared (through
	 * the original init), then bound to each constant value in turn and the body is re-emitted. Returns
	 * false when any condition does not hold, so the caller falls back to the {@code while} lowering.
	 */
	boolean tryUnroll(StatementLoop loop) {
		// A `while` reuses StatementLoop with no init or step, and is not unrollable here.
		boolean hasForShape = loop.getInit() != null && loop.getAfter() != null && loop.getCondition() != null
				&& loop.getBody() != null;

		// A loop that contains a break or continue is FSM-lowered by the scheduler, which owns them:
		// unrolling would re-emit the control statement into a transformer that cannot lower it. The
		// scheduler already forces such loops to be non-simple, so this is defence in depth.
		if (!hasForShape || CgUtil.loopSubtreeHasLoopControl(loop)) {
			return false;
		}

		Counter counter = counterOf(loop.getInit());
		if (counter == null) {
			return false;
		}

		// The step must assign the loop variable, and the body must leave it alone.
		StatementAssign after = loop.getAfter();
		boolean stepsCounter = after.getTarget() != null && after.getTarget().getIndexes().isEmpty()
				&& after.getTarget().getSource().getVariable() == counter.variable();
		if (!stepsCounter || bodyWritesVariable(loop.getBody(), counter.variable())) {
			return false;
		}

		Optional<List<BigInteger>> values = tripValues(loop, counter, AstUtil.getAssignValue(after));
		return values.isPresent() && emitIterations(loop, counter.variable(), values.get());
	}

	/** The loop variable and its constant start value, from {@code int i = A} or {@code i = A}; else null. */
	private Counter counterOf(EObject init) {
		Variable variable;
		BigInteger start;
		if (init instanceof StatementVariable declaration) {
			boolean singleVariable = declaration.getVariables().size() == 1;
			if (!singleVariable) {
				return null;
			}
			variable = declaration.getVariables().get(0);
			start = asInt(evalConst(variable.getValue(), null, null));
		} else if (init instanceof StatementAssign assign) {
			if (!"=".equals(assign.getOp()) || !assign.getTarget().getIndexes().isEmpty()) {
				return null;
			}
			variable = assign.getTarget().getSource().getVariable();
			start = asInt(evalConst(assign.getValue(), null, null));
		} else {
			return null;
		}
		return variable == null || start == null ? null : new Counter(variable, start);
	}

	/** The values of the loop variable at each iteration; empty when any of them is not a provable constant. */
	private Optional<List<BigInteger>> tripValues(StatementLoop loop, Counter counter, CgExpression stepExpr) {
		List<BigInteger> values = new ArrayList<>();
		BigInteger current = counter.start();
		while (true) {
			Object condition = evalConst(loop.getCondition(), counter.variable(), current);
			if (!(condition instanceof Boolean keepGoing)) {
				// The condition is not provably constant: give up.
				return Optional.empty();
			}
			if (!keepGoing) {
				return Optional.of(values);
			}
			if (values.size() >= MAX_UNROLL) {
				// Too large, or never ends: fall back to a while.
				return Optional.empty();
			}

			values.add(current);
			BigInteger next = asInt(evalConst(stepExpr, counter.variable(), current));
			if (next == null) {
				// The step is not provably constant: give up.
				return Optional.empty();
			}
			current = next;
		}
	}

	/** Declares the loop variable, then emits the body once per iteration with the variable bound to its value. */
	private boolean emitIterations(StatementLoop loop, Variable loopVar, List<BigInteger> values) {
		emit.accept(loop.getInit());
		Var loopVarIr = builder.getMapping(loopVar);
		if (loopVarIr == null) {
			return false;
		}

		int lineNumber = getStartLine(loop);
		for (BigInteger value : values) {
			ExpressionInteger literal = CgFactory.eINSTANCE.createExpressionInteger();
			literal.setValue(value);
			builder.storeExpr(lineNumber, loopVarIr, Collections.emptyList(), literal);
			emit.accept(loop.getBody());
		}
		return true;
	}

	/**
	 * Evaluates {@code expr} to a compile-time constant. The single variable {@code loopVar} (when non-null)
	 * resolves to {@code loopVal}; every other variable must itself be a constant (resolved through the
	 * instantiator). Returns a {@link BigInteger} or {@link Boolean}, or {@code null} when the expression is
	 * not a compile-time constant.
	 */
	private Object evalConst(CgExpression expr, Variable loopVar, BigInteger loopVal) {
		if (expr == null) {
			return null;
		}

		Object literal = literalValue(expr);
		if (literal != null) {
			return literal;
		}
		if (expr instanceof ExpressionVariable variable) {
			return evalVariable(variable, loopVar, loopVal);
		}
		if (expr instanceof ExpressionUnary || expr instanceof ExpressionBinary || expr instanceof ExpressionIf) {
			return evalOperation(expr, loopVar, loopVal);
		}
		if (expr instanceof ExpressionCast cast) {
			// The synthetic step expression (`k++` becomes `(T)(k + 1)`) wraps the arithmetic in a cast;
			// evaluate through it. The trip-count cap guards against an unmodelled wrap turning into a
			// runaway unroll.
			return evalConst(cast.getExpression(), loopVar, loopVal);
		}

		// Anything else (a function call, a list...): try a pure constant evaluation.
		return builder.instantiator.evaluate(builder.entity, expr);
	}

	/** The value of a unary, binary or {@code ?:} expression whose operands are constants. */
	private Object evalOperation(CgExpression expr, Variable loopVar, BigInteger loopVal) {
		if (expr instanceof ExpressionUnary unary) {
			Object value = evalConst(unary.getExpression(), loopVar, loopVal);
			return value == null ? null : ValueUtil.compute(OpUnary.getOperator(unary.getOperator()), value);
		}
		if (expr instanceof ExpressionBinary binary) {
			return evalBinary(binary, loopVar, loopVal);
		}

		ExpressionIf conditional = (ExpressionIf) expr;
		Object condition = evalConst(conditional.getCondition(), loopVar, loopVal);
		if (!(condition instanceof Boolean chosen)) {
			return null;
		}
		return evalConst(chosen ? conditional.getThen() : conditional.getElse(), loopVar, loopVal);
	}

	private static Object literalValue(CgExpression expr) {
		if (expr instanceof ExpressionInteger integer) {
			return integer.getValue();
		}
		return expr instanceof ExpressionBoolean bool ? (Object) bool.isValue() : null;
	}

	private Object evalVariable(ExpressionVariable expr, Variable loopVar, BigInteger loopVal) {
		Variable variable = expr.getSource() == null ? null : expr.getSource().getVariable();
		boolean bare = expr.getIndexes().isEmpty() && expr.getMembers().isEmpty() && expr.getParameters().isEmpty()
				&& expr.getPropertyName() == null;
		if (loopVar != null && variable == loopVar && bare) {
			return loopVal;
		}
		return builder.instantiator.evaluate(builder.entity, expr);
	}

	private Object evalBinary(ExpressionBinary binary, Variable loopVar, BigInteger loopVal) {
		Object left = evalConst(binary.getLeft(), loopVar, loopVal);
		Object right = evalConst(binary.getRight(), loopVar, loopVal);
		if (left == null || right == null) {
			return null;
		}
		return ValueUtil.compute(left, OpBinary.getOperator(binary.getOperator()), right);
	}

	private static BigInteger asInt(Object value) {
		return value instanceof BigInteger integer ? integer : null;
	}

	/** Returns true if any assignment inside {@code body} targets {@code variable}. */
	private static boolean bodyWritesVariable(EObject body, Variable variable) {
		Iterator<EObject> it = EcoreUtil.getAllContents(body, true);
		while (it.hasNext()) {
			if (it.next() instanceof StatementAssign assign && assigns(assign, variable)) {
				return true;
			}
		}
		return false;
	}

	private static boolean assigns(StatementAssign assign, Variable variable) {
		return assign.getOp() != null && assign.getTarget() != null && assign.getTarget().getSource() != null
				&& assign.getTarget().getSource().getVariable() == variable;
	}
}
