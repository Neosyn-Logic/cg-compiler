/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators;

import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.Expression;
import java.math.BigInteger;

/**
 * Text-level helpers shared by the HDL printers.
 */
public final class HdlText {

	private HdlText() {
	}

	/**
	 * The text of a WHOLE expression -- an assignment's value, an {@code if} or {@code while}
	 * condition -- without the one pair of parentheses around all of it: {@code i <= i + 4'h1;},
	 * {@code if (a && b) begin}, not {@code i <= (i + 4'h1);}, {@code if ((a && b)) begin} (HDL
	 * readability, ~13000 sites in the IP cores). Purely syntactic: Verilog parentheses group, they
	 * never size or sign an expression (IEEE 1364 5.4, 5.5), and once they enclose the whole
	 * expression nothing is left outside to group with. Only a pair that encloses the whole text goes:
	 * {@code (a) && (b)} is returned unchanged. Never call it
	 * on a PART of an expression. A string literal is skipped: {@code ("(")} gives {@code "("}.
	 */
	public static CharSequence bare(CharSequence text) {
		if (text == null) {
			return null;
		}
		String s = text.toString();
		int n = s.length();
		if (n < 2 || s.charAt(0) != '(' || s.charAt(n - 1) != ')' || s.contains("'\"'")) {
			return text; // (a VHDL character literal '"' would confuse the string skipping below)
		}
		int depth = 0;
		for (int i = 0; i < n; i++) {
			char c = s.charAt(i);
			if (c == '"') {
				// a string or a VHDL bit-string literal (x"00"): its parentheses are text, skip it
				int close = s.indexOf('"', i + 1);
				if (close < 0) {
					return text;
				}
				i = close;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
				if (depth == 0 && i < n - 1) {
					return text; // the first `(` closes before the end
				}
			}
		}
		return depth == 0 ? s.substring(1, n - 1) : text;
	}

	/**
	 * {@link #bare} for a VHDL assignment's value: {@code count <= count - 1;}, not
	 * {@code count <= (count - 1);}. The assignment binds loosest, so the outer pair groups nothing.
	 * Except an aggregate, whose parentheses ARE the syntax: {@code (others => '0')},
	 * {@code (a, b)} -- a {@code ,} or {@code =>} directly inside the outer pair keeps it.
	 */
	public static CharSequence bareVhdlValue(CharSequence text) {
		CharSequence inner = bare(text);
		if (inner == text) {
			return text;
		}
		String s = inner.toString();
		int depth = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"') {
				int close = s.indexOf('"', i + 1);
				if (close < 0) {
					return text;
				}
				i = close;
			} else if (c == '(') {
				depth++;
			} else if (c == ')') {
				depth--;
			} else if (depth == 0 && (c == ',' || (c == '=' && i + 1 < s.length() && s.charAt(i + 1) == '>'))) {
				return text;
			}
		}
		return inner;
	}

	/**
	 * The value of an array index that is a constant, or null. A constant index often reaches the
	 * printer wrapped in a width change to the address width ({@code resize("0", 2)}); a person
	 * writes {@code a(0)} / {@code a[0]}, so the wrapper is seen through when it keeps the value.
	 */
	public static BigInteger constantIndex(Expression index) {
		Expression e = index;
		int width = Integer.MAX_VALUE;
		while (true) {
			if (e instanceof ExprResize) {
				width = Math.min(width, ((ExprResize) e).getTargetSize());
				e = ((ExprResize) e).getExpr();
			} else if (e instanceof ExprTypeConv && isUnsignedName(((ExprTypeConv) e).getTypeName())) {
				e = ((ExprTypeConv) e).getExpr();
			} else {
				break;
			}
		}
		if (e instanceof ExprInt) {
			BigInteger v = ((ExprInt) e).getValue();
			return v.signum() < 0 || v.bitLength() > width ? null : v;
		}
		return null;
	}

	/**
	 * A constant index as a person writes it: decimal for a small one (an element number),
	 * hex above 255 (an address: {@code 'hfff0} in Verilog, {@code 16#fff0#} in VHDL).
	 */
	public static String indexText(BigInteger value, boolean vhdl) {
		if (value.compareTo(BigInteger.valueOf(255)) <= 0) {
			return value.toString();
		}
		return vhdl ? "16#" + value.toString(16) + "#" : "'h" + value.toString(16);
	}

	/** {@code $unsigned} / {@code unsigned(..)} / the VHDL qualifier {@code unsigned'(..)}. */
	private static boolean isUnsignedName(String typeName) {
		return "unsigned".equals(typeName) || "unsigned'".equals(typeName);
	}
}
