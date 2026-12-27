/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgType;
import com.neosyn.cg.cg.Enum;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.cg.TypeRef;
import com.neosyn.cg.cg.Typedef;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.ir.OpBinary;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;

/**
 * Tells what is the same in every specialisation of a task or network: a type or a constant that reads no
 * parameter. A generic parameter, and a {@code const} of a task or network (an instance can override it),
 * are parameters; bundle constants and the constants local to a function are not, unless built from one.
 */
final class FixedDeclarations {

	/** Constants defined in terms of constants are followed this far; a longer (or cyclic) chain is unknown. */
	private static final int MAX_DEPTH = 16;

	/** Whether {@code e} is written with literals and fixed constants only. */
	boolean isConstantExpression(CgExpression e) {
		return isFixed(e, 0);
	}

	/** Whether the declared type of {@code variable} is the same in every specialisation. */
	boolean hasFixedType(Variable variable) {
		return isFixedType(CgUtil.getType(variable), 0);
	}

	private boolean isFixed(CgExpression e, int depth) {
		if (e instanceof ExpressionInteger) {
			return true;
		}
		if (e instanceof ExpressionUnary unary) {
			return "-".equals(unary.getOperator()) && isFixed(unary.getExpression(), depth);
		}
		if (e instanceof ExpressionBinary binary) {
			OpBinary op = OpBinary.getOperator(binary.getOperator());
			return op != null && !op.isComparison() && isFixed(binary.getLeft(), depth)
					&& isFixed(binary.getRight(), depth);
		}
		return e instanceof ExpressionVariable ref && isFixedConstant(ref, depth);
	}

	/** A bare name of a constant that no instance can override and whose value is fixed too. */
	private boolean isFixedConstant(ExpressionVariable ref, int depth) {
		boolean bare = ref.getSource() != null && ref.getIndexes().isEmpty() && ref.getParameters().isEmpty()
				&& ref.getSliceHigh() == null && ref.getPropertyName() == null;
		Variable variable = bare ? ref.getSource().getVariable() : null;
		if (variable == null || variable.eIsProxy() || depth >= MAX_DEPTH || CgUtil.isFunction(variable)
				|| !CgUtil.isConstant(variable) || isParameter(variable)) {
			return false;
		}
		return variable.getValue() instanceof CgExpression value && isFixed(value, depth + 1)
				&& isFixedType(CgUtil.getType(variable), depth + 1);
	}

	private static boolean isParameter(Variable variable) {
		if (variable.eContainer() instanceof Instantiable) {
			return true;
		}
		// A bundle is an Instantiable too, but nothing overrides its constants.
		EObject owner = variable.eContainer() instanceof VarDecl decl ? decl.eContainer() : null;
		return owner instanceof Instantiable && !(owner instanceof Bundle);
	}

	private boolean isFixedType(CgType type, int depth) {
		if (type == null || depth >= MAX_DEPTH) {
			return false;
		}
		if (type instanceof TypeRef ref) {
			if (ref.getTypeDef() instanceof Typedef typedef) {
				return isFixedType(typedef.getType(), depth + 1);
			}
			return ref.getTypeDef() instanceof Enum declared
					&& (declared.getUnderlying() == null || isFixedType(declared.getUnderlying(), depth + 1));
		}

		CgExpression size = ((TypeDecl) type).getSize();
		if (size == null) {
			return true;
		}
		List<ExpressionVariable> refs = new ArrayList<>(
				EcoreUtil2.getAllContentsOfType(size, ExpressionVariable.class));
		if (size instanceof ExpressionVariable self) {
			refs.add(self);
		}
		return refs.stream().allMatch(ref -> isFixedConstant(ref, depth + 1));
	}
}
