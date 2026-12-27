/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.models.ir.Expression;
import org.eclipse.emf.ecore.EObject;

/**
 * This interface defines a method for a class that can transform a Cx expression into an IR
 * expression.
 * 
 */
public interface Transformer {

	/**
	 * Transforms {@code object} (a statement, expression or declaration) into IR, and returns it.
	 */
	EObject doSwitch(EObject object);

	/**
	 * Transforms the given expression without assigning to a particular target.
	 * 
	 * @param expression
	 *            an AST expression
	 * @return an IR expression
	 */
	Expression transformExpr(CgExpression expression);

}
