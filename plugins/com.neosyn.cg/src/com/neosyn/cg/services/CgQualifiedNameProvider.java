/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.services;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.naming.DefaultDeclarativeQualifiedNameProvider;
import org.eclipse.xtext.naming.QualifiedName;

/**
 * This class defines a qualified name provider for Cx that computes the qualified name of a module
 * as its simple name (file name without extension).
 */
public class CgQualifiedNameProvider extends DefaultDeclarativeQualifiedNameProvider {

	@Override
	public QualifiedName getFullyQualifiedName(final EObject obj) {
		if (obj instanceof Variable && obj.eContainer() instanceof ExpressionVariable) {
			// Synthetic variables that belong to an ExpressionVariable have no name of their own.
			return null;
		}

		return super.getFullyQualifiedName(obj);
	}

	/** The qualified name of a module is its package. */
	protected QualifiedName qualifiedName(Module module) {
		return getConverter().toQualifiedName(CgUtil.packageOf(module));
	}

	/** An anonymous task is named after its container; a named one uses the default name. */
	protected QualifiedName qualifiedName(Task task) {
		String name = task.getName();
		if (name == null) {
			EObject container = task.eContainer();
			QualifiedName containerName = getFullyQualifiedName(container);
			int size = containerName.getSegmentCount();
			String taskName = containerName.getSegment(size - 2) + "_" + containerName.getLastSegment();
			return containerName.skipLast(2).append(taskName);
		}

		// Returning null makes Xtext use the task's "name" attribute and its container.
		return null;
	}

}
