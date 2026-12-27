/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;

/** The notes the test harness adds to the failure lines of a check, so the HDL and Fast Sim print the same. */
final class FailureNotes {

	private FailureNotes() {
	}

	/** Actor property written by the compiler (PushInputMissedCheck.PROP_PUSH_READS). */
	private static final String PROP_PUSH_READS = "push_loop_reads";

	/**
	 * The inputs the harness presents at vector {@code i}, e.g. {@code x=0 w=0 b=0}, so
	 * a wrong output can be told from a wrong stimulus at once. It is the same INDEX of each
	 * input's vector: exact for a task that reads once per cycle, an approximation otherwise.
	 */
	static String inputsAt(Instance dut, JsonObject test, int i) {
		if (test == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (Port input : dut.getEntity().getInputs()) {
			JsonArray json = test.getAsJsonArray(input.getName());
			if (json == null || json.size() == 0) {
				continue;
			}
			Vectors values = new Vectors(input, json);
			if (sb.length() > 0) {
				sb.append(' ');
			}
			sb.append(input.getName()).append('=');
			sb.append(i < values.size() && !values.values.get(i).isJsonNull()
					? values.values.get(i).getAsString() : "-");
		}
		return sb.length() == 0 ? "" : " inputs at vector " + i + ": " + sb
				+ (pushNotes(dut.getEntity(), test).isEmpty() ? "" : "." + pushNotes(dut.getEntity(), test));
	}

	/**
	 * For each vector-driven push input that the task reads in only some cycles of its
	 * loop, one sentence (the compiler wrote it; the editor warning says the same). It is added to
	 * the FAILURE lines only, so Fast Sim, Verilog and VHDL print it identically, and a pass stays quiet.
	 */
	static String pushNotes(Entity entity, JsonObject test) {
		if (test == null || entity.getProperties() == null || !entity.getProperties().has(PROP_PUSH_READS)) {
			return "";
		}
		JsonObject notes = entity.getProperties().getAsJsonObject(PROP_PUSH_READS);
		StringBuilder sb = new StringBuilder();
		for (Port input : entity.getInputs()) {
			JsonArray json = test.getAsJsonArray(input.getName());
			if (json != null && json.size() > 0 && notes.has(input.getName())) {
				sb.append(' ').append(notes.get(input.getName()).getAsString());
			}
		}
		return sb.toString();
	}
}
