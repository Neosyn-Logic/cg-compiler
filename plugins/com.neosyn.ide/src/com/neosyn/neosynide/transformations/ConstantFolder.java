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
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.util.IrSwitch;
import com.neosyn.models.ir.util.IrUtil;

/**
 * A deliberately minimal constant folder: it only simplifies boolean short-circuits
 * ({@code x && false} -> {@code false}, {@code true && x} -> {@code x}, {@code !true} ->
 * {@code false}, …) and recurses through resizes. It is applied by {@link CodeCleaner}
 * after an assignment is inlined, to collapse the guard expressions that inlining
 * produces; general arithmetic folding is intentionally left to the HDL/synthesis backend.
 */
public class ConstantFolder extends IrSwitch<Expression> {

	/** Whether the expression is the boolean literal {@code false}. */
	public static boolean isFalse(Expression expr) {
		return expr.isExprBool() && !((ExprBool) expr).isValue();
	}

	/** Whether the expression is the boolean literal {@code true}. */
	public static boolean isTrue(Expression expr) {
		return expr.isExprBool() && ((ExprBool) expr).isValue();
	}

	@Override
	public Expression caseExprBinary(ExprBinary expr) {
		Expression old1 = expr.getE1();
		Expression old2 = expr.getE2();
		Expression e1 = doSwitch(old1);
		Expression e2 = doSwitch(old2);

		OpBinary op = expr.getOp();
		if (op == OpBinary.LOGIC_AND) {
			if (isFalse(e1) || isFalse(e2)) {
				return IrFactory.eINSTANCE.createExprBool(false);
			} else if (isTrue(e1)) {
				return e2;
			} else if (isTrue(e2)) {
				return e1;
			}
		}

		expr.setE1(e1);
		dropReplaced(old1, e1);
		expr.setE2(e2);
		dropReplaced(old2, e2);

		return expr;
	}

	@Override
	public Expression caseExpression(Expression expr) {
		return expr;
	}

	@Override
	public Expression caseExprResize(ExprResize expr) {
		Expression old = expr.getExpr();
		Expression subExpr = doSwitch(old);
		expr.setExpr(subExpr);
		dropReplaced(old, subExpr);

		return expr;
	}

	@Override
	public Expression caseExprUnary(ExprUnary expr) {
		Expression old = expr.getExpr();
		Expression subExpr = doSwitch(old);

		OpUnary op = expr.getOp();
		if (op == OpUnary.LOGIC_NOT) {
			if (isTrue(subExpr)) {
				return IrFactory.eINSTANCE.createExprBool(false);
			} else if (isFalse(subExpr)) {
				return IrFactory.eINSTANCE.createExprBool(true);
			}
		}

		expr.setExpr(subExpr);
		dropReplaced(old, subExpr);

		return expr;
	}

	/**
	 * Deletes an operand that folding replaced, with the variable uses it still holds. Setting
	 * the folded operand in its place only DETACHES the old one: `!(!we && false) && !we`
	 * nested under an `&&` folds to `!we`, and the dropped `!(!we && false)` kept its use of
	 * `we` registered on the variable. CodeCleaner then inlined `we` into that detached tree
	 * and folded it, and its other operand had already moved out: NullPointerException in
	 * simulate and generate. The top level was always fine, because
	 * CodeCleaner.tryFoldExpression deletes what it replaces; this does the same one level down.
	 */
	private static void dropReplaced(Expression old, Expression folded) {
		if (old != null && old != folded) {
			IrUtil.delete(old);
		}
	}

}
