/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.services;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.ExpressionList;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementReturn;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.util.TypeUtil;
import java.util.function.Function;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;

/**
 * The width at which a {@code ?:} with a {@code ~} in an arm is computed. A plain {@code ~m} flips the bits of
 * the width it goes into ({@code u16 q = ~m;} is 65280 for a u8 m of 255); its arm of a {@code ?:} was stored
 * in a temporary of the arms' own width first, so {@code c ? ~m : 1} gave 0. The {@code ?:} is instead as
 * wide as whatever receives it, as if the arm were written there.
 */
final class ConditionalNot {

	/** What an arm flips: nothing, only literals, or a variable or named constant. */
	private enum Flips {
		NOTHING, LITERALS, VARIABLE
	}

	private final Function<EObject, Type> typer;

	/** Set while a {@code ?:} is being typed: its arms and what surrounds it. */
	private boolean typing;

	ConditionalNot(Function<EObject, Type> typer) {
		this.typer = typer;
	}

	/** The type of the {@code ?:}: that of its widest arm, or wider where an arm holds a {@code ~}. */
	Type type(ExpressionIf conditional) {
		if (typing) {
			return widestArm(conditional);
		}

		// The arms are typed as written, a nested `?:` at its own width: the outer one and the inner one then
		// look for the same receiver. And sizing what surrounds them may type another `?:`, which must not ask
		// for this one in turn.
		typing = true;
		try {
			return widened(conditional, widestArm(conditional));
		} finally {
			typing = false;
		}
	}

	private Type widestArm(ExpressionIf conditional) {
		return TypeUtil.getLargest(typer.apply(conditional.getThen()), typer.apply(conditional.getElse()));
	}

	private Type widened(ExpressionIf conditional, Type arms) {
		Flips flips = flips(conditional);
		if (flips == Flips.NOTHING || !(arms instanceof TypeInt integer)) {
			return arms;
		}

		int width = around(conditional, flips, integer.getSize());
		return width <= integer.getSize() ? arms : IrFactory.eINSTANCE.createTypeInt(width, integer.isSigned());
	}

	private static Flips flips(CgExpression e) {
		if (e instanceof ExpressionUnary unary) {
			return flipsUnder(unary);
		}
		if (e instanceof ExpressionIf conditional) {
			return most(flips(conditional.getThen()), flips(conditional.getElse()));
		}
		return e instanceof ExpressionBinary binary ? flipsIn(binary) : Flips.NOTHING;
	}

	private static Flips flipsUnder(ExpressionUnary unary) {
		OpUnary op = OpUnary.getOperator(unary.getOperator());
		if (op == OpUnary.BITNOT) {
			return Typer.isLiteralOnly(unary.getExpression()) ? Flips.LITERALS : Flips.VARIABLE;
		}
		return op == OpUnary.MINUS ? flips(unary.getExpression()) : Flips.NOTHING;
	}

	private static Flips flipsIn(ExpressionBinary binary) {
		OpBinary op = OpBinary.getOperator(binary.getOperator());
		if (isShift(op)) {
			return flips(binary.getLeft());
		}
		return isBoolean(op) ? Flips.NOTHING : most(flips(binary.getLeft()), flips(binary.getRight()));
	}

	private static boolean isBoolean(OpBinary op) {
		return op.isComparison() || op == OpBinary.LOGIC_AND || op == OpBinary.LOGIC_OR;
	}

	private static Flips most(Flips a, Flips b) {
		return a.compareTo(b) > 0 ? a : b;
	}

	/** The width of what receives {@code e}, or 0 when the expression is computed at its own width. */
	private int around(EObject e, Flips flips, int width) {
		EObject parent = e.eContainer();
		if (parent instanceof ExpressionIf) {
			return e.eContainingFeature() == Literals.EXPRESSION_IF__CONDITION ? 0 : around(parent, flips, width);
		}
		if (parent instanceof ExpressionBinary binary) {
			return besides(binary, (CgExpression) e, flips, width);
		}
		if (parent instanceof ExpressionUnary) {
			return around(parent, flips, width);
		}
		if (parent instanceof ExpressionCast cast) {
			return sizeOf(cast.getType());
		}
		return received(e, parent, flips, width);
	}

	/**
	 * The width {@code binary} brings to its operand. A shift keeps the operand's own width, and so does a
	 * compare of a variable; a `~` of literals takes the type of a wider operand.
	 */
	private int besides(ExpressionBinary binary, CgExpression operand, Flips flips, int width) {
		OpBinary op = OpBinary.getOperator(binary.getOperator());
		if (isShift(op) || isBoolean(op) && !op.isComparison()) {
			return 0;
		}

		int other = sizeOf(operand == binary.getLeft() ? binary.getRight() : binary.getLeft());
		if (flips == Flips.LITERALS && other > width) {
			return other;
		}
		if (op.isComparison()) {
			return 0;
		}
		return Math.max(other, around(binary, flips, width));
	}

	/** The width of the variable, port, parameter or result that {@code e} is the value of. */
	private int received(EObject e, EObject parent, Flips flips, int width) {
		if (parent instanceof ExpressionList) {
			return around(parent, flips, width);
		}
		return sizeOf(receiver(e, parent));
	}

	private static EObject receiver(EObject e, EObject parent) {
		if (parent instanceof Variable) {
			return parent;
		}
		if (parent instanceof StatementAssign assign) {
			return assign.getTarget();
		}
		if (parent instanceof StatementWrite write) {
			return write.getPort();
		}
		if (parent instanceof StatementReturn) {
			return EcoreUtil2.getContainerOfType(parent, Variable.class);
		}
		boolean argument = e.eContainingFeature() == Literals.EXPRESSION_VARIABLE__PARAMETERS;
		return argument && parent instanceof ExpressionVariable call ? parameter(call, e) : null;
	}

	private static Variable parameter(ExpressionVariable call, EObject argument) {
		int index = call.getParameters().indexOf(argument);
		Variable function = call.getSource().getVariable();
		return index < function.getParameters().size() ? function.getParameters().get(index) : null;
	}

	/** The integer width of an expression or declaration, of its elements for an array; 0 if it has none. */
	private int sizeOf(EObject object) {
		Type type = object == null ? null : typer.apply(object);
		while (type instanceof TypeArray array) {
			type = array.getElementType();
		}
		return type instanceof TypeInt integer ? integer.getSize() : 0;
	}

	private static boolean isShift(OpBinary op) {
		return op == OpBinary.SHIFT_LEFT || op == OpBinary.SHIFT_RIGHT;
	}

}
