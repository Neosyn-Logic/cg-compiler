/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * The whole-array rule of {@link CgValidator}: there is no array copy or compare. An array, or an array of
 * struct, is read and written one element at a time; constant initialisers of tables are not affected.
 */
final class ArrayUseChecks {

	private static final String COPY = "A whole array cannot be copied or assigned: do it element by element "
			+ "in a loop (`for (u8 i = 0; i < N; i++) { b[i] = a[i]; }`).";

	private static final String COMPARE = "Whole arrays cannot be compared: compare them element by element "
			+ "in a loop (`same = same && a[i] == b[i];`).";

	private final CheckReporter reporter;

	ArrayUseChecks(CheckReporter reporter) {
		this.reporter = reporter;
	}

	/** Refuses any assignment to a whole array: {@code b = a;}, {@code b = 0;}, {@code b++;}. */
	void checkAssign(StatementAssign assign) {
		boolean writes = assign.getOp() != null;
		if (writes && isWholeArray(assign.getTarget())) {
			report(COPY, assign, Literals.STATEMENT_ASSIGN__TARGET);
		}
	}

	/** Refuses a local declared from a whole array: {@code u8 b[4] = a;}, {@code P p = ps;}. */
	void checkLocalInitializer(Variable variable) {
		boolean local = variable.eContainer() instanceof StatementVariable;
		if (!local || !(variable.getValue() instanceof ExpressionVariable value) || !isWholeArray(value)) {
			return;
		}

		// A scalar local given an array is already a type mismatch.
		boolean takesAnAggregate = !variable.getDimensions().isEmpty()
				|| CgUtil.asStruct(CgUtil.getType(variable)) != null;
		if (takesAnAggregate) {
			report(COPY, variable, Literals.VARIABLE__VALUE);
		}
	}

	/** Refuses {@code a == b} and {@code a != b} on arrays; the other operators are type errors already. */
	void checkComparison(ExpressionBinary binary) {
		boolean equality = "==".equals(binary.getOperator()) || "!=".equals(binary.getOperator());
		if (!equality) {
			return;
		}

		// An array of struct is already refused as a whole struct value.
		if (isWholePlainArray(binary.getLeft()) || isWholePlainArray(binary.getRight())) {
			report(COMPARE, binary, Literals.EXPRESSION_BINARY__OPERATOR);
		}
	}

	private static boolean isWholePlainArray(CgExpression expression) {
		return expression instanceof ExpressionVariable value && isWholeArray(value)
				&& CgUtil.asStruct(CgUtil.getType(value.getSource().getVariable())) == null;
	}

	/**
	 * Refuses a field of an array of struct read without an index ({@code ps.x}); it types as one value. An
	 * assignment to it is refused as a whole-array assignment.
	 */
	void checkUnindexedField(ExpressionVariable expression) {
		EObject container = expression.eContainer();
		boolean assigned = container instanceof StatementAssign assign && assign.getTarget() == expression;
		if (assigned || !isWholeArray(expression) || expression.getSource().getObjects().size() < 2) {
			return;
		}

		if (isDataArray(expression.getSource().getObjects().get(0))) {
			report("A field of an array of struct needs an element: write `ps[i].field`.", expression,
					Literals.EXPRESSION_VARIABLE__SOURCE);
		}
	}

	/** True when {@code expression} names a whole array variable, or a field of a whole array of struct. */
	private static boolean isWholeArray(ExpressionVariable expression) {
		boolean selectsInside = expression.getPropertyName() != null || !expression.getIndexes().isEmpty()
				|| !expression.getMembers().isEmpty() || expression.getSliceHigh() != null;
		if (selectsInside || expression.getSource() == null || expression.getSource().getObjects().isEmpty()) {
			return false;
		}

		Named root = expression.getSource().getObjects().get(0);
		return isDataArray(root) || isDataArray(expression.getSource().getVariable());
	}

	/** True for an array variable that holds data: ports may be arrays too, and are not one. */
	private static boolean isDataArray(Named named) {
		if (!(named instanceof Variable variable) || variable.eIsProxy()) {
			return false;
		}
		EObject container = variable.eContainer();
		boolean data = container instanceof VarDecl || container instanceof StatementVariable;
		return data && !variable.getDimensions().isEmpty();
	}

	private void report(String message, EObject source, EStructuralFeature feature) {
		reporter.error(message, source, feature, -1, BlockingIssueCodes.ERR_ARRAY_WHOLE_VALUE_USE);
	}
}
