/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.CgConstants.PROP_READ;
import static com.neosyn.cg.validation.IssueCodes.WARN_ALWAYS_SAME_COMPARE;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementBreak;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementReturn;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.validation.ValueRanges.Interval;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.util.TypePrinter;
import java.math.BigInteger;
import java.util.Locale;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * Warns about a compare of a variable or port value with a constant whose result the DECLARED TYPE fixes:
 * {@code u4 i; for (i = 0; i < 16; i++)} never ends, {@code u8 v; if (v > 255)} never runs. Only the width
 * of the type is used, never what the program stores in the variable. It stays silent when the width or the
 * constant comes from a parameter, since the same line may be right for another specialisation.
 */
final class CompareWarnings extends Checker {

	private final TypeContext context;

	private final FixedDeclarations fixed = new FixedDeclarations();

	CompareWarnings(ValidationMessageAcceptor acceptor, TypeContext context) {
		super(acceptor);
		this.context = context;
	}

	/** Reports {@code expression} when it compares a typed value with a constant the type cannot tell apart. */
	void warnIfAlwaysSame(OpBinary op, ExpressionBinary expression) {
		if (op == null || !op.isComparison()) {
			return;
		}
		CgExpression left = expression.getLeft();
		CgExpression right = expression.getRight();
		if (fixed.isConstantExpression(right)) {
			check(op, expression, left, right);
		} else if (fixed.isConstantExpression(left)) {
			check(mirrored(op), expression, right, left);
		}
	}

	/** {@code value op constant}, where {@code op} is already turned so that the value is on the left. */
	private void check(OpBinary op, ExpressionBinary expression, CgExpression value, CgExpression constant) {
		Variable variable = readVariable(value);
		if (variable == null || !fixed.hasFixedType(variable) || isUnrolledCounter(variable, expression)) {
			return;
		}
		if (!(context.tryTypeOf(value) instanceof TypeInt type)
				|| !(context.tryEvaluate(constant) instanceof BigInteger number)
				|| !(context.tryTypeOf(constant) instanceof TypeInt constantType)
				|| !holds(constantType, number)) {
			return;
		}

		Interval range = ValueRanges.rangeOf(type);
		Boolean result = fixedResult(op, range, number);
		if (result != null) {
			String advice = advice(op, variable, type, number, neededType(op, range, number));
			report(expression, variable, type, number, result, advice);
		}
	}

	/** Places the warning on the compare as written, or on its {@code switch} case. */
	private void report(ExpressionBinary expression, Variable variable, TypeInt type, BigInteger number,
			boolean result, String advice) {
		// The compare of a `switch` case is built by the linker and has no text of its own
		boolean written = NodeModelUtils.getNode(expression) != null;
		String compare = written ? sourceText(expression) : "case " + number;
		EObject place = written ? expression : EcoreUtil2.getContainerOfType(expression, Branch.class);
		warning(message(compare, expression, variable, type, result, advice), place, null, INSIGNIFICANT_INDEX,
				WARN_ALWAYS_SAME_COMPARE);
	}

	/**
	 * Whether the constant's type holds the value computed for it. It does not for a {@code ~} of a literal
	 * ({@code ~0} is computed as -1 but typed unsigned): the hardware then compares a bit pattern, so no
	 * verdict can be given from the number.
	 */
	private static boolean holds(TypeInt constant, BigInteger number) {
		return Interval.of(number).isInside(ValueRanges.rangeOf(constant));
	}

	/**
	 * Whether {@code variable} counts a {@code for} around {@code node} that can be unrolled at compile time (no
	 * fence, port access, break or continue). The unroller counts with plain numbers, so {@code u4 i; i < 16}
	 * ends there and the declared width never comes into play.
	 */
	private boolean isUnrolledCounter(Variable variable, EObject node) {
		for (EObject o = node; o != null; o = o.eContainer()) {
			if (o instanceof StatementLoop loop && loop.getAfter() != null && counts(loop, variable)
					&& CgUtil.isLoopSimple(context.instantiator(), context.entity(), loop)
					&& !CgUtil.loopSubtreeHasLoopControl(loop)) {
				return true;
			}
		}
		return false;
	}

	/** Whether the header of the {@code for} starts {@code variable}. */
	private static boolean counts(StatementLoop loop, Variable variable) {
		if (loop.getInit() instanceof StatementVariable declaration) {
			return declaration.getVariables().contains(variable);
		}
		return loop.getInit() instanceof StatementAssign assign && assign.getTarget().getSource() != null
				&& assign.getTarget().getSource().getVariable() == variable;
	}

	/** The declared variable, port or struct field that {@code e} reads as it is; null for anything else. */
	private static Variable readVariable(CgExpression e) {
		if (!(e instanceof ExpressionVariable ref) || ref.getSource() == null || ref.getSliceHigh() != null) {
			return null;
		}
		String property = ref.getPropertyName();
		if (property != null && !PROP_READ.equals(property)) {
			return null;
		}

		Variable variable = ref.getSource().getVariable();
		return variable == null || variable.eIsProxy() || !isData(variable) ? null : variable;
	}

	/** Whether the name holds a value at run time: neither a constant nor a function. */
	private static boolean isData(Variable variable) {
		return !CgUtil.isFunction(variable) && !CgUtil.isConstant(variable);
	}

	/** The operator to use when the two operands are swapped. */
	private static OpBinary mirrored(OpBinary op) {
		return switch (op) {
			case LT -> OpBinary.GT;
			case LE -> OpBinary.GE;
			case GT -> OpBinary.LT;
			case GE -> OpBinary.LE;
			default -> op;
		};
	}

	/** What {@code v op c} gives for EVERY v of the range, or null when it depends on v. */
	private static Boolean fixedResult(OpBinary op, Interval range, BigInteger c) {
		BigInteger low = range.low();
		BigInteger high = range.high();
		return switch (op) {
			case LT -> decided(high.compareTo(c) < 0, low.compareTo(c) >= 0);
			case LE -> decided(high.compareTo(c) <= 0, low.compareTo(c) > 0);
			case GT -> decided(low.compareTo(c) > 0, high.compareTo(c) <= 0);
			case GE -> decided(low.compareTo(c) >= 0, high.compareTo(c) < 0);
			case EQ -> decided(false, c.compareTo(low) < 0 || c.compareTo(high) > 0);
			case NE -> decided(c.compareTo(low) < 0 || c.compareTo(high) > 0, false);
			default -> null;
		};
	}

	private static Boolean decided(boolean always, boolean never) {
		if (always) {
			return Boolean.TRUE;
		}
		return never ? Boolean.FALSE : null;
	}

	/** The narrowest type holding both the current range and the values on the two sides of the compare. */
	private static String neededType(OpBinary op, Interval range, BigInteger c) {
		Interval edge = switch (op) {
			case LT, GE -> new Interval(c.subtract(BigInteger.ONE), c);
			case LE, GT -> new Interval(c, c.add(BigInteger.ONE));
			default -> Interval.of(c);
		};
		Interval needed = range.union(edge);
		if (needed.low().signum() >= 0) {
			return "u" + needed.high().bitLength();
		}
		return "i" + (Math.max(needed.high().bitLength(), needed.low().negate().subtract(BigInteger.ONE).bitLength())
				+ 1);
	}

	/**
	 * What to write instead. {@code u8 x; x == -1} is most often meant as "all ones", so for an equality with a
	 * negative constant on an unsigned value the advice is the unsigned constant with the same bits.
	 */
	private static String advice(OpBinary op, Variable variable, TypeInt type, BigInteger c, String needed) {
		int size = type.getSize();
		boolean equality = op == OpBinary.EQ || op == OpBinary.NE;
		if (equality && !type.isSigned() && c.signum() < 0 && c.not().bitLength() < size) {
			String bits = "0x" + c.add(BigInteger.ONE.shiftLeft(size)).toString(16).toUpperCase(Locale.ROOT);
			String meant = c.equals(BigInteger.ONE.negate()) ? "all ones" : "the bits of " + c;
			return "An unsigned value is never negative: for " + meant + " write " + bits + ".";
		}
		return "Declare " + variable.getName() + " as " + needed
				+ " if it must go past that range, else fix or remove the compare.";
	}

	private static String message(String compare, ExpressionBinary expression, Variable variable, TypeInt type,
			boolean result, String advice) {
		Interval range = ValueRanges.rangeOf(type);
		String name = variable.getName();
		return "`" + compare + "` is always " + result + ": " + name + " is "
				+ new TypePrinter().toString(type) + " (" + range.low() + ".." + range.high() + ")"
				+ loopConsequence(expression, result) + ". " + advice;
	}

	/** What the fixed result does to a loop whose whole condition is this compare. */
	private static String loopConsequence(ExpressionBinary expression, boolean result) {
		if (!(expression.eContainer() instanceof StatementLoop loop)
				|| expression.eContainingFeature() != Literals.STATEMENT_LOOP__CONDITION) {
			return "";
		}
		if (!result) {
			return ", so the loop body never runs";
		}
		boolean otherExit = !EcoreUtil2.getAllContentsOfType(loop.getBody(), StatementBreak.class).isEmpty()
				|| !EcoreUtil2.getAllContentsOfType(loop.getBody(), StatementReturn.class).isEmpty();
		return otherExit ? ", so this condition never ends the loop" : ", so the loop never ends";
	}

	/** The compare as written, on one line. */
	private static String sourceText(ExpressionBinary expression) {
		return NodeModelUtils.getTokenText(NodeModelUtils.getNode(expression)).replaceAll("\\s+", " ");
	}
}
