/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import static com.neosyn.models.ir.util.TypeUtil.getLargest;
import static com.neosyn.models.ir.util.TypeUtil.getType;

import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.transform.AbstractExpressionTransformer;
import com.neosyn.models.ir.util.CompareType;
import com.neosyn.models.ir.util.TypeUtil;
import java.math.BigInteger;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * This class defines common functionality to adapt the IR bit-accurate type system to target
 * languages using resize and type conversions. This class must be extended to handle behavior that
 * is specific to the target language (C, VHDL, Verilog) with
 * {@link #getExpressionType(OpBinary, Type, Type, Type)} and
 * {@link #getOperandType(OpBinary, Type, Type, int)}.
 *
 * <p>Why? Because the type of an IR expression implicitly grows or shrinks as needed, which is not
 * true of most languages. This class (and subclasses) adds explicit resizes and type conversions.
 */
public abstract class TypeSystemAdapter extends AbstractExpressionTransformer {

	protected static final IrFactory ir = IrFactory.eINSTANCE;

	@Override
	public Expression caseExprBinary(ExprBinary expr) {
		OpBinary op = expr.getOp();
		Type t1 = getType(expr.getE1());
		Type t2 = getType(expr.getE2());

		// a comparison is done in a type that holds both numbers
		Type type = op.isComparison() ? CompareType.of(op, t1, expr.getE1(), t2, expr.getE2())
				: getExpressionType(op, getType(expr), t1, t2);
		Type t1Cast = getOperandType(op, type, t1, 1);
		Type t2Cast = getOperandType(op, type, t2, 2);

		expr.setE1(transform(t1Cast, expr.getE1()));
		expr.setE2(transform(t2Cast, expr.getE2()));

		// store type for later use
		if (op.isComparison()) {
			expr.setComputedType(ir.createTypeBool());
		} else {
			expr.setComputedType(type);
		}

		return expr;
	}

	@Override
	public Expression caseExprResize(ExprResize resize) {
		Expression expr = resize.getExpr();
		if (expr.isExprInt()) {
			// special case for integer expressions: the literal takes the context's type, so the
			// cast is applied to its VALUE here. Without it, `(u16) d` with
			// `u8 d = (u8) c` and `c` folded to 0x1F11 on a path printed 0x1F11 (Verilog AND VHDL),
			// where C⏚ and the simulator give 0x11.
			narrowLiteral((ExprInt) expr, resize.getTargetSize());
			return transform(getTarget(), expr);
		} else {
			Type type = getType(resize);
			Expression result = transform(type, expr);
			if (result.isExprResize()) {
				resize = (ExprResize) result;
			} else {
				resize.setExpr(result);
			}

			return resize;
		}
	}

	/**
	 * The literal's value cut to {@code size} bits, as a resize does: its low bits, read back as
	 * two's complement when the literal is negative or signed, so a later widening still extends
	 * the sign: `(i8) g` of an i16 holding 200 is -56. A value that fits is unchanged.
	 */
	private static void narrowLiteral(ExprInt literal, int size) {
		BigInteger value = literal.getValue();
		if (size <= 0 || value == null) {
			return;
		}
		BigInteger modulus = BigInteger.ONE.shiftLeft(size);
		BigInteger low = value.mod(modulus);
		Type type = literal.getComputedType();
		boolean signed = value.signum() < 0 || type instanceof TypeInt && ((TypeInt) type).isSigned();
		if (signed && low.testBit(size - 1)) {
			low = low.subtract(modulus);
		}
		if (!low.equals(value)) {
			literal.setValue(low);
		}
	}

	/** Returns {@code expr} converted from the {@code source} type to the {@code target} type. */
	protected Expression cast(Type target, Type source, Expression expr) {
		return ir.cast(target, source, expr, false);
	}

	/** Returns the type of the binary expression; subclasses override it for their language. */
	protected Type getExpressionType(OpBinary op, Type typeExpr, Type t1, Type t2) {
		if (op.isArithmetic() || op == OpBinary.SHIFT_LEFT) {
			return typeExpr;
		}
		return getLargest(t1, t2);
	}

	/**
	 * Returns the type to which the operand should be cast.
	 * 
	 * @param op
	 *            binary operator
	 * @param typeExpr
	 *            expression type
	 * @param typeOper
	 *            operand type
	 * @param n
	 *            1 for first operand, 2 for second operand
	 * @return a type
	 */
	protected abstract Type getOperandType(OpBinary op, Type typeExpr, Type typeOper, int n);

	@Override
	protected Expression transform(Type target, Expression expr) {
		Expression result = super.transform(target, expr);
		if (expr.isExprList()) {
			return result;
		}

		if (result.getComputedType() == null) {
			result.setComputedType(EcoreUtil.copy(TypeUtil.getType(result)));
		}

		return cast(target, getType(result), result);
	}

}
