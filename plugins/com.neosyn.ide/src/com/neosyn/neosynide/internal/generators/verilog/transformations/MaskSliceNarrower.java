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
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.transform.AbstractExpressionTransformer;
import com.neosyn.models.ir.util.TypeUtil;

/**
 * HDL readability: a mask that keeps the low {@code n} bits of a variable or of a variable shifted
 * right by a literal, read under a zero extension, is the part-select of those bits:
 * {@code {7'b0, w[31 : 7] & 25'h1}} is {@code {31'b0, w[7]}}, {@code {25'b0, w[31 : 25] & 7'h3f}}
 * is {@code {26'b0, w[30 : 25]}}.
 *
 * <p>Exactness: {@code x} is unsigned and exactly {@code W} bits wide (its IR type and
 * {@link ExactWidthInliner#width}), the literal is {@code 2^n - 1} with {@code 0 < n < W}, unsigned.
 * Then {@code x & lit} is {@code x}'s low {@code n} bits with zeros above, and its zero extension to
 * {@code M} bits is the zero extension of {@code trunc(n, x)}. It fires only where the printer writes
 * {@code trunc(n, x)} as a part-select ({@link VerilogSlice#variable}), and only under a
 * {@code zext}, whose width is its own: no other context sees the narrower operand.
 *
 * <p>Runs after {@link ExactWidthInliner}, which brings the masks to the extensions that read them.
 */
public class MaskSliceNarrower extends AbstractExpressionTransformer {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	@Override
	public Expression caseExprBinary(ExprBinary expr) {
		boolean underZext = expr.eContainer() instanceof ExprTypeConv
				&& isZext(((ExprTypeConv) expr.eContainer()).getTypeName());
		Expression e = super.caseExprBinary(expr);
		if (!underZext || !(e instanceof ExprBinary) || ((ExprBinary) e).getOp() != OpBinary.BITAND) {
			return e;
		}
		ExprBinary bin = (ExprBinary) e;
		Expression narrowed = narrow(bin.getE1(), bin.getE2());
		if (narrowed == null) {
			narrowed = narrow(bin.getE2(), bin.getE1());
		}
		return narrowed != null ? narrowed : bin;
	}

	private static boolean isZext(String name) {
		return name != null && name.startsWith("zext.");
	}

	/** {@code trunc(n, x)} when {@code x & lit} keeps exactly x's low n bits, n below x's width; else null. */
	private static Expression narrow(Expression x, Expression lit) {
		if (!(lit instanceof ExprInt)) {
			return null;
		}
		Integer w = ExactWidthInliner.width(x);
		Type xt = TypeUtil.getType(x);
		if (w == null || !(xt instanceof TypeInt) || ((TypeInt) xt).isSigned() || ((TypeInt) xt).getSize() != w) {
			return null;
		}
		ExprInt l = (ExprInt) lit;
		Type lt = l.getComputedType();
		BigInteger v = l.getValue();
		if (!(lt instanceof TypeInt) || ((TypeInt) lt).isSigned() || v.signum() <= 0) {
			return null;
		}
		int n = v.bitLength();
		if (n >= w || !v.equals(BigInteger.ONE.shiftLeft(n).subtract(BigInteger.ONE))) {
			return null;
		}
		// trunc(n, trunc(W, y)) is trunc(n, y) for n < W: `w[31 : 7]` is trunc(25, w >> 7)
		Expression y = x;
		if (y instanceof ExprTypeConv && ((ExprTypeConv) y).getTypeName() != null
				&& ((ExprTypeConv) y).getTypeName().startsWith("trunc.")) {
			y = ((ExprTypeConv) y).getExpr();
		}
		if (VerilogSlice.variable(y, n, true) == null) {
			return null; // the printer would write (x)[n-1 : 0]: not a slice, left alone
		}
		ExprTypeConv sliced = ir.convert("trunc." + n, y);
		sliced.setComputedType(ir.createTypeInt(n, false));
		return sliced;
	}
}
