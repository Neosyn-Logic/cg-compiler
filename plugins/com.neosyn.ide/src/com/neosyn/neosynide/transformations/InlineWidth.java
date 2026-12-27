/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstPhi;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.EcoreHelper;
import java.util.List;
import org.eclipse.emf.ecore.EObject;

/**
 * Whether a value may be put in a variable's place ({@code CodeCleaner}) without being computed at another
 * width than the variable's.
 */
final class InlineWidth {

	private InlineWidth() {
	}

	/**
	 * Whether inlining {@code value} at every one of {@code uses} keeps the bits a `~` in it flips: true when
	 * it has none.
	 */
	static boolean keepsFlippedBits(Var target, Expression value, List<Use> uses) {
		return !flipsBits(value) || uses.stream().allMatch(use -> computedAtTargetWidth(target, value, use));
	}

	/**
	 * Whether the bits of {@code value} depend on the width it is computed at because of a `~`: one that no
	 * cast, comparison or boolean operator separates from the top.
	 */
	private static boolean flipsBits(Expression value) {
		if (value instanceof ExprUnary unary) {
			return unary.getOp() == OpUnary.BITNOT || unary.getOp() == OpUnary.MINUS && flipsBits(unary.getExpr());
		}
		if (value instanceof ExprBinary binary) {
			OpBinary op = binary.getOp();
			if (op.isComparison() || op == OpBinary.LOGIC_AND || op == OpBinary.LOGIC_OR) {
				return false;
			}
			return flipsBits(binary.getE1()) || !isShift(op) && flipsBits(binary.getE2());
		}
		return false;
	}

	/**
	 * Whether {@code value}, put at {@code use} in {@code target}'s place, is computed at the target's width:
	 * the widest of its own operands, of the operands it is combined with and of what receives the result,
	 * which is how the HDL sizes an expression. {@code ~crc >> 24} on a u32 is; a u8 {@code ~m} of a u16
	 * variable printed alone is not.
	 */
	private static boolean computedAtTargetWidth(Var target, Expression value, Use use) {
		Type type = target.getType();
		if (type == null || !type.isInt()) {
			return true;
		}

		int width = operandWidth(value);
		EObject node = use.eContainer();
		while (isOperand(node)) {
			if (node.eContainer() instanceof ExprBinary binary) {
				width = Math.max(width, widthAround(binary, node));
				if (endsTheSizing(binary, node)) {
					return width == TypeUtil.getSize(type);
				}
			}
			node = node.eContainer();
		}

		// an extension widens what is under it; a cast or a truncation sizes it on its own
		EObject parent = node.eContainer();
		int around = parent instanceof ExprResize resize ? resize.getTargetSize() : receiverWidth(node);
		return Math.max(width, around) == TypeUtil.getSize(type);
	}

	/** Whether {@code node} is an operand whose width the operator above it takes part in. */
	private static boolean isOperand(EObject node) {
		EObject parent = node.eContainer();
		return parent instanceof ExprBinary
				|| parent instanceof ExprUnary unary && unary.getOp() != OpUnary.LOGIC_NOT;
	}

	/** The width {@code binary} brings to its operand {@code node}: the other operand's and the result's. */
	private static int widthAround(ExprBinary binary, EObject node) {
		OpBinary op = binary.getOp();
		if (isShift(op)) {
			return binary.getE2() == node ? 0 : sizeOf(binary);
		}
		int other = operandWidth(binary.getE1() == node ? binary.getE2() : binary.getE1());
		// the type adapter widens the operands to the result: a u8 sum is computed on 9 bits
		return op.isComparison() ? other : Math.max(other, sizeOf(binary));
	}

	/** Whether nothing above {@code binary} sizes its operand {@code node}: a compare, or a shift amount. */
	private static boolean endsTheSizing(ExprBinary binary, EObject node) {
		return binary.getOp().isComparison() || isShift(binary.getOp()) && binary.getE2() == node;
	}

	private static boolean isShift(OpBinary op) {
		return op == OpBinary.SHIFT_LEFT || op == OpBinary.SHIFT_RIGHT;
	}

	/** The width of an expression's widest integer operand; a cast has its own width. */
	private static int operandWidth(Expression expr) {
		if (expr instanceof ExprUnary unary) {
			return operandWidth(unary.getExpr());
		}
		if (expr instanceof ExprBinary binary) {
			if (binary.getOp() == OpBinary.BITAND) {
				// typed as its narrower operand, and computed there when nothing wider surrounds it
				return sizeOf(binary);
			}
			return isShift(binary.getOp()) ? operandWidth(binary.getE1())
					: Math.max(operandWidth(binary.getE1()), operandWidth(binary.getE2()));
		}
		return sizeOf(expr);
	}

	private static int sizeOf(Expression expr) {
		Type type = TypeUtil.getType(expr);
		return type != null && type.isInt() ? TypeUtil.getSize(type) : 0;
	}

	/** The width of the variable, port or parameter that {@code value} is the whole value of, else 0. */
	private static int receiverWidth(EObject value) {
		Type type = receiverType(value);
		return type != null && type.isInt() ? TypeUtil.getSize(type) : 0;
	}

	private static Type receiverType(EObject value) {
		EObject user = value.eContainer();
		if (user instanceof InstAssign assign) {
			return assign.getTarget().getVariable().getType();
		}
		if (user instanceof InstPhi phi) {
			// becomes an assignment to the phi's target
			return phi.getTarget().getVariable().getType();
		}
		if (user instanceof InstStore store) {
			return store.getValue() == value ? elementType(store.getTarget().getVariable().getType()) : null;
		}
		if (user instanceof InstReturn) {
			return EcoreHelper.getContainerOfType(user, Procedure.class).getReturnType();
		}
		return user instanceof InstCall call ? parameterType(call, value) : null;
	}

	private static Type parameterType(InstCall call, EObject argument) {
		if (call.isPrint() || call.isAssert()) {
			return null;
		}
		return call.getProcedure().getParameters().get(call.getArguments().indexOf(argument)).getType();
	}

	private static Type elementType(Type type) {
		Type element = type;
		while (element instanceof TypeArray array) {
			element = array.getElementType();
		}
		return element;
	}

	/** Whether {@code use} is the whole value of an assignment or store of {@code target}'s width. */
	static boolean isSameWidthAssignment(Var target, Use use) {
		EObject user = use.eContainer().eContainer();
		boolean assigns = user instanceof InstAssign
				|| user instanceof InstStore store && store.getValue() == use.eContainer();
		return assigns && receiverWidth(use.eContainer()) == TypeUtil.getSize(target.getType());
	}
}
