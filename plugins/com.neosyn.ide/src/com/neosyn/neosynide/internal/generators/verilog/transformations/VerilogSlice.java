/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog.transformations;

import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrPackage;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.TypeUtil;
import java.math.BigInteger;
import org.eclipse.xtext.xbase.lib.Pair;

/**
 * A truncation that is a part-select of a variable, so it needs no temporary (HDL readability):
 * <ul>
 * <li>{@code trunc(N, x >> k)} is {@code x[k+N-1 : k]}: {@code size_shr_8 = (size >> 8);} then
 * {@code dout <= size_shr_8[7 : 0];} is {@code dout <= size[15 : 8];};</li>
 * <li>{@code trunc(N, $unsigned(x))} / {@code trunc(N, $signed(x))} is {@code x[N-1 : 0]}:
 * {@code count_1 = $unsigned(count);} then {@code queue[count_1[2 : 0]]} is
 * {@code queue[count[2 : 0]]}.</li>
 * </ul>
 * Exact, bit for bit, under these conditions (IEEE 1364 4.2.1, 5.1.12, 5.5):
 * <ul>
 * <li>{@code x} is a scalar, assignable int variable -- a declared {@code reg}/port of exactly its
 * type's width (a part-select is defined on it; a localparam is left alone), not a port (see
 * {@link #plainVar}); UNSIGNED for a shift;</li>
 * <li>shift: an unsigned logical right shift by a literal {@code k >= 0} with {@code k + N} at
 * most the width of {@code x}: bit {@code i < N} of {@code x >> k} is bit {@code k + i} of
 * {@code x}, whatever width the temporary had (it zero-extended or truncated ABOVE those bits);</li>
 * <li>sign reinterpretation: {@code N} at most the width of {@code x}: {@code $signed} and
 * {@code $unsigned} change no bit, and the temporary's extension or truncation is again above bit
 * {@code N - 1};</li>
 * <li>a part-select is unsigned, like the {@code tmp[N-1 : 0]} it replaces; the printer re-signs
 * both the same way.</li>
 * </ul>
 */
public final class VerilogSlice {

	private VerilogSlice() {
	}

	/** The variable {@code trunc(targetSize, operand)} part-selects, or null when it is not one. */
	public static Var variable(Expression operand, int targetSize) {
		return variable(operand, targetSize, false);
	}

	/**
	 * As {@link #variable(Expression, int)}; {@code allowPorts}: {@code x} may also be a port or a
	 * function parameter. Only where the IR is final (the printer, ShiftSliceFolder after
	 * AddBufferedInputs): a port reference left then is what prints, and both are declared with a
	 * range, so they can be part-selected.
	 */
	public static Var variable(Expression operand, int targetSize, boolean allowPorts) {
		if (targetSize <= 0) {
			return null;
		}
		if (operand instanceof ExprBinary) {
			ExprBinary bin = (ExprBinary) operand;
			if (bin.getOp() != OpBinary.SHIFT_RIGHT || !(bin.getE2() instanceof ExprInt) || !unsigned(operand)) {
				return null;
			}
			BigInteger k = ((ExprInt) bin.getE2()).getValue();
			Var x = plainVar(bin.getE1(), true, allowPorts);
			if (x == null || k.signum() < 0 || k.bitLength() > 30) {
				return null;
			}
			return k.intValue() + targetSize <= width(x) ? x : null;
		}
		if (operand instanceof ExprTypeConv) {
			String name = ((ExprTypeConv) operand).getTypeName();
			if (!"signed".equals(name) && !"unsigned".equals(name)) {
				return null;
			}
			Var x = plainVar(((ExprTypeConv) operand).getExpr(), false, allowPorts);
			return x != null && targetSize <= width(x) ? x : null;
		}
		return null;
	}

	/**
	 * The variable and bit a one-bit mask selects, or null: {@code y & 2^k} (either operand order)
	 * where {@code y} is a variable {@code x}, or its low bits {@code trunc(N, x)} with {@code k < N},
	 * and {@code x} a scalar int of at least two bits declared with a range: a port, a function
	 * parameter or an assignable variable (a localparam is left alone), with {@code k} below its
	 * width. Then {@code (y & 2^k) != 0} is {@code x[k]} and {@code == 0} is {@code !x[k]}, bit for
	 * bit: every other bit of the AND is 0 whatever the operands' widths and signedness (extending
	 * {@code y} only adds bits above {@code k}; the truncation keeps bit {@code k}), so the
	 * comparison is bit {@code k} of {@code x}; an X there gives X both ways. (A Z bit reads Z as a
	 * bit-select and X through the AND -- the same in every condition, as for the one-bit
	 * {@code != 0} rule.) Only for the printer: it runs after AddBufferedInputs, so a port
	 * reference here is what prints.
	 */
	public static Pair<Var, Integer> bitTest(Expression e) {
		if (!(e instanceof ExprBinary) || ((ExprBinary) e).getOp() != OpBinary.BITAND) {
			return null;
		}
		ExprBinary and = (ExprBinary) e;
		Expression operand = and.getE1();
		Expression mask = and.getE2();
		if (operand instanceof ExprInt) {
			operand = and.getE2();
			mask = and.getE1();
		}
		if (!(mask instanceof ExprInt)) {
			return null;
		}
		BigInteger m = ((ExprInt) mask).getValue();
		if (m.signum() <= 0 || m.bitCount() != 1) {
			return null;
		}
		int k = m.getLowestSetBit();
		if (operand instanceof ExprTypeConv && ((ExprTypeConv) operand).getTypeName().startsWith("trunc.")) {
			int n;
			try {
				n = Integer.parseInt(((ExprTypeConv) operand).getTypeName().substring("trunc.".length()));
			} catch (NumberFormatException ex) {
				return null;
			}
			if (k >= n) {
				return null;
			}
			operand = ((ExprTypeConv) operand).getExpr();
		}
		if (!(operand instanceof ExprVar) || ((ExprVar) operand).getUse() == null) {
			return null;
		}
		Var x = ((ExprVar) operand).getUse().getVariable();
		if (x == null || !(x.getType() instanceof TypeInt)) {
			return null;
		}

		boolean isParameter = x.eContainingFeature() == IrPackage.Literals.PROCEDURE__PARAMETERS;
		if (!(x instanceof Port || x.isAssignable() || isParameter)) {
			return null;
		}
		int width = ((TypeInt) x.getType()).getSize();
		return width >= 2 && k < width ? Pair.of(x, k) : null;
	}

	/** The lowest bit selected: {@code k} for a shift, else 0. Only valid when {@link #variable} is not null. */
	public static int low(Expression operand) {
		if (operand instanceof ExprBinary) {
			return ((ExprInt) ((ExprBinary) operand).getE2()).getValue().intValue();
		}
		return 0;
	}

	private static boolean unsigned(Expression e) {
		Type t = TypeUtil.getType(e);
		return t instanceof TypeInt && !((TypeInt) t).isSigned();
	}

	private static Var plainVar(Expression e, boolean unsignedOnly, boolean allowPorts) {
		if (!(e instanceof ExprVar) || ((ExprVar) e).getUse() == null) {
			return null;
		}
		Var v = ((ExprVar) e).getUse().getVariable();
		// not a port: AddBufferedInputs (after ResizeExtractor) may replace a stream input's
		// reference by `valid ? internal : port`, which cannot be part-selected
		// at least two bits: a one-bit variable is declared without a range (`reg x;`), and a
		// scalar cannot be bit-selected in Verilog-2001
		boolean param = v != null && v.eContainingFeature() == IrPackage.Literals.PROCEDURE__PARAMETERS;
		if (v == null) {
			return null;
		}

		// A port or a parameter needs the caller's permission; any other variable must be assignable.
		boolean portLike = v instanceof Port || param;
		boolean allowed = portLike ? allowPorts : v.isAssignable();
		if (!allowed || !(v.getType() instanceof TypeInt)) {
			return null;
		}

		TypeInt type = (TypeInt) v.getType();
		boolean tooNarrow = type.getSize() < 2;
		boolean signedRefused = unsignedOnly && type.isSigned();
		return tooNarrow || signedRefused ? null : v;
	}

	private static int width(Var v) {
		return ((TypeInt) v.getType()).getSize();
	}

}
