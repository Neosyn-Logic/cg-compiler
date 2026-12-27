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
import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import java.math.BigInteger;

/**
 * Tells whether an array index is fixed at elaboration, and what its value is. {@link ArrayWritePort}
 * uses it to leave alone, in VHDL, an array read at a constant address, and the VHDL printer reads
 * the value to address a ported array through a constant-initialised signal.
 */
final class ArrayIndexConstants {

	/** How deep a chain of locals and operators is followed before giving up. */
	private static final int MAX_DEPTH = 16;

	/** Shift counts at or above this many bits are not folded. */
	private static final int MAX_SHIFT_BITS = 8;

	private ArrayIndexConstants() {
	}

	/** True if a read of the array (direct, or through a scheduler's copy) has a constant index. */
	static boolean readsConstantIndex(InstLoad load) {
		if (!load.getIndexes().isEmpty()) {
			return isConstant(load.getIndexes().get(0), 0);
		}
		for (Use use : load.getTarget().getVariable().getUses()) {
			if (isConstant(((InstLoad) use.eContainer()).getIndexes().get(0), 0)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Fixed at elaboration: literals, constants and generics (not assignable AND carrying a value --
	 * an input port is not assignable either, but has none), and operators over them. A local
	 * assigned exactly once from such an expression, or loaded once from such a scalar (the way a
	 * scheduler reads `Nk` into `Nk_0`), counts too.
	 */
	private static boolean isConstant(Expression expr, int depth) {
		if (depth > MAX_DEPTH) {
			return false;
		}
		if (expr instanceof ExprInt || expr instanceof ExprBool) {
			return true;
		}
		if (expr instanceof ExprVar exprVar) {
			return isConstantVar(exprVar.getUse().getVariable(), depth);
		}
		if (expr instanceof ExprBinary binary) {
			return isConstant(binary.getE1(), depth + 1) && isConstant(binary.getE2(), depth + 1);
		}
		if (expr instanceof ExprUnary unary) {
			return isConstant(unary.getExpr(), depth + 1);
		}
		if (expr instanceof ExprResize resize) {
			return isConstant(resize.getExpr(), depth + 1);
		}
		return expr instanceof ExprTypeConv conv && isConstant(conv.getExpr(), depth + 1);
	}

	private static boolean isConstantVar(Var v, int depth) {
		if (!v.isAssignable()) {
			return v.getInitialValue() != null && !v.getType().isArray();
		}
		if (!v.isLocal() || v.getDefs().size() != 1) {
			return false;
		}
		Object def = v.getDefs().get(0).eContainer();
		if (def instanceof InstAssign assign) {
			return isConstant(assign.getValue(), depth + 1);
		}
		return def instanceof InstLoad load && load.getIndexes().isEmpty()
				&& isConstantVar(load.getSource().getVariable(), depth + 1);
	}

	/**
	 * The value of an array index fixed at elaboration (the shapes {@link #isConstant} accepts), or
	 * null when it is not one or uses an operator this does not fold.
	 */
	static BigInteger evaluate(Expression expr) {
		return evaluate(expr, 0);
	}

	private static BigInteger evaluate(Expression expr, int depth) {
		if (depth > MAX_DEPTH || expr == null) {
			return null;
		}
		if (expr instanceof ExprInt exprInt) {
			return exprInt.getValue();
		}
		if (expr instanceof ExprVar exprVar) {
			return evaluateVar(exprVar.getUse().getVariable(), depth + 1);
		}
		if (expr instanceof ExprResize resize) {
			return evaluate(resize.getExpr(), depth + 1);
		}
		if (expr instanceof ExprTypeConv conv) {
			return evaluate(conv.getExpr(), depth + 1);
		}
		if (expr instanceof ExprUnary unary) {
			BigInteger operand = evaluate(unary.getExpr(), depth + 1);
			return operand != null && unary.getOp() == OpUnary.MINUS ? operand.negate() : null;
		}
		if (expr instanceof ExprBinary binary) {
			return evaluateBinary(binary, depth);
		}
		return null;
	}

	private static BigInteger evaluateVar(Var v, int depth) {
		if (!v.isAssignable()) {
			return v.getType().isArray() ? null : evaluate(v.getInitialValue(), depth + 1);
		}
		if (!v.isLocal() || v.getDefs().size() != 1) {
			return null;
		}
		Object def = v.getDefs().get(0).eContainer();
		if (def instanceof InstAssign assign) {
			return evaluate(assign.getValue(), depth + 1);
		}
		if (def instanceof InstLoad load && load.getIndexes().isEmpty()) {
			return evaluateVar(load.getSource().getVariable(), depth + 1);
		}
		return null;
	}

	private static BigInteger evaluateBinary(ExprBinary binary, int depth) {
		BigInteger left = evaluate(binary.getE1(), depth + 1);
		BigInteger right = evaluate(binary.getE2(), depth + 1);
		if (left == null || right == null) {
			return null;
		}

		boolean smallShift = right.signum() >= 0 && right.bitLength() < MAX_SHIFT_BITS;
		return switch (binary.getOp()) {
			case PLUS -> left.add(right);
			case MINUS -> left.subtract(right);
			case TIMES -> left.multiply(right);
			case BITAND -> left.and(right);
			case BITOR -> left.or(right);
			case BITXOR -> left.xor(right);
			case SHIFT_LEFT -> smallShift ? left.shiftLeft(right.intValue()) : null;
			case SHIFT_RIGHT -> smallShift ? left.shiftRight(right.intValue()) : null;
			default -> null;
		};
	}
}
