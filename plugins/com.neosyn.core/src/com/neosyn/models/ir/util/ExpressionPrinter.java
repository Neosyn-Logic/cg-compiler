/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.util;

import static com.neosyn.models.util.SwitchUtil.DONE;

import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprFloat;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprList;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprString;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.util.Void;
import java.util.Iterator;

/**
 * This class defines the default expression printer.
 * 
 */
public class ExpressionPrinter extends IrSwitch<Void> {

	protected int branch;

	private StringBuilder builder;

	protected int precedence;

	private int radix;

	/**
	 * Creates a new expression printer.
	 */
	public ExpressionPrinter() {
		this(new StringBuilder());
	}

	/**
	 * Creates a new expression printer.
	 */
	public ExpressionPrinter(StringBuilder builder) {
		branch = 0; // left
		precedence = Integer.MAX_VALUE;
		radix = 10;
		this.builder = builder;
	}

	@Override
	public Void caseExprBinary(ExprBinary expr) {
		OpBinary op = expr.getOp();
		boolean needsParen = op.needsParentheses(precedence, branch);
		if (needsParen) {
			builder.append('(');
		}

		doSwitch(expr.getE1(), op.getPrecedence(), 0);
		builder.append(' ');
		builder.append(op.getText());
		builder.append(' ');
		doSwitch(expr.getE2(), op.getPrecedence(), 1);

		if (needsParen) {
			builder.append(')');
		}

		return DONE;
	}

	@Override
	public Void caseExprBool(ExprBool expr) {
		builder.append(expr.isValue());
		return DONE;
	}

	@Override
	public Void caseExprFloat(ExprFloat expr) {
		builder.append(expr.getValue());
		return DONE;
	}

	@Override
	public Void caseExprInt(ExprInt expr) {
		// A WIDE literal is rendered in hex even in the default decimal mode. A 256-bit
		// constant printed as 78 decimal digits is not readable, and — the practical
		// problem — it cannot be grepped against a specification, which writes hashes and
		// keys in hex. That is how a failing SHA assert read:
		//
		//   AssertionError: h1 == resize(1653312220747706934166809975212563752504327437…, 256)
		//
		// The threshold is deliberately high enough that ordinary widths (counters, opcodes,
		// vector indices) keep reading in decimal, where decimal is the clearer form.
		java.math.BigInteger value = expr.getValue();
		if (radix == 16 || value.bitLength() > 32) {
			builder.append(value.signum() < 0 ? "-0x" : "0x");
			builder.append(value.abs().toString(16));
			return DONE;
		}
		builder.append(value.toString(radix));
		return DONE;
	}

	@Override
	public Void caseExprList(ExprList expr) {
		builder.append('{');

		Iterator<Expression> it = expr.getValue().iterator();
		if (it.hasNext()) {
			builder.append(doSwitch(it.next()));
			while (it.hasNext()) {
				builder.append(", ");
				doSwitch(it.next(), Integer.MAX_VALUE, 0);
			}
		}

		builder.append('}');
		return DONE;
	}

	@Override
	public Void caseExprResize(ExprResize expr) {
		builder.append("resize(");
		doSwitch(expr.getExpr());
		builder.append(", ");
		builder.append(expr.getTargetSize());
		builder.append(')');
		return DONE;
	}

	@Override
	public Void caseExprString(ExprString expr) {
		// note the difference with the caseExprString method from the
		// expression evaluator: quotes around the string
		builder.append('"');
		builder.append(expr.getValue());
		builder.append('"');
		return DONE;
	}

	@Override
	public Void caseExprTypeConv(ExprTypeConv expr) {
		builder.append(expr.getTypeName());
		builder.append('(');
		doSwitch(expr.getExpr());
		builder.append(')');
		return DONE;
	}

	@Override
	public Void caseExprUnary(ExprUnary expr) {
		builder.append(expr.getOp().getText());
		doSwitch(expr.getExpr(), Integer.MIN_VALUE, branch);
		return DONE;
	}

	@Override
	public Void caseExprVar(ExprVar expr) {
		builder.append(expr.getUse().getVariable().getName());
		return DONE;
	}

	/**
	 * Prints an expression with the given operator precedence and branch, restoring them afterwards.
	 *
	 * @param expression the expression to print
	 * @param newPrecedence the precedence of the enclosing operator
	 * @param newBranch the branch of the enclosing operator
	 */
	public void doSwitch(Expression expression, int newPrecedence, int newBranch) {
		int oldBranch = branch;
		int oldPrecedence = precedence;

		branch = newBranch;
		precedence = newPrecedence;
		doSwitch(expression);
		precedence = oldPrecedence;
		branch = oldBranch;
	}

	/**
	 * Returns the textual form of an expression.
	 *
	 * @param expr the expression to print
	 * @return the text
	 */
	public String toString(Expression expr) {
		doSwitch(expr);
		return builder.toString();
	}

}
