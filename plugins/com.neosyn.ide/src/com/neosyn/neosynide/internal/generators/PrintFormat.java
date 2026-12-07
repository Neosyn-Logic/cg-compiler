/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.neosynide.internal.generators;

import java.math.BigInteger;

import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;

/**
 * How {@code print} shows an integer, the same on every backend (TRAPS T43, decision 2026-12-01):
 * signed decimal at the DECLARED width -- a {@code u8} 0xfd prints 253, an {@code i8} 0xfd prints
 * -3. It used to be hex, written "0x10" by Fast Sim and "10" by both HDLs, so a success marker
 * that contained a number could not be matched across backends.
 */
public final class PrintFormat {

	/**
	 * The decimal text of a constant of type {@code type}: its bits at the declared width, read as
	 * signed when the type is. A folded constant may arrive as either -3 or 253; both give the same
	 * text. A non-integer type (or no type) prints the value as it is.
	 */
	public static String decimal(BigInteger value, Type type) {
		if (!(type instanceof TypeInt) || ((TypeInt) type).getSize() <= 0) {
			return value.toString();
		}
		int size = ((TypeInt) type).getSize();
		BigInteger modulus = BigInteger.ONE.shiftLeft(size);
		BigInteger bits = value.mod(modulus);
		return (((TypeInt) type).isSigned() && bits.testBit(size - 1) ? bits.subtract(modulus) : bits).toString();
	}

	/** True when {@code type} is a signed integer: its value prints with a sign. */
	public static boolean signed(Type type) {
		return type instanceof TypeInt && ((TypeInt) type).isSigned();
	}

	private PrintFormat() {
	}
}
