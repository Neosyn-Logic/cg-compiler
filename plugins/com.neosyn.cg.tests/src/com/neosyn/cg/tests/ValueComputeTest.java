/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;

import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.util.ValueUtil;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.Test;

/**
 * Pins the constant arithmetic of {@link ValueUtil#compute}: the result of every binary and unary operator on
 * integers, floats, booleans and strings, so that moving the operators between classes cannot change a value.
 */
public class ValueComputeTest {

	private static BigInteger big(long value) {
		return BigInteger.valueOf(value);
	}

	private static Object binary(Object left, OpBinary op, Object right) {
		return ValueUtil.compute(left, op, right);
	}

	@Test
	public void integerArithmetic() {
		assertEquals(big(12), binary(big(5), OpBinary.PLUS, big(7)));
		assertEquals(big(-2), binary(big(5), OpBinary.MINUS, big(7)));
		assertEquals(big(35), binary(big(5), OpBinary.TIMES, big(7)));
		assertEquals(big(3), binary(big(22), OpBinary.DIV, big(7)));
		assertEquals(big(3), binary(big(22), OpBinary.DIV_INT, big(7)));
		assertEquals(big(1), binary(big(22), OpBinary.MOD, big(7)));
		assertEquals(big(128), binary(big(2), OpBinary.EXP, big(7)));
	}

	@Test
	public void bitwiseOperators() {
		assertEquals(big(4), binary(big(12), OpBinary.BITAND, big(6)));
		assertEquals(big(14), binary(big(12), OpBinary.BITOR, big(6)));
		assertEquals(big(10), binary(big(12), OpBinary.BITXOR, big(6)));
		assertEquals(big(96), binary(big(12), OpBinary.SHIFT_LEFT, big(3)));
		assertEquals(big(3), binary(big(12), OpBinary.SHIFT_RIGHT, big(2)));
	}

	@Test
	public void comparisons() {
		assertEquals(true, binary(big(3), OpBinary.EQ, big(3)));
		assertEquals(false, binary(big(3), OpBinary.EQ, big(4)));
		assertEquals(true, binary(big(3), OpBinary.NE, big(4)));
		assertEquals(true, binary(big(3), OpBinary.LT, big(4)));
		assertEquals(true, binary(big(4), OpBinary.LE, big(4)));
		assertEquals(false, binary(big(4), OpBinary.GT, big(4)));
		assertEquals(true, binary(big(4), OpBinary.GE, big(4)));
	}

	@Test
	public void booleanOperators() {
		assertEquals(true, binary(true, OpBinary.LOGIC_OR, false));
		assertEquals(false, binary(true, OpBinary.LOGIC_AND, false));
		assertEquals(false, binary(true, OpBinary.BITAND, false));
		assertEquals(true, binary(true, OpBinary.BITXOR, false));
		assertEquals(true, binary(true, OpBinary.EQ, true));
		assertEquals(true, binary(true, OpBinary.NE, false));
	}

	@Test
	public void floatsAndMixedOperands() {
		BigDecimal onePointFive = new BigDecimal("1.5");
		assertEquals(new BigDecimal("4.0"), binary(onePointFive, OpBinary.PLUS, new BigDecimal("2.5")));
		assertEquals(new BigDecimal("3.5"), binary(onePointFive, OpBinary.PLUS, big(2)));
		assertEquals(new BigDecimal("3.5"), binary(big(2), OpBinary.PLUS, onePointFive));
		assertEquals(new BigDecimal("-0.5"), binary(onePointFive, OpBinary.MINUS, big(2)));
		assertEquals(new BigDecimal("3.0"), binary(onePointFive, OpBinary.TIMES, big(2)));
		assertEquals(0, new BigDecimal("0.75").compareTo((BigDecimal) binary(onePointFive, OpBinary.DIV, big(2))));
	}

	@Test
	public void stringsConcatenateAndCompare() {
		assertEquals("ab", binary("a", OpBinary.PLUS, "b"));
		assertEquals("a1", binary("a", OpBinary.PLUS, big(1)));
		assertEquals(true, binary("x", OpBinary.EQ, "x"));
		assertEquals(true, binary("12", OpBinary.EQ, big(12)));
		assertEquals(false, binary("12", OpBinary.EQ, big(13)));
	}

	@Test
	public void unaryOperators() {
		assertEquals(big(-6), ValueUtil.compute(OpUnary.BITNOT, big(5)));
		assertEquals(big(-5), ValueUtil.compute(OpUnary.MINUS, big(5)));
		assertEquals(false, ValueUtil.compute(OpUnary.LOGIC_NOT, true));
		assertEquals(true, ValueUtil.compute(OpUnary.LOGIC_NOT, false));
	}

	@Test(expected = IllegalArgumentException.class)
	public void mismatchedOperandsAreRejected() {
		binary(true, OpBinary.PLUS, big(1));
	}

	@Test
	public void valueClassifiers() {
		assertEquals(true, ValueUtil.isInt(big(1)));
		assertEquals(true, ValueUtil.isBool(true));
		assertEquals(true, ValueUtil.isFloat(BigDecimal.ONE));
		assertEquals(true, ValueUtil.isString("s"));
		assertEquals(true, ValueUtil.isList(new Object[0]));
		assertEquals(true, ValueUtil.isPowerOfTwo(8));
		assertEquals(false, ValueUtil.isPowerOfTwo(6));
		assertEquals(7, ValueUtil.getInt(big(7)));
	}
}
