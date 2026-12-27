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
import com.google.gson.JsonElement;
import com.neosyn.models.dpn.Port;
import java.util.ArrayList;
import java.util.List;

/**
 * A port's test vectors as one flat list, and for a {@code framed} port the frame boundary of
 * each. The chosen syntax: each inner list is one frame, `last` on its final
 * value -- `a: [[1, 2, 3], [4, 5]]`; a flat list on a framed port is ONE frame. A null entry
 * drives or checks nothing, so `last` goes on the frame's last NON-null value.
 * EntityPropertiesChecker has already refused nested lists on any other port.
 */
final class Vectors {

	final List<JsonElement> values = new ArrayList<>();

	/** Null unless the port is framed. */
	final List<Boolean> lasts;

	/** Reads the vectors of a port from its JSON array, in frames when the port is framed. */
	Vectors(Port port, JsonArray json) {
		lasts = port.isFramed() ? new ArrayList<>() : null;
		if (lasts == null) {
			json.forEach(values::add);
			return;
		}
		boolean nested = json.size() > 0 && json.get(0).isJsonArray();
		if (!nested) {
			addFrame(json);
			return;
		}
		for (JsonElement frame : json) {
			addFrame(frame.getAsJsonArray());
		}
	}

	private void addFrame(JsonArray frame) {
		int end = frame.size() - 1;
		while (end >= 0 && frame.get(end).isJsonNull()) {
			end--;
		}
		for (int i = 0; i < frame.size(); i++) {
			values.add(frame.get(i));
			lasts.add(i == end);
		}
	}

	/** Returns the number of values. */
	int size() {
		return values.size();
	}
}
