/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.transform;

import com.google.common.base.Function;
import com.google.common.base.Functions;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprList;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprTernary;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.util.IrSwitch;
import com.neosyn.models.ir.util.TypeUtil;
import java.util.Iterator;
import org.eclipse.emf.common.util.EList;

/**
 * This interface defines an abstract expression transformer.
 * 
 */
public abstract class AbstractExpressionTransformer extends IrSwitch<Expression> {

	private Procedure procedure;

	private Type target;

	@Override
	public Expression caseExprBinary(ExprBinary expr) {
		Type parent = TypeUtil.getType(expr);
		expr.setE1(transform(parent, expr.getE1()));
		expr.setE2(transform(parent, expr.getE2()));
		return expr;
	}

	@Override
	public Expression caseExpression(Expression expr) {
		return expr;
	}

	@Override
	public Expression caseExprList(ExprList expr) {
		visitExprList(Functions.constant(target), expr.getValue());
		return expr;
	}

	@Override
	public Expression caseExprResize(ExprResize resize) {
		Type type = TypeUtil.getType(resize);
		resize.setExpr(transform(type, resize.getExpr()));
		return resize;
	}

	/**
	 * Types the operands of a ternary: without this case no expression pass looks inside one, the type
	 * adapters leave its literals untyped and the HDL printers fail on them. Source ternaries are lowered to
	 * an if before the HDL passes; the ternaries here are the ones passes build:
	 * GuardedStreamReady's {@code ready = armCond ? 1 : !valid} (BEFORE the type adapter, its armCond a copy of
	 * the user's guard, e.g. {@code cnt != 0 && din_valid}) and AddBufferedInputs' buffered-value select.
	 * The condition is a bool, the arms take the target.
	 */
	@Override
	public Expression caseExprTernary(ExprTernary expr) {
		expr.setCond(transform(IrFactory.eINSTANCE.createTypeBool(), expr.getCond()));
		expr.setE1(transform(getTarget(), expr.getE1()));
		expr.setE2(transform(getTarget(), expr.getE2()));
		return expr;
	}

	@Override
	public Expression caseExprTypeConv(ExprTypeConv typeConv) {
		Type type = TypeUtil.getType(typeConv);
		typeConv.setExpr(transform(type, typeConv.getExpr()));
		return typeConv;
	}

	@Override
	public Expression caseExprUnary(ExprUnary expr) {
		expr.setExpr(transform(getTarget(), expr.getExpr()));
		return expr;
	}

	protected Procedure getProcedure() {
		return procedure;
	}

	protected Type getTarget() {
		return target;
	}

	public void setProcedure(Procedure procedure) {
		this.procedure = procedure;
	}

	/**
	 * For internal use. Sets the current target to the given type, calls
	 * {@link #doSwitch(org.eclipse.emf.ecore.EObject)} on the given expression, restores the
	 * previous target, and returns the result of the call.
	 * 
	 * @param target
	 *            a target type
	 * @param expression
	 *            an expression
	 * @return an expression (may or may not be the same as <code>expression</code>)
	 */
	protected Expression transform(Type target, Expression expression) {
		Type oldTarget = this.target;
		this.target = target;
		Expression result = doSwitch(expression);
		this.target = oldTarget;
		return result;
	}

	/**
	 * Visits the given expression with the given type target.
	 * 
	 * @param target
	 *            type of the target to which the expression is assigned
	 * @param expression
	 *            an expression
	 * @return an expression (may or may not be the same as <code>expression</code>)
	 */
	public Expression visitExpr(Type target, Expression expression) {
		return transform(target, expression);
	}

	private void visitExprList(Function<Object, Type> fun, EList<Expression> expressions) {
		int i = 0;
		while (i < expressions.size()) {
			final Expression expr = expressions.get(i);
			final Expression res = visitExpr(fun.apply(null), expr);
			if (res != expr) {
				if (i < expressions.size() && expressions.get(i) == expr) {
					// Still in place: replace it by index, because remove(expr) searches the whole list for
					// each element, which is quadratic on an array of hundreds of thousands of constants.
					expressions.set(i, res);
				} else {
					// expr was removed from the list because res contains it: add res where it was
					expressions.add(i, res);
				}
			}
			i++;
		}
	}

	/**
	 * Visits the given expressions with the given type targets. Updates the expressions in place.
	 * 
	 * @param types
	 *            types of the targets to which the expressions are assigned
	 * @param expressions
	 *            a list of expressions
	 */
	public void visitExprList(Iterable<? extends Type> types, EList<Expression> expressions) {
		final Iterator<? extends Type> it = types.iterator();
		visitExprList(new Function<Object, Type>() {
			@Override
			public Type apply(Object arg0) {
				return it.next();
			}
		}, expressions);
	}

}
