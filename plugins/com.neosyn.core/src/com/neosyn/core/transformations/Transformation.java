/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.core.transformations;

import com.neosyn.models.dpn.util.DpnSwitch;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.util.Void;

/**
 * This class defines an abstract transformation.
 * 
 */
public abstract class Transformation extends DpnSwitch<Void> {

	protected final AbstractIrVisitor irVisitor;

	/**
	 * Creates a transformation that applies the given visitor.
	 *
	 * @param irVisitor the visitor that does the work
	 */
	protected Transformation(AbstractIrVisitor irVisitor) {
		this.irVisitor = irVisitor;
	}

}
