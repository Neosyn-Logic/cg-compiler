/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.CgConstants.NAME_LOOP;
import static com.neosyn.cg.CgConstants.NAME_LOOP_DEPRECATED;
import static com.neosyn.cg.CgConstants.NAME_SETUP;
import static com.neosyn.cg.CgConstants.NAME_SETUP_DEPRECATED;
import static com.neosyn.core.IProperties.PROP_CLOCKS;

import com.google.gson.JsonElement;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.dpn.Actor;

/**
 * The two facts about a task every IR path decides first: is it combinational, and which functions
 * are its {@code setup} and {@code loop}. CgGenerator (the test suite's path), TransformationHandler
 * (the shipped jar) and CombinationalVisitor each had their own copy (REFACTOR 3.1) -- the drift
 * the "two IR paths" rule warns about starts with copies like these.
 */
public final class TaskShape {

	private TaskShape() {
	}

	/**
	 * True when the actor has no clock: {@code properties { clocks: [] }} or
	 * {@code properties { type: "combinational" }}.
	 */
	public static boolean isCombinational(Actor actor) {
		JsonElement clocks = actor.getProperties().get(PROP_CLOCKS);
		if (clocks != null && clocks.isJsonArray() && clocks.getAsJsonArray().isEmpty()) {
			return true;
		}
		JsonElement type = actor.getProperties().get("type");
		return type != null && type.isJsonPrimitive() && "combinational".equals(type.getAsString());
	}

	/** The task's {@code setup} (or deprecated {@code init}) function; the last one wins; null if none. */
	public static Variable setup(Task task) {
		return lastFunction(task, NAME_SETUP, NAME_SETUP_DEPRECATED);
	}

	/** The task's {@code loop} (or deprecated {@code run}) function; the last one wins; null if none. */
	public static Variable loop(Task task) {
		return lastFunction(task, NAME_LOOP, NAME_LOOP_DEPRECATED);
	}

	private static Variable lastFunction(Task task, String name, String deprecated) {
		Variable found = null;
		for (Variable function : CgUtil.getFunctions(task)) {
			if (name.equals(function.getName()) || deprecated.equals(function.getName())) {
				found = function;
			}
		}
		return found;
	}
}
