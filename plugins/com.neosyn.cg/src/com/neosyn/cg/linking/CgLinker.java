/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.linking;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.diagnostics.IDiagnosticConsumer;
import org.eclipse.xtext.linking.lazy.LazyLinker;

import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgFactory;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementIf;

/**
 * This class extends the lazy linker to clear the property variables in ExpressionVariable, and to
 * lower a `switch` (Redesign #4): each case's condition, `selector == label || ...`, is built after
 * linking from copies of the selector and the labels, and dropped before the next linking.
 *
 * <p>After linking, because a copy keeps the cross-reference PROXIES of what it copies, and a proxy
 * resolves through the original's node -- the copy itself has none, and the clean-up before each
 * linking (AbstractCleaningLinker) empties every cross-reference of the resource, so copies made
 * earlier would never link. Dropped before linking for the same reason: a stale copy holds
 * references the clean-up just emptied. A diagnostic on a copy is placed on its case (the nearest
 * container with a node), as TransformerUtil.getStartLine does for line numbers.
 */
public class CgLinker extends LazyLinker {

	@Override
	protected void beforeModelLinked(EObject model, IDiagnosticConsumer diagnosticsConsumer) {
		super.beforeModelLinked(model, diagnosticsConsumer);

		Resource resource = model.eResource();
		TreeIterator<EObject> it = EcoreUtil.getAllContents(resource, false);
		while (it.hasNext()) {
			EObject eObject = it.next();
			if (eObject instanceof ExpressionVariable) {
				ExpressionVariable expr = (ExpressionVariable) eObject;
				if (expr.getProperty() != null) {
					expr.setProperty(null);
				}
			} else if (eObject instanceof StatementIf && ((StatementIf) eObject).getSelector() != null) {
				for (Branch branch : ((StatementIf) eObject).getBranches()) {
					branch.setCondition(null); // rebuilt in afterModelLinked
				}
			}
		}
	}

	@Override
	protected void afterModelLinked(EObject model, IDiagnosticConsumer diagnosticsConsumer) {
		super.afterModelLinked(model, diagnosticsConsumer);
		TreeIterator<EObject> it = EcoreUtil.getAllContents(model.eResource(), false);
		while (it.hasNext()) {
			EObject eObject = it.next();
			if (eObject instanceof StatementIf && ((StatementIf) eObject).getSelector() != null) {
				lowerSwitch((StatementIf) eObject);
			}
		}
	}

	/** Gives each case of a `switch` its condition; the `default` (no labels) stays the else. */
	private static void lowerSwitch(StatementIf stmt) {
		for (Branch branch : stmt.getBranches()) {
			CgExpression condition = null;
			for (CgExpression label : branch.getLabels()) {
				ExpressionBinary equals = CgFactory.eINSTANCE.createExpressionBinary();
				equals.setLeft(EcoreUtil.copy(stmt.getSelector()));
				equals.setOperator("==");
				equals.setRight(EcoreUtil.copy(label));
				if (condition == null) {
					condition = equals;
				} else {
					ExpressionBinary or = CgFactory.eINSTANCE.createExpressionBinary();
					or.setLeft(condition);
					or.setOperator("||");
					or.setRight(equals);
					condition = or;
				}
			}
			branch.setCondition(condition);
		}
	}

}
