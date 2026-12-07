/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation.properties;

import static com.neosyn.cg.validation.IssueCodes.ERR_CLOCK_ASSOCIATION;

import static com.neosyn.core.IProperties.ACTIVE_HIGH;
import static com.neosyn.core.IProperties.PROP_ACTIVE;
import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static com.neosyn.core.IProperties.PROP_NAME;
import static com.neosyn.core.IProperties.PROP_RESETS;

import java.util.Iterator;
import java.util.Map.Entry;
import java.util.function.Function;

import com.google.common.collect.Iterables;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;

/**
 * This class defines a properties checker for an instance.
 * 
 */
public class InstancePropertiesChecker extends PropertiesChecker {

	/**
	 * the NO_CLOCK string is not a valid identifier, only used internally
	 */
	private static final String NO_CLOCK = "<no clock>";

	public InstancePropertiesChecker(IJsonErrorHandler handler) {
		this(handler, false);
	}

	/**
	 * @param innerTask
	 *            the instance is an anonymous inner task ({@code c = new task { ... };}): its
	 *            properties ARE its declaration's, already checked as one, so a bad reset is reported
	 *            in the declaration's words and the validator prints it once (TRAPS T314)
	 */
	public InstancePropertiesChecker(IJsonErrorHandler handler, boolean innerTask) {
		super(handler);
		this.innerTask = innerTask;
	}

	private final boolean innerTask;

	/**
	 * This method returns an object that associates the given key array with the given value array.
	 * 
	 * @param keys
	 *            array of keys
	 * @param values
	 *            array of values
	 * @return an object associating keys with values
	 */
	private JsonObject associate(JsonArray keys, JsonArray values,
			Function<JsonElement, String> keyName, Function<JsonElement, JsonElement> valueName) {
		JsonObject object = new JsonObject();
		if (keys.size() == 0) {
			// when the entity declares no keys (no clocks => combinational)
			// we associate no values
			return object;
		}

		Iterator<JsonElement> it = values.iterator();
		for (JsonElement key : keys) {
			String keyString = keyName.apply(key);
			if (it.hasNext()) {
				object.add(keyString, valueName.apply(it.next()));
			} else {
				if (values.size() == 1) {
					// support repetition of one value
					object.add(keyString, valueName.apply(values.get(0)));
				} else {
					// not enough values given
					// this is verified and caught (by validateClocks for clocks)
					// with a !it.hasNext() test.
					break;
				}
			}
		}

		while (it.hasNext()) {
			// too many values given
			object.add(keyName.apply(null), valueName.apply(it.next()));
		}

		return object;
	}

	/**
	 * Checks properties of <code>instance</code>.
	 * 
	 * @param instance
	 *            IR instance
	 */
	public void checkProperties(Instance instance) {
		Specializer specializer = new Specializer(handler);
		specializer.visitArguments(instance);

		updateClocksInstantiated(instance);
		updateResets(instance);
	}

	/**
	 * Checks and transforms the clocks in the properties of the given instance. Clocks accepts an
	 * array and an object. If clocks is an array, this method transforms it to an object and checks
	 * it.
	 * 
	 * @param instance
	 */
	private void updateClocksInstantiated(Instance instance) {
		DPN dpn = instance.getDPN();
		JsonArray parentClocks = dpn.getProperties().getAsJsonArray(PROP_CLOCKS);

		Entity entity = instance.getEntity();
		// Skip clock update if entity is not resolved (e.g., external entity in CLI mode)
		if (entity == null) {
			return;
		}
		JsonArray entityClocks = entity.getProperties().getAsJsonArray(PROP_CLOCKS);
		// A built-in entity loaded from IR (or any entity that skipped
		// EntityPropertiesChecker) may not declare "clocks". Treat a missing
		// declaration as "no clocks" instead of dereferencing null downstream.
		if (entityClocks == null) {
			entityClocks = new JsonArray();
		}

		// use {clock: "name"} as a shortcut for {clocks: ["name"]}
		JsonObject properties = instance.getProperties();
		applyShortcut(properties, ABBR_CLOCK);

		JsonElement clocks = properties.get(PROP_CLOCKS);
		// T243: no clocks property = the compiler pairs them (only a one-clock instance can get here with more
		// network clocks; that keeps its old warning)
		boolean implicit = clocks == null;
		if (clocks == null || clocks.isJsonArray()) {
			JsonArray referenceClocks;
			if (clocks == null) {
				referenceClocks = parentClocks;
				// T243: with more network clocks than the instance's M > 1, pairing "the first M" is a guess
				// (a dual-clock RAM ends up on the wrong clock without a word): the user must say which.
				int m = entityClocks.size();
				if (m > 1 && parentClocks != null && parentClocks.size() > m) {
					handler.addError(properties, clockChoiceMessage(entity.getSimpleName(), entityClocks, parentClocks),
							ERR_CLOCK_ASSOCIATION);
					return;
				}
			} else if (checkClockArray(clocks)) {
				referenceClocks = clocks.getAsJsonArray();
			} else {
				// do not associate clocks
				return;
			}

			clocks = associate(entityClocks, referenceClocks,
					elt -> elt == null ? NO_CLOCK : elt.getAsString(), elt -> elt);
			properties.add(PROP_CLOCKS, clocks);
		} else if (!clocks.isJsonObject()) {
			// do not check clocks
			handler.addError(clocks, "clocks must be an array or an object");
			return;

		}

		validateClocks(clocks.getAsJsonObject(), parentClocks, entityClocks, implicit);
	}

	private void updateResets(Instance instance) {
		DPN dpn = instance.getDPN();
		JsonArray parentResets = dpn.getProperties().getAsJsonArray(PROP_RESETS);

		Entity entity = instance.getEntity();
		// Skip reset update if entity is not resolved (e.g., external entity in CLI mode)
		if (entity == null) {
			return;
		}
		JsonArray entityResets = entity.getProperties().getAsJsonArray(PROP_RESETS);
		// A built-in entity loaded from IR may declare "reset": null (no "resets"
		// array). Treat a missing declaration as "no resets" instead of NPE-ing.
		if (entityResets == null) {
			entityResets = new JsonArray();
		}

		// use {reset: {"x": "y"}} as a shortcut for {resets: [{"x": "y"}]}
		JsonObject properties = instance.getProperties();
		applyShortcut(properties, ABBR_RESET);

		JsonElement resets = properties.get(PROP_RESETS);
		if (resets == null || resets.isJsonArray()) {
			JsonArray referenceResets = resets == null ? parentResets : resets.getAsJsonArray();
			if (resets != null && !checkInstanceResets(referenceResets)) {
				// TRAPS T244: a string such as `reset: "ready"` was cast to an object (crash, network
				// skipped). The error blocks; an empty association keeps the emitter off the bad value.
				properties.add(PROP_RESETS, new JsonObject());
				return;
			}
			resets = associate(entityResets, referenceResets,
					elt -> elt == null ? "no reset"
							: elt.getAsJsonObject().get(PROP_NAME).getAsString(),
					elt -> elt.getAsJsonObject().get(PROP_NAME));
		} else if (!resets.isJsonObject()) {
			handler.addError(resets, "resets must be an array or an object");
			return;
		}

		properties.add(PROP_RESETS, resets);
	}

	/**
	 * TRAPS T244. Each reset given at an instance site must be an object; its {@code name} is the
	 * parent's reset the instance's reset is connected to. A missing name takes the default of a
	 * declaration ({@code "reset"} when {@code active: "high"}, else {@code "reset_n"}), as the
	 * properties page says the instance takes the same object -- it used to crash on JsonNull.
	 * Reports a blocking error at every other value (a string, a number, a name that is no string).
	 *
	 * @return <code>true</code> if every element is valid
	 */
	private boolean checkInstanceResets(JsonArray resets) {
		boolean valid = true;
		for (JsonElement reset : resets) {
			if (!checkResetObject(reset, innerTask ? "" : " -- at an instance, name is the parent's reset it connects to")) {
				valid = false;
				continue;
			}
			JsonObject obj = reset.getAsJsonObject();
			if (!obj.has(PROP_NAME)) {
				obj.addProperty(PROP_NAME, ACTIVE_HIGH.equals(obj.get(PROP_ACTIVE)) ? "reset" : "reset_n");
			}
		}
		return valid;
	}

	/**
	 * Validates the given clocks object.
	 * 
	 * @param clocks
	 *            a clocks object
	 * @param parentClocks
	 *            a list of parent clocks
	 * @param entityClocks
	 *            a list of entity clocks
	 */
	private static String clockChoiceMessage(String entityName, JsonArray entityClocks, JsonArray parentClocks) {
		StringBuilder names = new StringBuilder();
		StringBuilder example = new StringBuilder();
		for (int i = 0; i < entityClocks.size(); i++) {
			String c = entityClocks.get(i).getAsString();
			names.append(i == 0 ? "" : ", ").append(c);
			example.append(i == 0 ? "" : ", ").append(c).append(": \"").append(parentClocks.get(i).getAsString())
					.append('"');
		}
		StringBuilder parents = new StringBuilder();
		for (int i = 0; i < parentClocks.size(); i++) {
			parents.append(i == 0 ? "" : ", ").append(parentClocks.get(i).getAsString());
		}
		return entityName + " has " + entityClocks.size() + " clocks (" + names + ") and this network has "
				+ parentClocks.size() + " (" + parents + "): say which network clock drives each, e.g. "
				+ "new " + entityName + "({ clocks: { " + example + " } })";
	}

	private void validateClocks(JsonObject clocks, JsonArray parentClocks, JsonArray entityClocks,
			boolean implicit) {
		int size = entityClocks.size();
		int got = 0;

		Iterator<JsonElement> it = entityClocks.iterator();
		for (Entry<String, JsonElement> pair : clocks.entrySet()) {
			String clockName = pair.getKey();
			if (NO_CLOCK.equals(clockName)) {
				// no more clocks after this one => mismatch in number of clocks
				got = clocks.entrySet().size();
				break;
			}

			if (!it.hasNext()) {
				// no more entity clocks => mismatch in number of clocks
				break;
			}

			// check we use a valid entity clock name
			String expected = it.next().getAsString();
			if (!clockName.equals(expected)) {
				handler.addError(clocks, "given clock name \"" + clockName
						+ "\" does not match entity's clock \"" + expected + "\"", ERR_CLOCK_ASSOCIATION);
			}

			// check value
			JsonElement value = pair.getValue();
			if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
				got++;
				if (!Iterables.contains(parentClocks, value)) {
					handler.addError(value, "given clock name \"" + value.getAsString()
							+ "\" does not appear in parent's clocks " + parentClocks, ERR_CLOCK_ASSOCIATION);
				}
			} else {
				handler.addError(value, "invalid clock value: " + value.toString(), ERR_CLOCK_ASSOCIATION);
			}
		}

		if (got < size) {
			String msg = "not enough clocks given, expected " + size + " clocks, got " + got;
			handler.addError(clocks, msg, ERR_CLOCK_ASSOCIATION);
		} else if (got > size) {
			String msg = "too many clocks given, expected " + size + " clocks, got " + got;
			// a clocks list the user wrote too long blocks; a one-clock instance paired implicitly with
			// the first of several network clocks keeps its old warning (T243 decided M > 1 only)
			handler.addError(clocks, msg, implicit ? null : ERR_CLOCK_ASSOCIATION);
		}
	}

}
