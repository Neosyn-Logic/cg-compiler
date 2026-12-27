/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.WARN_NOT_OF_NARROWER;
import static com.neosyn.cg.validation.IssueCodes.WARN_SUM_WRAPS;
import static com.neosyn.cg.validation.IssueCodes.WARN_UNSIGNED_SUB_WRAPS;
import static com.neosyn.cg.validation.IssueCodes.WARN_UNSIGNED_WIDENED_TO_SIGNED;
import static com.neosyn.cg.validation.IssueCodes.WARN_WIDE_MULTIPLY;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.cg.internal.validation.ValueRanges.Interval;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.util.TypePrinter;
import java.math.BigInteger;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * The warnings about a value that wraps or widens in a way the C rules would not: {@code ~} of a narrower
 * operand, sums that overflow their target, unsigned subtractions that go negative, unsigned values widened
 * to signed, and multiplies too wide for one DSP.
 */
final class WrapWarnings extends Checker {

	/** Fixed-point words are 16 bits or more; bytes and pixels (8 bits) are widened on purpose. */
	private static final int MIN_WORD_BITS = 16;

	/** DSP48E1 signed multiplier ports (Xilinx 7-series): 25 x 18 bits. */
	private static final int DSP_BIG = 25;

	private static final int DSP_SMALL = 18;

	/** Longest operand text quoted in a message before it is shortened. */
	private static final int MAX_OPERAND_TEXT = 40;

	private final TypeContext context;

	private final ValueRanges ranges;

	private final AccumulationBounds accumulations;

	WrapWarnings(ValidationMessageAcceptor acceptor, TypeContext context, ValueRanges ranges,
			AccumulationBounds accumulations) {
		super(acceptor);
		this.context = context;
		this.ranges = ranges;
		this.accumulations = accumulations;
	}

	/**
	 * Warns about a {@code ~} of a narrower variable or named constant next to a wider operand. A {@code ~}
	 * of literals takes the other operand's width (the C rule, {@link Typer#takesWiderOperandsType}); this
	 * one keeps its declared type, which is kept on purpose, with this warning. Measured on the fast
	 * simulator, iverilog and GHDL (all agree): with {@code u8 x; u5 y}, {@code x & ~y} is typed u5, so
	 * {@code (x & ~y) == 6} compares 5 bits and matches 0xFE, and {@code x + ~y}, {@code x - ~y},
	 * {@code x * ~y} flip the bits up to the result's width (x + 0x1E7). Under {@code |}, {@code ^} and the
	 * compares the three back ends already give C's value, so those are not warned. The message names the
	 * cast that gives C's value; the editor's quick fix (CgCodeActionService) applies it.
	 */
	void warnIfNotOfNarrower(OpBinary op, CgExpression operand, Type type, Type other, ExpressionBinary expression) {
		boolean widthMatters = op == OpBinary.BITAND || op == OpBinary.PLUS || op == OpBinary.MINUS
				|| op == OpBinary.TIMES;
		if (!widthMatters || !isTildeOfNarrower(op, operand)) {
			return;
		}
		boolean narrowerThanOther = type instanceof TypeInt narrow && other instanceof TypeInt wide
				&& wide.getSize() > narrow.getSize();
		if (!narrowerThanOther) {
			return;
		}

		CgExpression inner = ((ExpressionUnary) operand).getExpression();
		INode node = NodeModelUtils.findActualNodeFor(inner);
		if (node == null) {
			return;
		}

		String text = NodeModelUtils.getTokenText(node);
		String fix = "~(" + new TypePrinter().toString(other) + ") "
				+ (inner instanceof ExpressionVariable ? text : "(" + text + ")");
		String message = op == OpBinary.BITAND ? notOfNarrowerInAnd(text, type, other, fix)
				: notOfNarrowerInArithmetic(op, expression, text, other, fix);
		warning(message, operand, null, INSIGNIFICANT_INDEX, WARN_NOT_OF_NARROWER);
	}

	/** A `~x` that keeps the width of x instead of taking the other operand's, as the C rule would. */
	private static boolean isTildeOfNarrower(OpBinary op, CgExpression operand) {
		return operand instanceof ExpressionUnary unary && "~".equals(unary.getOperator())
				&& !Typer.takesWiderOperandsType(op, operand);
	}

	private static String notOfNarrowerInAnd(String text, Type type, Type other, String fix) {
		String narrow = new TypePrinter().toString(type);
		return "`~" + text + "` is computed at the width of `" + text + "` (" + narrow
				+ "), not of the other operand (" + new TypePrinter().toString(other)
				+ ") as in C: this `&` is typed " + narrow
				+ ", so a compare or a store can drop its high bits. To flip all " + ((TypeInt) other).getSize()
				+ " bits, cast first: `" + fix + "`";
	}

	private String notOfNarrowerInArithmetic(OpBinary op, ExpressionBinary expression, String text, Type other,
			String fix) {
		Type result = context.typeOf(expression);
		return "`~" + text + "` does not take the width of the other operand (" + new TypePrinter().toString(other)
				+ ") as in C: in this `" + op.getText() + "` its bits are flipped up to the result's width"
				+ (result instanceof TypeInt ? " (" + new TypePrinter().toString(result) + ")" : "")
				+ ". To flip only " + ((TypeInt) other).getSize() + " bits, cast first: `" + fix + "`";
	}

	/**
	 * Warns when a {@code +} or {@code *} of two NON-constant operands is stored into a narrower integer,
	 * naming the width that fits: {@code u8 s = a + b + c + d;} otherwise compiles without a word and the sum
	 * wraps at 8 bits. {@code i = i + 1} (a constant operand) and an explicit cast (the wrap is intended)
	 * stay silent.
	 */
	void warnIfSumWraps(Type target, EObject expr, EObject source, EStructuralFeature feature, int index) {
		if (!(expr instanceof ExpressionBinary binary) || !(target instanceof TypeInt targetInt)) {
			return;
		}

		if (!isSumOrProductOfRuntimeValues(binary)) {
			return;
		}
		if (source instanceof StatementAssign assign && accumulations.isBounded(assign, targetInt)) {
			return;
		}

		// The VALUE range, not the type width: each `+` widens the type by a bit, but four u8 only reach 1020
		// (10 bits, not 11), and `(i64) (i32) a * (i64) (i32) b` fits an i64 although the type says 128 bits.
		// Comparing widths flagged correct code (a multiply-high, an image kernel).
		Interval reached = ranges.range(binary);
		if (reached == null || reached.isInside(ValueRanges.rangeOf(targetInt))) {
			return;
		}

		String kind = "+".equals(binary.getOperator()) ? "sum" : "product";
		warning(sumWrapsMessage(targetInt, reached, kind), source, feature, index, WARN_SUM_WRAPS);
	}

	/** A {@code +} or {@code *} none of whose operands is a constant. */
	private boolean isSumOrProductOfRuntimeValues(ExpressionBinary binary) {
		boolean sumOrProduct = "+".equals(binary.getOperator()) || "*".equals(binary.getOperator());
		return sumOrProduct && !ranges.isConstant(binary.getLeft()) && !ranges.isConstant(binary.getRight());
	}

	private static String sumWrapsMessage(TypeInt target, Interval reached, String kind) {
		Interval capacity = ValueRanges.rangeOf(target);
		boolean signed = reached.low().signum() < 0;
		int bits = signed ? Math.max(reached.high().bitLength(),
				reached.low().negate().subtract(BigInteger.ONE).bitLength()) + 1 : reached.high().bitLength();
		return "This " + kind + " can reach " + reached.low() + ".." + reached.high() + " but is stored in "
				+ new TypePrinter().toString(target) + " (" + capacity.low() + ".." + capacity.high()
				+ ") -- it wraps before it is used. Declare the variable " + (signed ? "i" : "u") + bits
				+ ", or cast it if the wrap is intended.";
	}

	/**
	 * Warns when an unsigned {@code a - b} whose value range goes below 0 lands in a SIGNED place: a cast to
	 * a signed type, or a signed variable. {@code (int<9>) (10 * r - 20)} with {@code u3 r} is 236 for
	 * r = 0 in every back end, because the subtraction is unsigned and wraps at its own width before the
	 * cast extends it. A counter's {@code i - 1} into an unsigned variable is the intended wrap and stays
	 * silent. The value is kept (it is what the hardware does); the message gives the fix.
	 */
	void warnIfUnsignedSubWraps(Type target, EObject expr, EObject source, EStructuralFeature feature, int index) {
		if (!(expr instanceof ExpressionBinary binary) || !(target instanceof TypeInt targetInt)
				|| !targetInt.isSigned() || !"-".equals(binary.getOperator())) {
			return;
		}

		if (!(context.tryTypeOf(binary) instanceof TypeInt type) || type.isSigned()) {
			return;
		}

		Interval reached = ranges.range(binary);
		if (reached == null || reached.low().signum() >= 0) {
			return;
		}

		String signedName = new TypePrinter().toString(target);
		warning("This subtraction is unsigned (" + new TypePrinter().toString(type) + "): it can go below 0 ("
				+ reached.low() + ".." + reached.high()
				+ ") and then wraps to a large positive value before it becomes " + signedName
				+ ". Make an operand signed first, e.g. `(" + signedName + ") a - b` instead of `(" + signedName
				+ ") (a - b)`.", source, feature, index, WARN_UNSIGNED_SUB_WRAPS);
	}

	/**
	 * Warns about {@code (int<64>) v} of an unsigned {@code u32 v}: it zero-extends (the C rule), so a
	 * negative two's-complement value (a Q16.16 number on a u32 port) turns into a large positive one. It
	 * fires only when the cast is an operand of arithmetic (+ - * &lt;&lt; or a comparison) and its value is
	 * not a constant and has at least 16 bits (u8 pixels and bytes are silent); same-width casts,
	 * unsigned-to-unsigned, signed-to-signed and plain assignments stay silent.
	 */
	void warnIfUnsignedWidenedToSigned(Type source, Type target, CgExpression operand, ExpressionCast cast) {
		if (!(source instanceof TypeInt from) || !(target instanceof TypeInt to)) {
			return;
		}
		if (!isWordWidenedToSigned(from, to) || !isWideningArithmeticContext(cast)) {
			return;
		}
		if (context.evaluate(operand) instanceof BigInteger) {
			return;
		}

		String name = operandText(operand);
		String signed = "int<" + from.getSize() + ">";
		String dst = "int<" + to.getSize() + ">";
		warning("'(" + dst + ") " + name + "' zero-extends the unsigned u" + from.getSize() + " '" + name + "' to "
				+ dst + ", so a negative two's-complement value becomes large and positive. Fix: if it holds signed "
				+ "data, cast through the same-width signed type first: '(" + dst + ") (" + signed + ") " + name
				+ "'; if it is truly unsigned, write '(" + dst + ") (u" + to.getSize() + ") " + name
				+ "' or '// cg-allow unsignedWidenedToSigned: <reason>'.",
				cast, null, INSIGNIFICANT_INDEX, WARN_UNSIGNED_WIDENED_TO_SIGNED);
	}

	/**
	 * Whether an unsigned word is widened to a signed type by two bits or more. An 8-bit source is a byte
	 * or a pixel (widening it on purpose is common), and widening by exactly ONE bit (u16 to int<17>) is
	 * the standard idiom for subtracting unsigned values exactly: every u16 stays non-negative, so it cannot
	 * reinterpret signed data of the source width. The customer bug is u32 to int<64>.
	 */
	private static boolean isWordWidenedToSigned(TypeInt from, TypeInt to) {
		boolean widensUnsignedToSigned = !from.isSigned() && to.isSigned() && to.getSize() > from.getSize();
		return widensUnsignedToSigned && from.getSize() >= MIN_WORD_BITS && to.getSize() != from.getSize() + 1;
	}

	/**
	 * True when the cast value feeds arithmetic or a comparison: operand of a binary + - * &lt;&lt; or
	 * comparison, operand of unary minus, or the value of a compound assignment (+= -= *= &lt;&lt;=). A plain
	 * {@code =} is not.
	 */
	private static boolean isWideningArithmeticContext(ExpressionCast cast) {
		Object parent = cast.eContainer();
		if (parent instanceof ExpressionBinary binary) {
			return isWideningBinaryOperator(OpBinary.getOperator(binary.getOperator()));
		}
		if (parent instanceof ExpressionUnary unary) {
			return "-".equals(unary.getOperator());
		}
		return parent instanceof StatementAssign assign && isWideningCompoundOperator(assign.getOp());
	}

	private static boolean isWideningBinaryOperator(OpBinary op) {
		boolean arithmetic = op == OpBinary.TIMES || op == OpBinary.PLUS || op == OpBinary.MINUS
				|| op == OpBinary.SHIFT_LEFT;
		return op != null && (arithmetic || op.isComparison());
	}

	private static boolean isWideningCompoundOperator(String op) {
		return "+=".equals(op) || "-=".equals(op) || "*=".equals(op) || "<<=".equals(op);
	}

	/**
	 * Hints about {@code a * b} of two runtime operands that does not fit ONE DSP48E1 multiplier (25 x 18
	 * signed, either way round). It is a single combinational multiplier chained over several DSPs; that
	 * path sets Fmax. A constant operand folds to shifts and adds, so only a genuine variable * variable
	 * product is flagged. An unsigned operand counts one more bit (the DSP is signed). A hint, not an error:
	 * the product is correct.
	 */
	void checkWideMultiply(OpBinary op, CgExpression e1, CgExpression e2, Type t1, Type t2,
			ExpressionBinary expression) {
		if (op != OpBinary.TIMES || !(t1 instanceof TypeInt int1) || !(t2 instanceof TypeInt int2)) {
			return;
		}
		if (context.evaluate(e1) instanceof BigInteger || context.evaluate(e2) instanceof BigInteger) {
			return;
		}

		// A widening cast ((i34) x with x an i17) costs nothing in hardware: size the multiplier by x.
		TypeInt r1 = realOperandType(e1, int1);
		TypeInt r2 = realOperandType(e2, int2);
		int big = Math.max(signedBits(r1), signedBits(r2));
		int small = Math.min(signedBits(r1), signedBits(r2));
		if (big <= DSP_BIG && small <= DSP_SMALL) {
			return;
		}

		// Tiles of 25 x 18; the wider operand goes on the 25-bit port.
		int bigTiles = (big + DSP_BIG - 1) / DSP_BIG;
		int smallTiles = (small + DSP_SMALL - 1) / DSP_SMALL;
		int dsps = bigTiles * smallTiles;
		warning("'" + operandText(e1) + " * " + operandText(e2) + "' multiplies a " + r1.getSize() + "-bit by a "
				+ r2.getSize() + "-bit runtime value in one cycle: about " + dsps
				+ " DSP48E1 (25x18 each) chained, and that combinational path limits Fmax. Fix: use "
				+ "std.math.Multiply (pipelined, 3 clocks per pair), or narrow an operand to fit 25x18, or split "
				+ "the multiply over several cycles.", expression, null, INSIGNIFICANT_INDEX, WARN_WIDE_MULTIPLY);
	}

	/** Bits the operand needs in a signed DSP port: an unsigned value needs one more than its size. */
	private static int signedBits(TypeInt t) {
		return t.getSize() + (t.isSigned() ? 0 : 1);
	}

	/** Peels widening casts: the type of the value the cast really carries. */
	private TypeInt realOperandType(CgExpression e, TypeInt t) {
		TypeInt carried = t;
		CgExpression current = e;
		while (current instanceof ExpressionCast cast) {
			CgExpression inner = cast.getExpression();
			Type innerType = inner == null ? null : context.typeOf(inner);
			if (!(innerType instanceof TypeInt innerInt) || signedBits(innerInt) > signedBits(carried)) {
				break;
			}
			carried = innerInt;
			current = inner;
		}
		return carried;
	}

	/** The operand as written, on one line and shortened for a message. */
	private static String operandText(CgExpression e) {
		ICompositeNode node = NodeModelUtils.getNode(e);
		String text = node == null ? "operand" : node.getText().trim().replaceAll("\\s+", " ");
		return text.length() > MAX_OPERAND_TEXT ? text.substring(0, MAX_OPERAND_TEXT - 3) + "..." : text;
	}
}
