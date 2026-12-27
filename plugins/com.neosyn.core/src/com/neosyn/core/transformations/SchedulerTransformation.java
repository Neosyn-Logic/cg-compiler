/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.core.transformations;

import static com.neosyn.models.util.SwitchUtil.DONE;

import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.util.Void;

/**
 * This class defines a transformation that transforms the scheduler of actions.
 * 
 */
public class SchedulerTransformation extends Transformation {

	/**
	 * Creates a transformation that applies the given visitor to the scheduler of every action.
	 *
	 * @param irVisitor the visitor that does the work
	 */
	public SchedulerTransformation(AbstractIrVisitor irVisitor) {
		super(irVisitor);
	}

	@Override
	public Void caseActor(Actor actor) {
		for (Action action : actor.getActions()) {
			irVisitor.doSwitch(action.getScheduler());
		}

		return DONE;
	}

}
