/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.ERR_BOOL_ARITHMETIC;
import static com.neosyn.cg.validation.IssueCodes.ERR_CAST_IMPOSSIBLE;
import static com.neosyn.cg.validation.IssueCodes.ERR_OPERATOR_UNDEFINED;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.util.TypePrinter;
import com.neosyn.models.ir.util.TypeUtil;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/** Reports operators and casts that have no meaning for the types of their operands. */
final class OperatorChecker extends Checker {

	private final TypeContext context;

	private final ValueRanges ranges;

	OperatorChecker(ValidationMessageAcceptor acceptor, TypeContext context, ValueRanges ranges) {
		super(acceptor);
		this.context = context;
		this.ranges = ranges;
	}

	/** Reports a binary operator that is undefined for the types {@code t1} and {@code t2} of its operands. */
	void checkBinary(OpBinary op, ExpressionBinary expression, Type t1, Type t2) {
		if (context.typeOf(expression) != null) {
			return;
		}

		boolean shiftOrMod = op == OpBinary.MOD || op == OpBinary.SHIFT_LEFT || op == OpBinary.SHIFT_RIGHT;
		boolean eitherIsBool = t1 instanceof TypeBool || t2 instanceof TypeBool;
		boolean isNumericOperator = op.isArithmetic() || shiftOrMod;
		boolean variableDivisorOrShift = (op == OpBinary.DIV || shiftOrMod)
				&& !ranges.isConstant(expression.getRight());
		if (isNumericOperator && eitherIsBool) {
			// Blocking: as a warning, IR generation crashed later on the untyped expression. Comparisons
			// (`bool == 1`) keep the non-blocking code below.
			error(undefinedOperator(op, t1, t2) + " — a bool is not a number; write `b ? 1 : 0` to get 1 or 0",
					expression, null, ERR_BOOL_ARITHMETIC);
		} else if (!variableDivisorOrShift) {
			// Blocking: `f == a` with a bool and a u2 used to warn, and the Verilog then compared 1 bit with 2.
			// (A variable divisor or shift is silent on purpose: ConstantOperandChecker already names the fix,
			// and a second generic error on the same expression would hide it.)
			String hint = (t1 instanceof TypeBool) != (t2 instanceof TypeBool)
					? " — compare a bool with a bool: write `b` or `!b`, or turn the number into one with `(x != 0)`"
					: "";
			error(undefinedOperator(op, t1, t2) + hint, expression, null, ERR_OPERATOR_UNDEFINED);
		}
	}

	private static String undefinedOperator(OpBinary op, Type t1, Type t2) {
		return "The operator " + op.getText() + " is undefined for the argument types "
				+ new TypePrinter().toString(t1) + " and " + new TypePrinter().toString(t2);
	}

	/** Reports a unary operator that is undefined for the type of its operand. */
	void checkUnary(ExpressionUnary expression, Type typeSubExpr) {
		if (context.typeOf(expression) == null) {
			OpUnary op = OpUnary.getOperator(expression.getOperator());
			error("The operator " + op.getText() + " is undefined for the argument type "
					+ new TypePrinter().toString(typeSubExpr), expression, null, INSIGNIFICANT_INDEX,
					ERR_OPERATOR_UNDEFINED);
		}
	}

	/**
	 * Reports a cast between types that cannot be converted. It has its own code, which blocks generate and
	 * simulate: nothing can be built from it, and the Verilog printer crashed on the cast when this was only a
	 * warning.
	 */
	void checkCast(ExpressionCast cast, Type source, Type target) {
		if (source == null || target == null || TypeUtil.canCast(source, target)) {
			return;
		}

		String hint = source instanceof TypeBool && !(target instanceof TypeBool)
				? " — a bool is not a number; write `b ? 1 : 0` to get 1 or 0" : "";
		error("Type mismatch: cannot convert from " + new TypePrinter().toString(source) + " to "
				+ new TypePrinter().toString(target) + hint, cast, null, INSIGNIFICANT_INDEX, ERR_CAST_IMPOSSIBLE);
	}
}
