/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.ERR_DIV_MOD_NOT_CONST_POW_Of_TWO;
import static com.neosyn.cg.validation.IssueCodes.ERR_IDLE_NOT_CONST;
import static com.neosyn.cg.validation.IssueCodes.ERR_SHIFT_NOT_CONST;
import static com.neosyn.cg.validation.IssueCodes.ERR_SIZEOF_NOT_CONST;
import static java.math.BigInteger.ZERO;
import static org.eclipse.xtext.EcoreUtil2.getContainerOfType;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementIdle;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.util.ValueUtil;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/** Checks the places where the language wants a compile-time constant: divisors, shifts, idle counts and sizeof. */
final class ConstantOperandChecker extends Checker {

	private final TypeContext context;

	ConstantOperandChecker(ValidationMessageAcceptor acceptor, TypeContext context) {
		super(acceptor);
		this.context = context;
	}

	/**
	 * When the operator is {@code /}, {@code %}, {@code <<} or {@code >>}, and the expression is not in the
	 * initialization of a state variable, checks that the right operand is constant.
	 */
	void checkExprBinaryHasConstantRightOperand(ExpressionBinary expr) {
		Variable var = getContainerOfType(expr, Variable.class);
		// These operators are allowed in the initialization of state variables. NOT in a function, though: a
		// function is a Variable in a VarDecl too, and skipping it would let `t = x >> n;`, `y.write(x / n)`
		// and `return x << n;` build with no message and fail later in the transform with no line.
		if (var != null && var.eContainer() instanceof VarDecl && !CgUtil.isFunction(var)) {
			return;
		}

		String op = expr.getOperator();
		if ("/".equals(op) || "%".equals(op)) {
			checkDivisor(expr, op);
		} else if ("<<".equals(op) || ">>".equals(op)) {
			checkShiftAmount(expr, op);
		}
	}

	private void checkDivisor(ExpressionBinary expr, String op) {
		Object value = context.evaluate(expr.getRight());
		if (!ValueUtil.isInt(value)) {
			error("The right operand of operator " + op + " must be a compile-time constant"
					+ " (use the std.math.Divide built-in for a variable divisor)", expr, null,
					ERR_DIV_MOD_NOT_CONST_POW_Of_TWO);
			return;
		}

		// Any positive constant is synthesizable: a power of two lowers to a shift or a mask, every other
		// divisor to a reciprocal multiply. Only zero and negative divisors are rejected.
		if (((BigInteger) value).signum() <= 0) {
			error("The right operand of operator " + op + " must be a positive constant", expr, null,
					ERR_DIV_MOD_NOT_CONST_POW_Of_TWO);
		}
	}

	private void checkShiftAmount(ExpressionBinary expr, String op) {
		Object value = context.evaluate(expr.getRight());
		if (!ValueUtil.isInt(value)) {
			error("The right operand of operator " + op + " must be a compile-time constant "
					+ "(a variable shift amount is not directly synthesizable — mux the input "
					+ "across the constant power-of-two shifts, i.e. a barrel shifter)", expr, null,
					ERR_SHIFT_NOT_CONST);
		}
	}

	/** Checks the number of cycles of an {@code idle} is a constant greater than zero. */
	void checkIdle(StatementIdle idle) {
		CgExpression numCycles = idle.getNumCycles();
		Object value = context.evaluate(numCycles);
		if (!ValueUtil.isInt(value) || readsNonConstant(numCycles)) {
			error("Illegal idle: the number of cycles must be a compile-time constant (a literal or a "
					+ "const parameter). A run-time count would wait one cycle; to wait a computed "
					+ "number of cycles, count down: `while (k != 0) { k = k - 1; }`",
					numCycles, null, ERR_IDLE_NOT_CONST);
		} else if (!ValueUtil.isTrue(ValueUtil.gt(value, ZERO))) {
			error("Illegal idle: the number of cycles must be greater than zero", numCycles, null,
					ERR_IDLE_NOT_CONST);
		}
	}

	/**
	 * Checks {@code sizeof(v)} of a variable. sizeof gives the number of bits to represent a CONSTANT; the
	 * transform evaluates it and crashed on a variable, and a task state variable was silently folded to its
	 * initial value. {@code sizeof(arr)} and {@code sizeof(arr[i])} of an ARRAY stay legal: the evaluator
	 * answers them from the array's type.
	 */
	void checkSizeof(ExpressionUnary expression, CgExpression subExpr) {
		if (isArrayVariable(subExpr) || !readsNonConstant(subExpr)) {
			return;
		}

		INode node = NodeModelUtils.findActualNodeFor(subExpr);
		String text = node == null ? null : NodeModelUtils.getTokenText(node);
		String what = text == null || text.isEmpty() ? "its argument" : "`" + text.trim() + "`";
		String verb = subExpr instanceof ExpressionVariable ? " is a variable" : " reads a variable";
		error("sizeof needs a compile-time constant; " + what + verb + " (sizeof(x) gives the "
				+ "number of bits to represent the constant x; it is not C's size of a type)",
				expression, null, INSIGNIFICANT_INDEX, ERR_SIZEOF_NOT_CONST);
	}

	private boolean isArrayVariable(CgExpression expression) {
		if (!(expression instanceof ExpressionVariable variable) || variable.getSource() == null
				|| variable.getSource().getVariable() == null || variable.getSource().getVariable().eIsProxy()) {
			return false;
		}

		Type type = context.typeOf(variable.getSource());
		return type != null && type.isArray();
	}

	/**
	 * Whether the expression reads a variable that is not a constant. The evaluator folds a task STATE
	 * variable to its initial value, so `u8 i = 1; ... idle(i & 3);` would evaluate to 1 and pass, while the
	 * hardware waited one cycle and the source promised 0 to 3.
	 */
	private boolean readsNonConstant(CgExpression expression) {
		List<ExpressionVariable> refs = new ArrayList<>(
				EcoreUtil2.getAllContentsOfType(expression, ExpressionVariable.class));
		if (expression instanceof ExpressionVariable self) {
			refs.add(self);
		}

		for (ExpressionVariable ref : refs) {
			Variable variable = ref.getSource() == null ? null : ref.getSource().getVariable();
			if (variable != null && !variable.eIsProxy() && !CgUtil.isConstant(variable)) {
				return true;
			}
		}
		return false;
	}
}
