/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.util;

import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprFloat;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprList;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprString;
import com.neosyn.models.ir.ExprTernary;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import java.math.BigInteger;

/**
 * Computes the type of an IR expression from the types of its operands.
 */
final class ExpressionTyper extends IrSwitch<Type> {

	private final IrFactory ir = IrFactory.eINSTANCE;

	@Override
	public Type caseExprBinary(ExprBinary expr) {
		Type t1 = computeType(expr.getE1());
		Type t2 = computeType(expr.getE2());
		Object amount = ValueUtil.getValue(expr.getE2());
		return TypeUtil.getTypeBinary(expr.getOp(), t1, t2, amount);
	}

	@Override
	public Type caseExprBool(ExprBool expr) {
		return ir.createTypeBool();
	}

	@Override
	public Type caseExprFloat(ExprFloat expr) {
		int precision = expr.getValue().precision();
		if (precision <= 11) {
			return ir.createTypeFloat(16);
		} else if (precision <= 24) {
			return ir.createTypeFloat(32);
		} else {
			return ir.createTypeFloat(64);
		}
	}

	@Override
	public Type caseExprInt(ExprInt expr) {
		return ir.createTypeIntOrUint(expr.getValue());
	}

	@Override
	public Type caseExprList(ExprList expr) {
		throw new UnsupportedOperationException();
	}

	@Override
	public Type caseExprResize(ExprResize cast) {
		Type type = computeType(cast.getExpr());
		boolean signed = false;
		if (type != null && type.isInt()) {
			signed = ((TypeInt) type).isSigned();
			return ir.createTypeInt(cast.getTargetSize(), signed);
		}
		return type;
	}

	@Override
	public Type caseExprString(ExprString expr) {
		return ir.createTypeString();
	}

	@Override
	public Type caseExprTernary(ExprTernary ternary) {
		Type t1 = computeType(ternary.getE1());
		Type t2 = computeType(ternary.getE2());
		return TypeUtil.getLargest(t1, t2);
	}

	@Override
	public Type caseExprTypeConv(ExprTypeConv cast) {
		Type typeExpr = computeType(cast.getExpr());
		boolean signed = false;
		if (typeExpr != null && typeExpr.isInt()) {
			signed = ((TypeInt) typeExpr).isSigned();
		}

		TypeInt type = ir.createTypeInt();
		if (ExprTypeConv.SIGNED.equals(cast.getTypeName())) {
			signed = true;
		} else if (ExprTypeConv.UNSIGNED.equals(cast.getTypeName())) {
			signed = false;
		}
		type.setSigned(signed);
		type.setSize(TypeUtil.getSize(typeExpr));
		return type;
	}

	@Override
	public Type caseExprUnary(ExprUnary expr) {
		Type type = computeType(expr.getExpr());
		Object amount = ValueUtil.getValue(expr.getExpr());
		if (negatesSignedToPositive(expr.getOp(), type, amount)) {
			// a signed operand that happens to be constant here (a variable's value put in its
			// place): -(-128) is the signed 128 of `-x`, not an unsigned literal
			amount = null;
		}
		return TypeUtil.getTypeUnary(expr.getOp(), type, amount);
	}

	private static boolean negatesSignedToPositive(OpUnary op, Type type, Object amount) {
		return op == OpUnary.MINUS && type != null && type.isInt() && ((TypeInt) type).isSigned()
				&& amount instanceof BigInteger && ((BigInteger) amount).signum() < 0;
	}

	@Override
	public Type caseExprVar(ExprVar expr) {
		return expr.getUse().getVariable().getType();
	}

	Type computeType(Expression expr) {
		if (expr.getComputedType() != null) {
			return expr.getComputedType();
		}

		return doSwitch(expr);
	}

}
