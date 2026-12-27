/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.internal.TransformerUtil.getStartLine;
import static com.neosyn.models.ir.OpBinary.BITAND;
import static com.neosyn.models.ir.OpBinary.DIV;
import static com.neosyn.models.ir.OpBinary.MINUS;
import static com.neosyn.models.ir.OpBinary.PLUS;
import static com.neosyn.models.ir.OpBinary.SHIFT_LEFT;
import static com.neosyn.models.ir.OpBinary.SHIFT_RIGHT;
import static com.neosyn.models.ir.OpBinary.TIMES;
import static java.math.BigInteger.ONE;

import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.TypeUtil;
import java.math.BigInteger;

/**
 * Lowers a constant-divisor {@code e1 / n} or {@code e1 % n} into hardware that matches C, RISC-V and
 * Verilog integer semantics: floor division for unsigned operands, and truncation toward zero for signed
 * operands (what the {@code std.math.Divide} built-in produces).
 *
 * <p>Powers of two keep the cheap shift/mask lowering. Every other positive constant becomes a reciprocal
 * multiply {@code q = (x * M) >> s} with a magic constant M and shift s. C⏚ {@code *} is full width
 * ({@link TypeUtil#getSum}: an N-bit by K-bit product is N+K bits, never truncated) and a wider-than-64-bit
 * intermediate is carried as a BigInteger in the JVM simulator, so the wide product is emitted directly;
 * yosys folds the constant multiply back into shift-adds. The (M, s) choice and this exact lowering are
 * proven against a brute-force reference for both signednesses.
 */
final class ConstantDivisionLowering {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/** The width assumed for a dividend whose IR type is not an integer. */
	private static final int DEFAULT_WIDTH = 32;

	private final IrBuilder builder;

	ConstantDivisionLowering(IrBuilder builder) {
		this.builder = builder;
	}

	/**
	 * Lowers {@code e1 / n} or {@code e1 % n} for a positive constant {@code n}.
	 *
	 * @param op {@code DIV} or {@code MOD}
	 * @param e1 the dividend, already transformed to IR
	 * @param n the constant divisor
	 * @param expression the source expression, for the line number and the messages
	 */
	Expression lower(OpBinary op, Expression e1, BigInteger n, ExpressionBinary expression) {
		requirePositive(op, n, expression);

		// Take width and signedness from the ALREADY-TRANSFORMED IR operand, not from the C⏚ tree: computing
		// the type on the tree does not resolve every left-hand form (a port read such as `inp.read() / 3`
		// comes back without an integer type), which sent signed operands down the wrong path.
		Type lhsType = TypeUtil.getType(e1);
		boolean signed = lhsType instanceof TypeInt typeInt && typeInt.isSigned();
		int width = lhsType instanceof TypeInt typeInt ? typeInt.getSize() : DEFAULT_WIDTH;
		int line = getStartLine(expression);

		if (n.equals(ONE)) {
			// n == 1: identity for /, zero for % (both signednesses); avoids a degenerate shift by zero,
			// which trips type inference.
			return op == DIV ? e1 : ir.createExprInt(0);
		}
		boolean powerOfTwo = n.bitCount() == 1;
		if (powerOfTwo) {
			return lowerPowerOfTwo(op, e1, n, n.bitLength() - 1, width, signed, line);
		}

		// If the divisor exceeds every representable dividend, the quotient is always 0 and the remainder
		// is the dividend itself (this also keeps the magic helpers within their proven input range).
		if (n.compareTo(largestDividend(width, signed)) > 0) {
			return op == DIV ? ir.createExprInt(0) : e1;
		}

		return signed ? lowerSignedMagic(op, e1, n, width, line) : lowerUnsignedMagic(op, e1, n, width, line);
	}

	private static void requirePositive(OpBinary op, BigInteger n, ExpressionBinary expression) {
		if (n.signum() == 0) {
			throw new IllegalArgumentException((op == DIV ? "division" : "modulo") + " by zero");
		}
		if (n.signum() < 0) {
			throw new IllegalArgumentException("the right operand of '" + expression.getOperator()
					+ "' must be a positive constant (got " + n + ")");
		}
	}

	/** The largest magnitude a dividend of this width can have. */
	private static BigInteger largestDividend(int width, boolean signed) {
		if (signed) {
			// |most negative| = 2^(N-1)
			return ONE.shiftLeft(width - 1);
		}
		return ONE.shiftLeft(width).subtract(ONE);
	}

	/** Power-of-two divisor (n = 2^k, k &gt;= 1): shift and mask, with a bias for signed dividends. */
	private Expression lowerPowerOfTwo(OpBinary op, Expression e1, BigInteger n, int k, int width, boolean signed,
			int line) {
		if (signed) {
			return lowerSignedPowerOfTwo(op, e1, k, width, line);
		}

		// Unsigned: shift and mask are exact and strictly cheaper than the biased form.
		if (op == DIV) {
			return ir.createExprBinary(e1, SHIFT_RIGHT, ir.createExprInt(k));
		}
		return ir.createExprBinary(e1, BITAND, ir.createExprInt(n.subtract(ONE)));
	}

	/**
	 * Signed power of two: {@code >>} FLOORS (toward minus infinity) and {@code &} drops the sign, but C,
	 * RISC-V DIV/REM and Verilog {@code /} all TRUNCATE TOWARD ZERO. Left uncorrected, -7/4 yields -2 (not
	 * -1) and -7%4 yields 1 (not -3). The dividend is biased by (n-1) when it is negative, so the floor lands
	 * on the truncated quotient:
	 * <pre>
	 *   mask = a &gt;&gt; (W-1)          0 if a &gt;= 0, -1 if a &lt; 0
	 *   bias = mask - (mask &lt;&lt; k)  0 if a &gt;= 0, n-1 if a &lt; 0
	 *   q    = (a + bias) &gt;&gt; k
	 *   r    = a - (q &lt;&lt; k)
	 * </pre>
	 * The bias is derived FROM THE MASK, not as {@code mask & (n-1)}: that {@code &} infers a k-bit result
	 * which is then SIGN-extended, flipping the correction.
	 */
	private Expression lowerSignedPowerOfTwo(OpBinary op, Expression e1, int k, int width, int line) {
		Var dividend = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_divl");
		builder.add(ir.createInstAssign(dividend, e1));

		Var signMask = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_divs");
		builder.add(ir.createInstAssign(signMask,
				ir.createExprBinary(ir.createExprVar(dividend), SHIFT_RIGHT, ir.createExprInt(width - 1))));

		Expression bias = ir.createExprBinary(ir.createExprVar(signMask), MINUS,
				ir.createExprBinary(ir.createExprVar(signMask), SHIFT_LEFT, ir.createExprInt(k)));
		Expression quotient = ir.createExprBinary(ir.createExprBinary(ir.createExprVar(dividend), PLUS, bias),
				SHIFT_RIGHT, ir.createExprInt(k));
		if (op == DIV) {
			return quotient;
		}
		return ir.createExprBinary(ir.createExprVar(dividend), MINUS,
				ir.createExprBinary(quotient, SHIFT_LEFT, ir.createExprInt(k)));
	}

	/** Unsigned reciprocal multiply: {@code q = (x * M) >>> s}, {@code r = x - q*d}. */
	private Expression lowerUnsignedMagic(OpBinary op, Expression e1, BigInteger d, int width, int line) {
		BigInteger[] ms = MagicDivision.unsigned(width, d);
		BigInteger m = ms[0];
		int s = ms[1].intValue();
		int magnitudeBits = m.bitLength();

		Var dividend = builder.createLocal(line, ir.createTypeInt(width, false), "tmp_udividend");
		builder.add(ir.createInstAssign(dividend, e1));

		// product = dividend * M, full width (the sum of the widths, no truncation).
		Var product = builder.createLocal(line, ir.createTypeInt(width + magnitudeBits, false), "tmp_udivprod");
		builder.add(ir.createInstAssign(product,
				ir.createExprBinary(ir.createExprVar(dividend), TIMES, ir.createExprInt(m))));

		// q = product >> s (logical shift, unsigned).
		Var q = builder.createLocal(line, ir.createTypeInt(width, false), "tmp_udivq");
		builder.add(ir.createInstAssign(q,
				ir.createExprBinary(ir.createExprVar(product), SHIFT_RIGHT, ir.createExprInt(s))));

		if (op == DIV) {
			return ir.createExprVar(q);
		}
		return ir.createExprBinary(ir.createExprVar(dividend), MINUS,
				ir.createExprBinary(ir.createExprVar(q), TIMES, ir.createExprInt(d)));
	}

	/** Signed reciprocal multiply: {@code q = sra(x * M, s) + (x &lt; 0)}, {@code r = x - q*d}. */
	private Expression lowerSignedMagic(OpBinary op, Expression e1, BigInteger d, int width, int line) {
		BigInteger[] ms = MagicDivision.signed(width, d);
		BigInteger m = ms[0];
		int s = ms[1].intValue();
		int magnitudeBits = m.bitLength();

		Var dividend = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_sdividend");
		builder.add(ir.createInstAssign(dividend, e1));

		// Keep M POSITIVE in a signed local one bit wider than its magnitude, so the sign bit is 0 and the
		// multiply is signed * positive with a full-width product: no N-bit wraparound to reason about.
		// M is widened with a real cast node, not just a computed type: its top magnitude bit is set
		// (0x92492493 for d=7), so at its natural width the MSB reads as a sign bit, and the VHDL back end
		// (which prints a literal at its own width) would negate the whole reciprocal multiply for every
		// dividend. The computed type is not serialized into the .ir file the HDL back ends read back; a
		// cast node is. Casting unsigned magnitudeBits to signed magnitudeBits+1 zero-extends, keeping the leading 0.
		Var mag = builder.createLocal(line, ir.createTypeInt(magnitudeBits + 1, true), "tmp_sdivm");
		Expression magLiteral = ir.cast(ir.createTypeInt(magnitudeBits + 1, true),
				ir.createTypeInt(magnitudeBits, false), ir.createExprInt(m));
		builder.add(ir.createInstAssign(mag, magLiteral));

		Var product = builder.createLocal(line, ir.createTypeInt(width + magnitudeBits + 1, true), "tmp_sdivprod");
		builder.add(ir.createInstAssign(product,
				ir.createExprBinary(ir.createExprVar(dividend), TIMES, ir.createExprVar(mag))));

		Var q = signedQuotient(dividend, product, s, width, line);
		if (op == DIV) {
			return ir.createExprVar(q);
		}

		// The divisor multiplies a SIGNED quotient, so VHDL types it signed by context: at its natural
		// width d=7 is "111", which reads as -1 and negates the remainder. One more bit gives a leading 0.
		Expression divisor = ir.cast(ir.createTypeInt(d.bitLength() + 1, true),
				ir.createTypeInt(d.bitLength(), false), ir.createExprInt(d));
		return ir.createExprBinary(ir.createExprVar(dividend), MINUS,
				ir.createExprBinary(ir.createExprVar(q), TIMES, divisor));
	}

	/** The quotient {@code sra(product, s) - (dividend &gt;&gt; (width - 1))}, fixed for a negative dividend. */
	private Var signedQuotient(Var dividend, Var product, int s, int width, int line) {
		Var q0 = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_sdivq0");
		builder.add(ir.createInstAssign(q0,
				ir.createExprBinary(ir.createExprVar(product), SHIFT_RIGHT, ir.createExprInt(s))));

		// The signedness of this subtraction is pinned. Later passes fold q0 away and leave its definition
		// inlined as a BIT-SELECT of the wide product, and a Verilog bit-select is UNSIGNED: one unsigned
		// operand makes the whole expression unsigned, which turns the `>>>` sign mask below into a LOGICAL
		// shift, so the correction becomes +1 instead of -1 and every negative quotient lands 2 too low.
		// Casting unsigned to signed at the same width adds no resize, only an explicit $signed(...).
		Expression q0Signed = ir.cast(ir.createTypeInt(width, true), ir.createTypeInt(width, false),
				ir.createExprVar(q0), false);
		Var q = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_sdivq");
		builder.add(ir.createInstAssign(q, ir.createExprBinary(q0Signed, MINUS,
				ir.createExprBinary(ir.createExprVar(dividend), SHIFT_RIGHT, ir.createExprInt(width - 1)))));
		return q;
	}
}
