/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog.transformations;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import java.math.BigInteger;

import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import com.neosyn.neosynide.transformations.ArrayWritePort;
import com.neosyn.models.dpn.State;
import org.eclipse.emf.ecore.EObject;

import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractExpressionTransformer;
import com.neosyn.models.ir.transform.UniqueNameComputer;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.EcoreHelper;

/**
 * Hoists {@link ExprResize} nodes out of larger expressions into their own temporary
 * register assignments, so the emitted Verilog resizes a named value once instead of
 * nesting bit-slices inside a bigger expression — which reads better and avoids lint
 * noise. Each temporary is named after the value it holds (see {@link #nameFor}).
 */
public class ResizeExtractor extends AbstractExpressionTransformer {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/**
	 * The temporaries this pass made, so that ExactWidthInliner folds only those and never a
	 * variable the designer named (weak: they go with their IR).
	 */
	private static final Set<Var> EXTRACTED = java.util.Collections
			.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<Var, Boolean>()));

	/** Whether {@code v} is a holding temporary this pass made. */
	public static boolean isExtracted(Var v) {
		return EXTRACTED.contains(v);
	}

	private UniqueNameComputer nameComputer;

	/** Longest name spelled from an expression before falling back to the variable it feeds. */
	private static final int MAX_NAME = 24;

	/**
	 * Folds a bitwise {@code & | ^} of two unsigned literals: {@code (1'h0 | 1'h1)} is {@code 1'h1},
	 * {@code (8'h0 & 8'hfe)} is {@code 8'h0} (TRAPS T116/T120: a local written one bit at a time
	 * starts from the literal 0). Exact: the result keeps the wider literal's width, unsigned, and a
	 * bitwise result never needs more bits than its widest operand; zero-padding the operands to a
	 * wider context first gives the same bits. Signed literals are left alone (sign padding).
	 *
	 * <p>Also {@code + -} when the exact result is non-negative and fits that width:
	 * {@code (7'h2a - 7'h1)} is {@code 7'h29}, {@code (2'h1 + 2'h1)} is {@code 2'h2} (unrolled loop
	 * indices, 114 sites in the IP cores). Exact: Verilog evaluates the sum at the width of its widest
	 * operand or of its context, whichever is wider, and a result that fits the operands' width is
	 * the same number at any wider width; the literal's self-determined width is the sum's. A sum that
	 * wraps (carry out, or a negative difference) depends on the context width and is left alone.
	 */
	@Override
	public Expression caseExprBinary(ExprBinary expr) {
		Expression result = super.caseExprBinary(expr);
		if (result != expr) {
			return result;
		}
		OpBinary op = expr.getOp();
		if ((op == OpBinary.BITAND || op == OpBinary.BITOR || op == OpBinary.BITXOR || op == OpBinary.PLUS
				|| op == OpBinary.MINUS)
				&& expr.getE1() instanceof ExprInt && expr.getE2() instanceof ExprInt
				&& (op != OpBinary.PLUS && op != OpBinary.MINUS || !inMessage(expr))) {
			ExprInt a = (ExprInt) expr.getE1();
			ExprInt b = (ExprInt) expr.getE2();
			Type ta = a.getComputedType();
			Type tb = b.getComputedType();
			if (ta instanceof TypeInt && tb instanceof TypeInt && !((TypeInt) ta).isSigned()
					&& !((TypeInt) tb).isSigned() && a.getValue().signum() >= 0 && b.getValue().signum() >= 0) {
				BigInteger value = op == OpBinary.BITAND ? a.getValue().and(b.getValue())
						: op == OpBinary.BITOR ? a.getValue().or(b.getValue())
						: op == OpBinary.BITXOR ? a.getValue().xor(b.getValue())
						: op == OpBinary.PLUS ? a.getValue().add(b.getValue()) : a.getValue().subtract(b.getValue());
				int width = Math.max(((TypeInt) ta).getSize(), ((TypeInt) tb).getSize());
				if (value.signum() >= 0 && value.bitLength() <= width) {
					ExprInt literal = ir.createExprInt(value);
					literal.setComputedType(ir.createTypeInt(width, false));
					return literal;
				}
			}
		}
		return expr;
	}

	/** Whether {@code expr} is {@code y & 2^k} (either order) with {@code k < n}. */
	private static boolean singleBitBelow(Expression expr, int n) {
		if (!(expr instanceof ExprBinary) || ((ExprBinary) expr).getOp() != OpBinary.BITAND) {
			return false;
		}
		ExprBinary and = (ExprBinary) expr;
		Expression mask = and.getE2() instanceof ExprInt ? and.getE2() : and.getE1();
		if (!(mask instanceof ExprInt)) {
			return false;
		}
		BigInteger m = ((ExprInt) mask).getValue();
		return m.signum() > 0 && m.bitCount() == 1 && m.getLowestSetBit() < n;
	}

	/** Whether {@code e} is one side of {@code == 0} / {@code != 0}. */
	private static boolean comparedToZero(Expression e) {
		if (!(e.eContainer() instanceof ExprBinary)) {
			return false;
		}
		ExprBinary cmp = (ExprBinary) e.eContainer();
		if (cmp.getOp() != OpBinary.NE && cmp.getOp() != OpBinary.EQ) {
			return false;
		}
		Expression other = cmp.getE1() == e ? cmp.getE2() : cmp.getE1();
		return other instanceof ExprInt && ((ExprInt) other).getValue().signum() == 0;
	}

	/**
	 * True inside an assert or a print: their message quotes the expression as printed
	 * (`2 + 2 == 4 first passed`), so a fold there would change the text a test prints.
	 */
	private static boolean inMessage(Expression expr) {
		InstCall call = EcoreHelper.getContainerOfType(expr, InstCall.class);
		return call != null && (call.isAssert() || call.isPrint());
	}

	@Override
	public Expression caseExprResize(ExprResize resize) {
		resize = (ExprResize) super.caseExprResize(resize);

		Expression expr = resize.getExpr();
		Type type = TypeUtil.getType(expr);
		if (!type.isInt()) {
			return resize;
		}

		TypeInt ti = (TypeInt) type;

		int targetSize = resize.getTargetSize();
		int sourceSize = ti.getSize();

		// (d) Drop a redundant low-bits mask we are about to truncate away:
		// trunc(N, x & C) == trunc(N, x) when C's low N bits are all 1, since
		// the truncation keeps only those low N bits anyway. Removes the
		// `& 0xFF`-style mask the cast pipeline emits before a narrowing cast.
		if (targetSize < sourceSize) {
			Expression unmasked = stripRedundantLowMask(expr, targetSize);
			if (unmasked != expr) {
				expr = unmasked;
				type = TypeUtil.getType(expr);
				if (!type.isInt()) {
					return resize;
				}
				ti = (TypeInt) type;
				sourceSize = ti.getSize();
			}
		}

		if (sourceSize < targetSize) {
			// (e) A zero-extended constant is just a wider constant: `n_0 = $unsigned(1'h0);` then
			// `{2'b0, n_0}` is `3'h0`. Exact: the concatenation it replaces is unsigned and
			// targetSize wide, and so is the literal. ~2270 temporaries in the IP cores, mostly
			// unrolled loop indices. A sign-extension keeps its temporary (signedness of the
			// enclosing expression).
			if (!ti.isSigned() && !indexesRamRead(resize)) {
				BigInteger value = literalValue(expr);
				if (value != null && value.signum() >= 0 && value.bitLength() <= sourceSize) {
					ExprInt literal = ir.createExprInt(value);
					literal.setComputedType(ir.createTypeInt(targetSize, false));
					return literal;
				}
			}
			return extract(ti.isSigned() ? "sext" : "zext", ti, targetSize, expr);
		} else if (targetSize < sourceSize) {
			if (assignmentTruncates(resize, targetSize, expr)) {
				return expr;
			}
			// (g) A one-bit mask tested against zero needs no truncation: in `trunc(N, y & 2^k) != 0`
			// with k < N, every bit of `y & 2^k` but bit k is 0, so the truncation changes nothing the
			// test sees (a nonzero test does not depend on width or signedness). Dropping it keeps
			// `(y & 2^k) != 0` whole, which the printer writes `x[k]` (VerilogSlice.bitTest), instead
			// of `t = x[3 : 0] & 4'h8; ... t[3 : 0] != 4'h0`.
			if (singleBitBelow(expr, targetSize) && comparedToZero(resize) && !inMessage(resize)) {
				return expr;
			}
			// (f) A truncation that is a part-select of a variable needs no temporary:
			// `dout <= size[15 : 8];`, not `size_shr_8 = (size >> 8); dout <= size_shr_8[7 : 0];`
			// (exactness: VerilogSlice). The printer emits the part-select.
			if (VerilogSlice.variable(expr, targetSize) != null) {
				ExprTypeConv sliced = ir.convert("trunc." + targetSize, expr);
				sliced.setComputedType(ir.createTypeInt(targetSize, ti.isSigned()));
				return sliced;
			}
			// (g) A truncated unsigned constant is a narrower constant: `n_5[2 : 0]` after
			// `n_5 = $unsigned(4'h5);` is `3'h5`. Exact: a part-select is unsigned and keeps the low bits.
			if (!ti.isSigned() && !inMessage(expr)) {
				BigInteger value = literalValue(expr);
				if (value != null && value.signum() >= 0) {
					ExprInt literal = ir.createExprInt(value.and(BigInteger.ONE.shiftLeft(targetSize).subtract(BigInteger.ONE)));
					literal.setComputedType(ir.createTypeInt(targetSize, false));
					return literal;
				}
			}
			// (h) A truncated left shift of a variable shifts the variable's low bits:
			// `daddr = {loadIdx[29 : 0], 2'b0};`, not `loadIdx_shl_2 = {loadIdx, 2'b0};` then
			// `daddr = loadIdx_shl_2[31 : 0];`. Exact: the low N bits of `x << k` are the low N - k bits
			// of x followed by k zeros, whatever x's sign (no bit of x above N - k reaches them), and
			// both forms are unsigned N-bit values (a part-select and a concatenation).
			// Not under a mask: `t[7]` of a temporary reads better than `({sh[6 : 0], 1'b0} & 8'h80) != 8'h0`.
			org.eclipse.emf.ecore.EObject up = resize.eContainer();
			while (up instanceof ExprResize || up instanceof ExprTypeConv) {
				up = up.eContainer();
			}
			boolean masked = up instanceof ExprBinary && ((ExprBinary) up).getOp() == OpBinary.BITAND;
			Expression shifted = inMessage(expr) || masked ? null : truncatedShift(expr, targetSize, ti.isSigned());
			if (shifted != null) {
				return shifted;
			}
			return extract("trunc", ti, targetSize, expr);
		} else {
			// unnecessary resize, ignore it and replace by expr
			return expr;
		}
	}

	/**
	 * {@code (trunc(N - k, x)) << k}, N bits, for {@code trunc(N, x << k)} with x a variable at least
	 * N - k bits wide and 0 < k < N; else null. {@code trunc(N - k, x)} is x itself at its full width,
	 * else the part-select of rule (f).
	 */
	private Expression truncatedShift(Expression expr, int targetSize, boolean signed) {
		if (!(expr instanceof ExprBinary)) {
			return null;
		}
		ExprBinary bin = (ExprBinary) expr;
		if (bin.getOp() != OpBinary.SHIFT_LEFT || !(bin.getE2() instanceof ExprInt)) {
			return null;
		}
		BigInteger k = ((ExprInt) bin.getE2()).getValue();
		if (k.signum() <= 0 || k.bitLength() > 30 || k.intValue() >= targetSize) {
			return null;
		}
		int kept = targetSize - k.intValue();
		Expression x = bin.getE1();
		// a zero-extended variable: `{{24'b0, q1a}, 8'b0}` cut to 32 bits is `{16'b0, q1a, 8'b0}`
		if (x instanceof ExprTypeConv && ((ExprTypeConv) x).getTypeName().startsWith("zext.")
				&& ((ExprTypeConv) x).getExpr() instanceof ExprVar) {
			Expression inner = ((ExprTypeConv) x).getExpr();
			Type it = TypeUtil.getType(inner);
			if (!it.isInt()) {
				return null;
			}
			int w = ((TypeInt) it).getSize();
			if (w < kept) {
				ExprTypeConv ext = ir.convert("zext." + kept, inner);
				ext.setComputedType(ir.createTypeInt(kept, false));
				return shiftOf(ext, k, targetSize, signed);
			}
			x = inner; // w >= kept: the extension adds no bit that survives; cut x itself
		}
		Type xt = TypeUtil.getType(x);
		if (!xt.isInt() || !(x instanceof ExprVar || x == bin.getE1())) {
			return null;
		}
		int width = ((TypeInt) xt).getSize();
		if (kept == width && (x instanceof ExprVar || VerilogSlice.variable(x, kept) != null)) {
			return shiftOf(x, k, targetSize, signed);
		}
		if (kept > width) {
			return null;
		}
		// the low `kept` bits: a part-select, of the variable's unsigned reading when it is bare
		if (x instanceof ExprVar) {
			org.eclipse.emf.ecore.EObject home = x.eContainer();
			ExprTypeConv u = ir.convert("unsigned", x);
			u.setComputedType(ir.createTypeInt(width, false));
			if (VerilogSlice.variable(u, kept) == null) {
				// put x back where it was: the expression stays as it came
				if (home instanceof ExprTypeConv) {
					((ExprTypeConv) home).setExpr(x);
				} else {
					bin.setE1(x);
				}
				return null;
			}
			ExprTypeConv sliced = ir.convert("trunc." + kept, u);
			sliced.setComputedType(ir.createTypeInt(kept, false));
			return shiftOf(sliced, k, targetSize, signed);
		}
		if (VerilogSlice.variable(x, kept) == null) {
			return null;
		}
		ExprTypeConv sliced = ir.convert("trunc." + kept, x);
		sliced.setComputedType(ir.createTypeInt(kept, false));
		return shiftOf(sliced, k, targetSize, signed);
	}

	private static Expression shiftOf(Expression low, BigInteger k, int targetSize, boolean signed) {
		ExprBinary result = ir.createExprBinary(low, OpBinary.SHIFT_LEFT, ir.createExprInt(k));
		result.setComputedType(ir.createTypeInt(targetSize, signed));
		return result;
	}

	/**
	 * True when the truncation can be left to the assignment itself: `i <= i + 4'h1;` instead of
	 * `i_plus_1 = (i + 4'h1); i <= i_plus_1[3 : 0];` in its own named block (TRAPS T116, ~1500
	 * sites). Exact only when all of these hold:
	 * <ul>
	 * <li>the truncation is the whole value of an assignment whose target is exactly
	 * {@code targetSize} wide -- the assignment keeps the same low bits;</li>
	 * <li>the expression uses only {@code + - *}, bitwise {@code & | ^ ~} and unary minus: the low N
	 * bits of those depend only on the low N bits of their operands, so evaluating at the target's
	 * width (Verilog sizes an expression by its context) gives the bits the wider temporary held.
	 * NOT a right shift, a division or a remainder, whose operand's upper bits reach the low ones;
	 * a comparison is a leaf -- its operands are sized among themselves, not by the context;</li>
	 * <li>no leaf is wider than the target, so nothing is truncated implicitly and no width lint
	 * is added (the temporary's own `tmp9 = a8 + b8` WIDTHEXPAND goes away).</li>
	 * </ul>
	 */
	private boolean assignmentTruncates(ExprResize resize, int targetSize, Expression expr) {
		EObject cter = resize.eContainer();
		Var target;
		if (cter instanceof InstAssign && ((InstAssign) cter).getValue() == resize) {
			target = ((InstAssign) cter).getTarget().getVariable();
		} else if (cter instanceof InstStore && ((InstStore) cter).getValue() == resize) {
			target = ((InstStore) cter).getTarget().getVariable();
		} else {
			return false;
		}
		Type type = target.getType().isArray() ? ((com.neosyn.models.ir.TypeArray) target.getType()).getElementType()
				: target.getType();
		return type.isInt() && ((TypeInt) type).getSize() == targetSize && isModular(expr, targetSize, 0);
	}

	private boolean isModular(Expression expr, int width, int depth) {
		if (depth > 32) {
			return false;
		}
		if (expr instanceof ExprBinary) {
			ExprBinary bin = (ExprBinary) expr;
			switch (bin.getOp()) {
			case PLUS: case MINUS: case TIMES: case BITAND: case BITOR: case BITXOR:
				return isModular(bin.getE1(), width, depth + 1) && isModular(bin.getE2(), width, depth + 1);
			case SHIFT_LEFT:
				// `{x[6 : 0], 1'b0}` (rule h): a leaf whose printed width is its type's width
				return isPrintedAtItsWidth(bin) && fits(bin, width);
			default:
				return bin.getOp().isComparison() && fits(bin, 1);
			}
		}
		if (expr instanceof ExprUnary) {
			ExprUnary un = (ExprUnary) expr;
			return (un.getOp() == OpUnary.BITNOT || un.getOp() == OpUnary.MINUS) && isModular(un.getExpr(), width, depth + 1);
		}
		if (expr instanceof ExprVar || expr instanceof ExprInt || expr instanceof ExprTypeConv) {
			return fits(expr, width);
		}
		return false;
	}

	/** {@code x << k} with a literal k, printed {@code {x, k'b0}}: exactly as wide as its type says. */
	private static boolean isPrintedAtItsWidth(ExprBinary shl) {
		if (!(shl.getE2() instanceof ExprInt)) {
			return false;
		}
		Type t = TypeUtil.getType(shl);
		Type xt = TypeUtil.getType(shl.getE1());
		BigInteger k = ((ExprInt) shl.getE2()).getValue();
		return t != null && xt != null && t.isInt() && xt.isInt() && k.signum() > 0 && k.bitLength() <= 30
				&& ((TypeInt) xt).getSize() + k.intValue() == ((TypeInt) t).getSize();
	}

	/** The leaf is at most {@code width} bits. */
	private static boolean fits(Expression expr, int width) {
		Type type = TypeUtil.getType(expr);
		return type != null && (type.isBool() || (type.isInt() && ((TypeInt) type).getSize() <= width));
	}

	/**
	 * If {@code expr} is a bitwise-AND with a constant whose low {@code keptBits}
	 * bits are all 1, return the other (non-constant) operand — the mask cannot
	 * affect a value that is about to be truncated to {@code keptBits} bits.
	 * Otherwise returns {@code expr} unchanged.
	 */
	private Expression stripRedundantLowMask(Expression expr, int keptBits) {
		if (!(expr instanceof ExprBinary)) {
			return expr;
		}
		ExprBinary bin = (ExprBinary) expr;
		if (bin.getOp() != OpBinary.BITAND) {
			return expr;
		}
		if (isLowBitsAllSet(bin.getE2(), keptBits)) {
			return bin.getE1();
		}
		if (isLowBitsAllSet(bin.getE1(), keptBits)) {
			return bin.getE2();
		}
		return expr;
	}

	/**
	 * True when {@code e} is (inside) the index of a load from an array that has a RAM write port
	 * (ArrayWritePort). Vivado turns such an array into flip-flops when one read has a literal
	 * address (SHA256 step 1: 3314 LUT / 2975 FF instead of 1542 / 888 with 308 LUTRAM, TRAPS T347);
	 * the read through a temporary keeps it a read port, so (e) leaves it alone there.
	 */
	private static boolean indexesRamRead(Expression e) {
		InstLoad load = EcoreHelper.getContainerOfType(e, InstLoad.class);
		if (load == null || load.getIndexes().isEmpty()) {
			return false;
		}
		Actor actor = EcoreHelper.getContainerOfType(load, Actor.class);
		Var array = load.getSource().getVariable();
		return actor != null && ArrayWritePort.ports(actor).stream().anyMatch(p -> p.array == array);
	}

	/** The value of an int literal, seen through $signed / $unsigned reinterpretations; else null. */
	private static BigInteger literalValue(Expression e) {
		while (e instanceof ExprTypeConv) {
			String name = ((ExprTypeConv) e).getTypeName();
			if (!"signed".equals(name) && !"unsigned".equals(name)) {
				return null;
			}
			e = ((ExprTypeConv) e).getExpr();
		}
		return e instanceof ExprInt ? ((ExprInt) e).getValue() : null;
	}

	/** True if {@code e} is a non-negative int literal with its low {@code n} bits all set. */
	private boolean isLowBitsAllSet(Expression e, int n) {
		if (!(e instanceof ExprInt)) {
			return false;
		}
		BigInteger value = ((ExprInt) e).getValue();
		if (value.signum() < 0) {
			// Negative literal (e.g. a sign-extended all-ones mask) — be
			// conservative and leave it alone.
			return false;
		}
		BigInteger lowMask = BigInteger.ONE.shiftLeft(n).subtract(BigInteger.ONE);
		return value.and(lowMask).equals(lowMask);
	}

	/**
	 * A name that says what the temporary HOLDS: {@code i + 1} is {@code i_plus_1}, {@code srcIp >> 16}
	 * is {@code srcIp_shr_16}, {@code (ttl - 1) << 8} is {@code ttl_minus_1_shl_8}. An expression too
	 * involved to spell in {@value #MAX_NAME} characters takes the name of the variable it is
	 * assigned to plus {@code _value} ({@code header_value}), failing that {@code value}.
	 *
	 * <p>Decision S186: temporaries are named after the value they hold. They used to be named after
	 * constellations ({@code orion}, {@code lyra}, ...) -- 5911 declarations across the IP cores that
	 * told a reader nothing.
	 */
	private static String nameFor(Expression expr, Instruction inst) {
		String spelled = spell(expr, 3);
		if (spelled != null && spelled.length() <= MAX_NAME) {
			// a bare constant spells as a number, and an identifier cannot start with a digit
			return identifier(spelled);
		}
		String target = null;
		if (inst instanceof InstStore) {
			target = ((InstStore) inst).getTarget().getVariable().getName();
		} else if (inst instanceof InstAssign) {
			target = ((InstAssign) inst).getTarget().getVariable().getName();
		}
		return target != null ? identifier(target + "_value") : "value";
	}

	/** Spells {@code e} as an identifier, or null when it cannot (too deep, or an unhandled form). */
	private static String spell(Expression e, int depth) {
		if (e instanceof ExprVar) {
			Var v = ((ExprVar) e).getUse().getVariable();
			return v == null || v.getName() == null ? null : identifier(v.getName());
		}
		if (e instanceof ExprInt) {
			BigInteger n = ((ExprInt) e).getValue();
			return n.signum() < 0 ? "neg" + n.negate() : n.toString();
		}
		if (depth <= 0) {
			return null;
		}
		if (e instanceof ExprResize) {
			return spell(((ExprResize) e).getExpr(), depth);
		}
		if (e instanceof ExprTypeConv) {
			return spell(((ExprTypeConv) e).getExpr(), depth);
		}
		if (e instanceof ExprUnary) {
			ExprUnary u = (ExprUnary) e;
			String x = spell(u.getExpr(), depth - 1);
			String op = u.getOp() == OpUnary.MINUS ? "neg" : u.getOp() == OpUnary.BITNOT ? "not" : "lnot";
			return x == null ? null : identifier(op + "_" + x);
		}
		if (e instanceof ExprBinary) {
			ExprBinary b = (ExprBinary) e;
			String op = word(b.getOp());
			Expression left = b.getE1();
			Expression right = b.getE2();
			// a constant reads better last when the order does not matter: `length_plus_20`
			if (commutative(b.getOp()) && left instanceof ExprInt && !(right instanceof ExprInt)) {
				Expression t = left;
				left = right;
				right = t;
			}
			String l = spell(left, depth - 1);
			String r = spell(right, depth - 1);
			return op == null || l == null || r == null ? null : identifier(l + "_" + op + "_" + r);
		}
		return null;
	}

	private static String word(OpBinary op) {
		switch (op) {
		case PLUS: return "plus";
		case MINUS: return "minus";
		case TIMES: return "times";
		case DIV: case DIV_INT: return "div";
		case MOD: return "mod";
		case SHIFT_LEFT: return "shl";
		case SHIFT_RIGHT: return "shr";
		case BITAND: return "and";
		case BITOR: return "or";
		case BITXOR: return "xor";
		case LOGIC_AND: return "land";
		case LOGIC_OR: return "lor";
		case EQ: return "eq";
		case NE: return "ne";
		case LT: return "lt";
		case LE: return "le";
		case GT: return "gt";
		case GE: return "ge";
		default: return null;
		}
	}

	private static boolean commutative(OpBinary op) {
		switch (op) {
		case PLUS: case TIMES: case BITAND: case BITOR: case BITXOR: case LOGIC_AND: case LOGIC_OR:
		case EQ: case NE:
			return true;
		default:
			return false;
		}
	}

	/** A Verilog identifier cannot start with a digit. */
	private static String identifier(String name) {
		return !name.isEmpty() && Character.isDigit(name.charAt(0)) ? "n_" + name : name;
	}

	private Expression extract(String operation, TypeInt source, int targetSize, Expression expr) {
		if (!expr.isExprVar()) {
			// must extract expr into a holding variable before resizing it
			Type type = ir.createTypeInt(source.getSize(), source.isSigned());
			Instruction inst = EcoreHelper.getContainerOfType(expr, Instruction.class);
			String name = nameComputer.getUniqueName(nameFor(expr, inst));
			Var resizeTmp = ir.newTempLocalVariable(getProcedure(), type, name);
			EXTRACTED.add(resizeTmp);

			if (inst == null) {
				Block block = EcoreHelper.getContainerOfType(expr, Block.class);
				List<Block> blocks = EcoreHelper.getContainingList(block);
				BlockBasic blockBasic = ir.createBlockBasic();
				blocks.add(blocks.indexOf(block), blockBasic);
				blockBasic.add(ir.createInstAssign(resizeTmp, expr));
			} else {
				BlockBasic block = (BlockBasic) inst.eContainer();
				block.add(block.indexOf(inst), ir.createInstAssign(resizeTmp, expr));
			}

			expr = ir.createExprVar(resizeTmp);
		}

		ExprTypeConv truncated = ir.convert(operation + "." + targetSize, expr);
		truncated.setComputedType(ir.createTypeInt(targetSize, source.isSigned()));
		return truncated;
	}

	@Override
	public void setProcedure(Procedure procedure) {
		if (nameComputer == null) {
			// Every name the module can refer to, not just its state variables: a temporary is
			// declared inside a named block, where it SHADOWS any outer name spelled the same.
			// Measured: `$signed(b)` spelled `b` shadowed the port `b` in Divide, and four IP
			// gates failed. Ports and their valid/ready, every procedure's locals and parameters,
			// function names, FSM states.
			Entity entity = EcoreHelper.getContainerOfType(procedure, Entity.class);
			Set<String> taken = new HashSet<>();
			for (Iterator<EObject> it = entity.eAllContents(); it.hasNext();) {
				EObject o = it.next();
				if (o instanceof Var) {
					taken.add(((Var) o).getName());
				} else if (o instanceof Procedure) {
					taken.add(((Procedure) o).getName());
				} else if (o instanceof State) {
					taken.add(((State) o).getName());
				}
			}
			taken.remove(null);
			nameComputer = new UniqueNameComputer(taken);
		}

		super.setProcedure(procedure);
	}

}
