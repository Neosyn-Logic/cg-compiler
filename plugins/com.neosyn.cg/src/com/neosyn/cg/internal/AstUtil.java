/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal;

import static com.neosyn.cg.cg.CgFactory.eINSTANCE;
import static org.eclipse.emf.ecore.util.EcoreUtil.resolveAll;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgType;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionBoolean;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementGoto;
import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.dpn.State;
import java.math.BigInteger;
import java.util.List;
import java.util.Map.Entry;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil.Copier;

/**
 * This class defines methods to manipulate the AST.
 */
public class AstUtil {

	private static void addAdapters(Copier copier) {
		for (Entry<EObject, EObject> entry : copier.entrySet()) {
			if (entry.getKey() instanceof VarRef) {
				final EObject original = entry.getKey();
				final EObject copy = entry.getValue();
				copy.eAdapters().add(new CopyOf(original));
			}
		}
	}

	/**
	 * Creates the AST of <code>expr1 && expr2</code>. Expressions are copied. If
	 * <code>expr1 == true</code>, returns a copy of <code>expr2</code>, and vice-versa.
	 * 
	 * @param expr1
	 *            first operand
	 * @param expr2
	 *            second operand
	 * @return a binary expression
	 */
	public static CgExpression and(CgExpression expr1, CgExpression expr2) {
		if (isTrue(expr1)) {
			return copyIfNeeded(expr2);
		} else if (isTrue(expr2)) {
			return copyIfNeeded(expr1);
		} else {
			ExpressionBinary exprBin = eINSTANCE.createExpressionBinary();
			exprBin.setLeft(copyIfNeeded(expr1));
			exprBin.setOperator("&&");
			exprBin.setRight(copyIfNeeded(expr2));
			return exprBin;
		}
	}

	/**
	 * Creates an assign statement.
	 */
	public static StatementAssign assign(Variable variable, CgExpression value) {
		StatementAssign assign = eINSTANCE.createStatementAssign();
		assign.setTarget(expr(variable));
		assign.setOp("=");
		assign.setValue(copyIfNeeded(value));
		return assign;
	}

	/**
	 * Returns a deep copy of {@code object}, with its references and adapters copied too.
	 *
	 * @param <T> the type of the object
	 * @param object the element to copy
	 * @return the copy
	 */
	public static <T extends EObject> T copy(T object) {
		Copier copier = new Copier();
		EObject result = copier.copy(object);
		copier.copyReferences();

		addAdapters(copier);

		@SuppressWarnings("unchecked")
		T t = (T) result;
		return t;
	}

	/**
	 * If expression is already contained in an expression, returns a copy of it.
	 * 
	 * @param expression
	 *            a Cx expression
	 * @return <code>expression</code> itself, or a copy of it
	 */
	private static CgExpression copyIfNeeded(CgExpression expression) {
		if (expression.eContainer() == null) {
			return expression;
		}
		return copy(expression);
	}

	/** {@code (T) (target op value)}: the value `target op= value` assigns, T being the target's declared type. */
	private static CgExpression createArithmetic(ExpressionVariable target, String op, CgExpression value) {
		ExpressionBinary exprBin = eINSTANCE.createExpressionBinary();

		// The left side reads exactly what is written: the whole path, `ps[i].x` as much as `x`. A copy has
		// no node model to resolve its references from, so they are resolved first.
		resolveAll(target);
		ExpressionVariable left = copy(target);

		exprBin.setLeft(left);
		exprBin.setOperator(op);
		exprBin.setRight(copyIfNeeded(value));

		// add cast
		ExpressionCast cast = eINSTANCE.createExpressionCast();
		CgType type = copy(CgUtil.getType(writtenVariable(target)));
		cast.setType(type);
		cast.setExpression(exprBin);
		return cast;
	}

	/** The variable or struct field an assignment target writes: the last member, else the referenced one. */
	private static Variable writtenVariable(ExpressionVariable target) {
		List<Named> members = target.getMembers();
		if (members.isEmpty()) {
			return target.getSource().getVariable();
		}
		return (Variable) members.get(members.size() - 1);
	}

	/**
	 * Decrements the given variable.
	 * 
	 * @param variable
	 *            a variable
	 * @return an assign statement
	 */
	public static StatementAssign decrement(Variable variable) {
		StatementAssign assign = eINSTANCE.createStatementAssign();
		assign.setTarget(expr(variable));
		assign.setOp("--");
		return assign;
	}

	/**
	 * Returns a new Cx boolean expression.
	 * 
	 * @param value
	 *            a boolean value
	 * @return a boolean expression
	 */
	public static ExpressionBoolean expr(boolean value) {
		ExpressionBoolean exprBool = eINSTANCE.createExpressionBoolean();
		exprBool.setValue(value);
		return exprBool;
	}

	/**
	 * Creates a new integer expression with the given value.
	 * 
	 * @param value
	 *            an integer value
	 * @return an integer expression
	 */
	public static ExpressionInteger expr(int value) {
		ExpressionInteger expr = eINSTANCE.createExpressionInteger();
		expr.setValue(BigInteger.valueOf(value));
		return expr;
	}

	/**
	 * Creates a new expression variable that references the given variable.
	 * 
	 * @param variable
	 *            a variable
	 * @return an expression variable
	 */
	public static ExpressionVariable expr(Variable variable) {
		ExpressionVariable expr = eINSTANCE.createExpressionVariable();
		VarRef ref = eINSTANCE.createVarRef();
		ref.getObjects().add(variable);
		expr.setSource(ref);
		return expr;
	}

	/**
	 * Returns the expression resulting from an assign created from the assignment operator
	 * (post-increment/decrement or compound operator).
	 * 
	 * @param assign
	 *            an assign statement
	 * @return an expression
	 */
	public static CgExpression getAssignValue(StatementAssign assign) {
		String op = assign.getOp();
		CgExpression value = assign.getValue();
		if (value == null) {
			// handle post-decrement/increment
			if ("++".equals(op)) {
				return createArithmetic(assign.getTarget(), "+", expr(1));
			}
			return "--".equals(op) ? createArithmetic(assign.getTarget(), "-", expr(1)) : null;
		}

		// compound op
		if (op.length() > 1) {
			// resolve value now, because proxies in "value" can't be
			// resolved by Xtext since no node model is attached to the AST
			// nodes created
			resolveAll(value);

			String binOp = op.substring(0, op.length() - 1);
			return createArithmetic(assign.getTarget(), binOp, value);
		}

		return value;
	}

	/**
	 * Creates a goto statement.
	 *
	 * @param target the state to go to
	 * @return the new statement
	 */
	public static StatementGoto gotoState(State target) {
		StatementGoto stmtGoto = eINSTANCE.createStatementGoto();
		stmtGoto.setTarget(target);
		return stmtGoto;
	}

	private static boolean isTrue(CgExpression expression) {
		if (expression instanceof ExpressionBoolean) {
			return ((ExpressionBoolean) expression).isValue();
		}
		return false;
	}

	/**
	 * Returns <code>!expression</code>.
	 */
	public static CgExpression not(CgExpression expression) {
		if (expression instanceof ExpressionUnary) {
			ExpressionUnary unary = (ExpressionUnary) expression;
			if ("!".equals(unary.getOperator())) {
				return copy(unary.getExpression());
			}
		}

		ExpressionUnary not = eINSTANCE.createExpressionUnary();
		not.setExpression(copyIfNeeded(expression));
		not.setOperator("!");
		return not;
	}

	/**
	 * Returns <code>expression != 0</code>.
	 */
	public static ExpressionBinary notZero(CgExpression expr) {
		ExpressionBinary cmp = eINSTANCE.createExpressionBinary();
		cmp.setLeft(copyIfNeeded(expr));
		cmp.setOperator("!=");
		cmp.setRight(expr(0));
		return cmp;
	}

	/**
	 * Returns a Cx type int&lt;size&gt; or uint&lt;size&gt; depending on the <code>signed</code>
	 * flag.
	 * 
	 * @param size
	 *            size of the type
	 * @param signed
	 *            signed or not
	 * @return a Cx type
	 */
	public static CgType type(int size, boolean signed) {
		TypeDecl type = eINSTANCE.createTypeDecl();
		type.setSpec((signed ? "i" : "u") + size);
		return type;
	}

}
