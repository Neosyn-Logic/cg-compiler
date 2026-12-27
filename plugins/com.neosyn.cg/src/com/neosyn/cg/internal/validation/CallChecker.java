/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.ERR_TYPE_MISMATCH;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.services.CgPrinter;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.util.TypePrinter;
import com.neosyn.models.ir.util.TypeUtil;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/** Checks that the arguments of a call can be assigned to the parameters of the function it calls. */
final class CallChecker extends Checker {

	private final TypeContext context;

	private final NarrowingChecker narrowing;

	CallChecker(ValidationMessageAcceptor acceptor, TypeContext context, NarrowingChecker narrowing) {
		super(acceptor);
		this.context = context;
		this.narrowing = narrowing;
	}

	/** Reports a call whose arguments do not match the parameters of {@code function} in number or type. */
	void checkArguments(Variable function, ExpressionVariable call) {
		// An argument is an assignment to the parameter, judged at its declared width: `fxmul(bv - av, tv)`
		// (i33 from an i32 subtraction) wraps, as a write does.
		List<Type> argumentTypes = new ArrayList<>();
		for (CgExpression argument : call.getParameters()) {
			argumentTypes.add(narrowing.storageType(argument));
		}

		EList<Variable> parameters = function.getParameters();
		if (parameters.size() == argumentTypes.size() && allAssignable(argumentTypes, parameters)) {
			return;
		}

		List<String> typeNames = new ArrayList<>();
		for (Type type : argumentTypes) {
			typeNames.add(new TypePrinter().toString(type));
		}
		error("The method " + new CgPrinter().toString(function) + " is not applicable for the arguments ("
				+ String.join(", ", typeNames) + ")", call, null, ERR_TYPE_MISMATCH);
	}

	/** Whether every argument that has a type can be assigned to the parameter in the same position. */
	private boolean allAssignable(List<Type> argumentTypes, EList<Variable> parameters) {
		for (int i = 0; i < parameters.size(); i++) {
			Type target = context.typeOf(parameters.get(i));
			Type source = argumentTypes.get(i);
			if (target != null && source != null && !TypeUtil.canAssign(source, target)) {
				return false;
			}
		}
		return true;
	}
}
