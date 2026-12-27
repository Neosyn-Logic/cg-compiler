/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.util;

import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import java.math.BigInteger;

/**
 * The type a comparison is done in. Verilog, VHDL and Fast Sim all take it from here.
 */
public final class CompareType {

	private CompareType() {
	}

	/**
	 * The type in which the two operands of a comparison are compared, so that the NUMBERS are compared.
	 * When exactly one side is signed, {@link TypeUtil#getLargest} is signed at the larger width, which reads the top
	 * bit of an unsigned side of that width as a sign ({@code i4 w < 8} compared with -8). The unsigned side
	 * then needs one more bit. A constant that fits the narrower type keeps it, so the generated code only
	 * changes where the result would be wrong.
	 *
	 * @param op the comparison
	 * @param t1 type of the first operand
	 * @param e1 the first operand
	 * @param t2 type of the second operand
	 * @param e2 the second operand
	 * @return the type both operands are converted to, or {@code null} if they have no common type
	 */
	public static Type of(OpBinary op, Type t1, Expression e1, Type t2, Expression e2) {
		Type type = TypeUtil.getLargest(t1, t2);
		if (!mixesSigns(t1, t2)) {
			return type;
		}

		TypeInt common = (TypeInt) type;
		TypeInt first = (TypeInt) t1;
		TypeInt second = (TypeInt) t2;
		boolean exact = first.isSigned() ? isExact(op, common.getSize(), e1, second, e2)
				: isExact(op, common.getSize(), e2, first, e1);
		if (!exact) {
			common.setSize(common.getSize() + 1);
		}
		return common;
	}

	/** Whether the two types are integers, one signed and the other not. */
	private static boolean mixesSigns(Type t1, Type t2) {
		return t1 instanceof TypeInt first && t2 instanceof TypeInt second && first.isSigned() != second.isSigned();
	}

	/** Whether a signed compare of {@code size} bits already gives the answer for the two numbers. */
	private static boolean isExact(OpBinary op, int size, Expression signed, TypeInt unsignedType,
			Expression unsigned) {
		// a narrower unsigned value, or an unsigned constant below the sign bit, reads as the same number
		if (unsignedType.getSize() < size || isBelowSignBit(constantValue(unsigned), size)) {
			return true;
		}

		// == and != compare bits: against a constant that is not negative they are exact at this width
		boolean equality = op == OpBinary.EQ || op == OpBinary.NE;
		return equality && isBelowSignBit(constantValue(signed), size);
	}

	/** Whether {@code value} is known, not negative, and fits a signed type of {@code size} bits. */
	private static boolean isBelowSignBit(BigInteger value, int size) {
		return value != null && value.signum() >= 0 && value.bitLength() < size;
	}

	/** The value of an expression made of literals and named constants, or null for anything else. */
	private static BigInteger constantValue(Expression expr) {
		if (expr instanceof ExprVar ref) {
			return namedValue(ref.getUse().getVariable());
		}
		if (expr instanceof ExprBinary binary) {
			return computedValue(binary);
		}
		return ValueUtil.getValue(expr) instanceof BigInteger number ? number : null;
	}

	/**
	 * The value of {@code K + 1}, {@code K - 1} or {@code K * 2} on constants ({@code i == SIZE - 1}). Only
	 * when nothing is negative: an unsigned difference below zero wraps in the hardware.
	 */
	private static BigInteger computedValue(ExprBinary binary) {
		OpBinary op = binary.getOp();
		if (op != OpBinary.PLUS && op != OpBinary.MINUS && op != OpBinary.TIMES) {
			return null;
		}

		BigInteger left = constantValue(binary.getE1());
		BigInteger right = constantValue(binary.getE2());
		if (!isNatural(left) || !isNatural(right)) {
			return null;
		}
		Object result = ValueUtil.compute(left, op, right);
		return result instanceof BigInteger number && isNatural(number) ? number : null;
	}

	private static boolean isNatural(BigInteger value) {
		return value != null && value.signum() >= 0;
	}

	/** The value a constant declares, or null for a variable. */
	private static BigInteger namedValue(Var variable) {
		Expression initial = variable.isAssignable() ? null : variable.getInitialValue();
		if (initial == null || !(ValueUtil.getValue(initial) instanceof BigInteger number)) {
			return null;
		}

		// an HDL back end may already hold the value as its bits, -1 in an i2 as 3
		boolean asBits = variable.getType() instanceof TypeInt type && type.isSigned() && number.signum() > 0
				&& number.bitLength() == type.getSize();
		return asBits ? number.subtract(BigInteger.ONE.shiftLeft(number.bitLength())) : number;
	}
}
