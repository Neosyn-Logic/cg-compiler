/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.CgConstants.NAME_SIZEOF;
import static com.neosyn.cg.validation.IssueCodes.ERR_NARROWING;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.util.TypePrinter;
import java.math.BigInteger;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/** The "a wider value needs a cast" rule, and the declared (storage) type of a value it is judged on. */
final class NarrowingChecker extends Checker {

	/** Longest value text quoted in the suggested cast. */
	private static final int MAX_QUOTED_VALUE = 40;

	private final TypeContext context;

	NarrowingChecker(ValidationMessageAcceptor acceptor, TypeContext context) {
		super(acceptor);
		this.context = context;
	}

	/**
	 * Checks "a wider VALUE needs a cast". Arithmetic widens in C⏚ ({@code u8 + 1} is u9), and wrapping at
	 * the target width is what hardware does, so {@code c = c + 1} must stay legal. What a cast must state is
	 * storing a value that was DECLARED wider -- a variable, a port read, a literal, a cast -- into a narrower
	 * target: {@code u8 t = w} with a u16 {@code w} would truncate with no message. Reports
	 * {@code ERR_NARROWING} and returns true when it does.
	 */
	boolean checkNarrowing(Type target, CgExpression value, EObject source, EStructuralFeature feature, int index) {
		if (!(target instanceof TypeInt targetInt) || value == null) {
			return false;
		}
		if (!(storageType(value) instanceof TypeInt stored)) {
			return false;
		}

		int lost = stored.getSize() - targetInt.getSize();
		if (lost <= 0) {
			return false;
		}

		String targetName = new TypePrinter().toString(target);
		error("A " + new TypePrinter().toString(stored) + " value does not fit in " + targetName + ": " + lost
				+ " bit" + (lost == 1 ? "" : "s") + " would be lost. Write `" + suggestedCast(targetName, value)
				+ "` if the truncation is meant", source, feature, index, ERR_NARROWING);
		return true;
	}

	/** The cast to suggest: the value as written when it is short and has no blank, else `(...)`. */
	private static String suggestedCast(String targetName, CgExpression value) {
		String text = NodeModelUtils.getTokenText(NodeModelUtils.findActualNodeFor(value));
		boolean quotable = text != null && text.length() <= MAX_QUOTED_VALUE && !text.contains(" ");
		return "(" + targetName + ") " + (quotable ? text : "(...)");
	}

	/**
	 * The type a value was declared with: a variable, port read, literal, cast or call keeps its own type;
	 * {@code + - * / % & | ^} and a {@code ?:} take the widest operand, a shift its left operand, so the
	 * growth an operator adds is not counted against the target.
	 */
	Type storageType(CgExpression e) {
		Type type = context.typeOf(e);
		if (!(type instanceof TypeInt typeInt)) {
			return type;
		}

		Integer size = storageSize(e);
		if (size == null || size >= typeInt.getSize()) {
			return type;
		}
		return IrFactory.eINSTANCE.createTypeInt(size, typeInt.isSigned());
	}

	/** The width of the declared operands of {@code e}; null when some operand has no integer type. */
	private Integer storageSize(CgExpression e) {
		// A compile-time constant counts at its VALUE's width, as a literal does: `round = Nr` with
		// `const int Nr = 10` is a 4-bit value, not an i32.
		Integer constantSize = constantSize(e);
		if (constantSize != null) {
			return constantSize;
		}

		if (e instanceof ExpressionBinary binary && keepsOperandWidth(OpBinary.getOperator(binary.getOperator()))) {
			return binaryStorageSize(binary);
		}
		if (e instanceof ExpressionUnary unary && !NAME_SIZEOF.equals(unary.getOperator())) {
			return storageSize(unary.getExpression());
		}
		if (e instanceof ExpressionIf conditional) {
			return max(storageSize(conditional.getThen()), storageSize(conditional.getElse()));
		}

		Type type = e == null ? null : context.typeOf(e);
		return type instanceof TypeInt typeInt ? typeInt.getSize() : null;
	}

	private Integer constantSize(CgExpression e) {
		Object constant = e == null ? null : context.tryEvaluate(e);
		return constant instanceof BigInteger value ? IrFactory.eINSTANCE.createTypeIntOrUint(value).getSize() : null;
	}

	/** A shift keeps the width of its left operand; the other operators listed take the widest operand. */
	private Integer binaryStorageSize(ExpressionBinary binary) {
		OpBinary op = OpBinary.getOperator(binary.getOperator());
		if (op == OpBinary.SHIFT_LEFT || op == OpBinary.SHIFT_RIGHT) {
			return storageSize(binary.getLeft());
		}
		return max(storageSize(binary.getLeft()), storageSize(binary.getRight()));
	}

	/** Whether the declared width of the result is that of the operands: shifts and arithmetic, not compares. */
	private static boolean keepsOperandWidth(OpBinary op) {
		boolean shift = op == OpBinary.SHIFT_LEFT || op == OpBinary.SHIFT_RIGHT;
		return shift || takesWidestOperand(op);
	}

	private static boolean takesWidestOperand(OpBinary op) {
		boolean bitwise = op == OpBinary.BITAND || op == OpBinary.BITOR || op == OpBinary.BITXOR;
		return op != null && (op.isArithmetic() || op == OpBinary.MOD || bitwise);
	}

	private static Integer max(Integer a, Integer b) {
		return a == null || b == null ? null : Math.max(a, b);
	}
}
