/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.CgType;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.cg.Variable;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;

/**
 * The value rules for the literals of one enum: each must fit the underlying type and no two may have the same
 * value. A value is folded by a tiny evaluator (integers and unary signs only); anything more complex ends the
 * check, so it never reports a false positive.
 */
final class EnumValueChecks {

	private final CheckReporter reporter;

	EnumValueChecks(CheckReporter reporter) {
		this.reporter = reporter;
	}

	/** Walks the literals in declaration order, giving each the explicit value or the one after the previous. */
	void check(com.neosyn.cg.cg.Enum enm) {
		Integer width = declaredUnsignedWidth(enm);
		BigInteger maxAllowed = width != null ? BigInteger.ONE.shiftLeft(width).subtract(BigInteger.ONE) : null;
		Map<BigInteger, Variable> seen = new HashMap<>();
		BigInteger next = BigInteger.ZERO;

		for (Variable lit : enm.getLiterals()) {
			BigInteger value = next;
			CgExpression explicit = (CgExpression) lit.getValue();
			if (explicit != null) {
				value = tryEvalInt(explicit);
				if (value == null) {
					// A non-trivial expression: bail out rather than risk a false positive.
					return;
				}
			}

			reportOutOfRange(lit, value, maxAllowed);
			Variable prior = seen.get(value);
			if (prior != null) {
				reporter.error("Enum literal '" + lit.getName() + "' duplicates the effective value " + value
						+ " of '" + prior.getName() + "'.", lit, Literals.NAMED__NAME, -1,
						IssueCodes.ERR_ENUM_LITERAL_DUPLICATE_VALUE);
			} else {
				seen.put(value, lit);
			}
			next = value.add(BigInteger.ONE);
		}
	}

	private void reportOutOfRange(Variable lit, BigInteger value, BigInteger maxAllowed) {
		boolean tooBig = maxAllowed != null && value.compareTo(maxAllowed) > 0;
		if (value.signum() < 0 || tooBig) {
			String range = "0.." + (maxAllowed != null ? maxAllowed.toString() : "?");
			reporter.error("Enum literal '" + lit.getName() + "' value " + value
					+ " is out of range for the underlying type (" + range + ").", lit, Literals.NAMED__NAME, -1,
					IssueCodes.ERR_ENUM_LITERAL_OUT_OF_RANGE);
		}
	}

	/**
	 * The width when the enum's underlying type is an unsigned {@code TypeDecl} of known width ({@code u4},
	 * {@code u8}); null for signed types and types that cannot be sized statically, which turns the range check
	 * into a no-op, the conservative default.
	 */
	private static Integer declaredUnsignedWidth(com.neosyn.cg.cg.Enum enm) {
		CgType underlying = enm.getUnderlying();
		if (!(underlying instanceof TypeDecl)) {
			return null;
		}

		TypeDecl decl = (TypeDecl) underlying;
		String spec = decl.getSpec();
		if (decl.isSigned() || "bool".equals(spec) || "float".equals(spec)) {
			return null;
		}
		if (spec == null || spec.isEmpty() || spec.charAt(0) != 'u') {
			return null;
		}

		String digits = spec.substring(1);
		if (digits.isEmpty() || !Character.isDigit(digits.charAt(0))) {
			return null;
		}
		try {
			return Integer.parseInt(digits);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Folds an integer, or a unary {@code -} / {@code +} of one; null for anything else. */
	private static BigInteger tryEvalInt(CgExpression expr) {
		if (expr instanceof ExpressionInteger) {
			return ((ExpressionInteger) expr).getValue();
		}
		if (!(expr instanceof ExpressionUnary)) {
			return null;
		}

		ExpressionUnary unary = (ExpressionUnary) expr;
		if ("-".equals(unary.getOperator())) {
			BigInteger sub = tryEvalInt(unary.getExpression());
			return sub == null ? null : sub.negate();
		}
		if ("+".equals(unary.getOperator())) {
			return tryEvalInt(unary.getExpression());
		}
		return null;
	}
}
