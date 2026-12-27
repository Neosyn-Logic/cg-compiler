/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.neosynide.internal.generators.verilog.transformations;

import java.math.BigInteger;

import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.transform.AbstractExpressionTransformer;
import com.neosyn.models.ir.util.TypeUtil;

/**
 * A bitwise operation that leaves its operand as it is goes (HDL readability):
 * {@code (ir[31 : 25] & 7'h7f) == 7'h20} is {@code ir[31 : 25] == 7'h20}, {@code 8'h0 | wdat[7 : 0]}
 * is {@code wdat[7 : 0]}. Exact, and only then: the operand is one of
 * {@link ExactWidthInliner#width}'s exact unsigned forms, of width W, its IR type says W too, and
 *
 * <ul>
 * <li>{@code x & m}: the literal m is W bits wide and all ones -- the AND keeps every bit;</li>
 * <li>{@code x | 0}, {@code x ^ 0}: the zero literal is at most W bits wide.</li>
 * </ul>
 * The result then has x's width and value in every context: a wider literal would widen it (in a
 * concatenation that is a different value), a narrower mask would clear bits.
 */
public class IdentityOpFolder extends AbstractExpressionTransformer {

	@Override
	public Expression caseExprBinary(ExprBinary expr) {
		Expression e = super.caseExprBinary(expr);
		if (!(e instanceof ExprBinary)) {
			return e;
		}
		ExprBinary bin = (ExprBinary) e;
		OpBinary op = bin.getOp();
		if (op != OpBinary.BITAND && op != OpBinary.BITOR && op != OpBinary.BITXOR) {
			return bin;
		}
		Expression kept = identityOperand(op, bin.getE1(), bin.getE2());
		if (kept == null) {
			kept = identityOperand(op, bin.getE2(), bin.getE1());
		}
		return kept != null ? kept : bin;
	}

	/** {@code x} when {@code x op lit} is exactly {@code x}, else null. */
	private static Expression identityOperand(OpBinary op, Expression x, Expression lit) {
		if (!(lit instanceof ExprInt)) {
			return null;
		}
		Integer w = ExactWidthInliner.width(x);
		Type xt = TypeUtil.getType(x);
		if (w == null || !(xt instanceof TypeInt) || ((TypeInt) xt).getSize() != w) {
			return null;
		}
		ExprInt l = (ExprInt) lit;
		Type lt = l.getComputedType();
		if (!(lt instanceof TypeInt) || ((TypeInt) lt).isSigned() || l.getValue().signum() < 0) {
			return null;
		}
		int lw = ((TypeInt) lt).getSize();
		BigInteger v = l.getValue();
		if (op == OpBinary.BITAND) {
			return lw == w && v.equals(BigInteger.ONE.shiftLeft(w).subtract(BigInteger.ONE)) ? x : null;
		}
		return lw <= w && v.signum() == 0 ? x : null;
	}
}
