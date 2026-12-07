/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation.properties;

import static com.neosyn.cg.validation.IssueCodes.ERR_CLOCK_NAME;
import static com.neosyn.cg.validation.IssueCodes.ERR_TEST_VECTORS;
import static com.neosyn.core.IProperties.ACTIVE_HIGH;
import static com.neosyn.core.IProperties.ACTIVE_LOW;
import static com.neosyn.core.IProperties.DEFAULT_CLOCK;
import static com.neosyn.core.IProperties.PROP_ACTIVE;
import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static com.neosyn.core.IProperties.PROP_NAME;
import static com.neosyn.core.IProperties.PROP_RESETS;
import static com.neosyn.core.IProperties.PROP_TEST;
import static com.neosyn.core.IProperties.RESET_ASYNCHRONOUS;
import static com.neosyn.core.IProperties.RESET_SYNCHRONOUS;
import static com.neosyn.cg.CgConstants.PROP_TYPE;
import static com.neosyn.cg.CgConstants.TYPE_COMBINATIONAL;
import static com.neosyn.models.ir.util.IrUtil.array;
import static com.neosyn.models.ir.util.IrUtil.obj;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Map.Entry;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgType;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.cg.TypeRef;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;

/**
 * This class defines a properties checker for an entity.
 * 
 */
public class EntityPropertiesChecker extends PropertiesChecker {

	public EntityPropertiesChecker(IJsonErrorHandler handler) {
		super(handler);
	}

	private void checkClocksDeclared(JsonObject properties) {
		applyShortcut(properties, ABBR_CLOCK);

		// if there are no clocks, or if they are not valid, use default clock
		JsonElement clocks = properties.get(PROP_CLOCKS);
		if (clocks == null || !checkClockArray(clocks)) {
			properties.add(PROP_CLOCKS, array(DEFAULT_CLOCK));
			return;
		}

		// TRAPS T244: a clock name becomes a port of the HDL, so it must be an identifier.
		// `clocks: ["9clk"]` built behind Success into `posedge 9clk`, which does not parse.
		for (JsonElement clock : clocks.getAsJsonArray()) {
			if (!IDENTIFIER.matcher(clock.getAsString()).matches()) {
				handler.addError(clock, "clock name \"" + clock.getAsString()
						+ "\" is not an identifier (a letter or _, then letters, digits or _)",
						ERR_CLOCK_NAME);
			}
		}
	}

	private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	/**
	 * Checks the given properties of the <code>instantiable</code>.
	 * 
	 * @param instantiable
	 *            a Cx instantiable
	 * @param properties
	 *            JSON properties
	 */
	public void checkProperties(Instantiable instantiable, JsonObject properties) {
		checkTest(instantiable, properties.get(PROP_TEST));

		JsonElement type = properties.get(PROP_TYPE);
		if (type != null) {
			if (type.isJsonPrimitive()) {
				JsonPrimitive entityType = properties.getAsJsonPrimitive(PROP_TYPE);
				if (TYPE_COMBINATIONAL.equals(entityType)) {
					// set an empty list of clocks and resets
					properties.add(PROP_CLOCKS, array());
					properties.add(PROP_RESETS, array());
					return;
				} else {
					handler.addError(entityType,
							"the only valid value of type is \"combinational\", ignored.");
				}
			} else {
				handler.addError(type, "type must be a string");
			}
		}

		checkClocksDeclared(properties);
		checkResetDeclared(properties);
	}

	/**
	 * Checks that the "resets" property is properly declared.
	 * 
	 * @param properties
	 *            properties
	 */
	private void checkResetDeclared(JsonObject properties) {
		applyShortcut(properties, ABBR_RESET);

		// if there are no resets, or if they are not valid, use default clock
		JsonElement resets = properties.get(PROP_RESETS);
		if (resets == null || !resets.isJsonArray()) {
			resets = array(obj());
			properties.add(PROP_RESETS, resets);
		}

		for (JsonElement reset : resets.getAsJsonArray()) {
			// TRAPS T244: `properties { reset: "ready" }` was kept as a string and crashed the HDL emitter
			if (checkResetObject(reset, "")) {
				JsonObject resetObj = reset.getAsJsonObject();

				JsonPrimitive type = resetObj.getAsJsonPrimitive(PROP_TYPE);
				if (type == null
						|| !RESET_ASYNCHRONOUS.equals(type) && !RESET_SYNCHRONOUS.equals(type)) {
					// default is asynchronous reset
					resetObj.add(PROP_TYPE, RESET_ASYNCHRONOUS);
				}

				JsonPrimitive active = resetObj.getAsJsonPrimitive(PROP_ACTIVE);
				if (active == null || !ACTIVE_HIGH.equals(active) && !ACTIVE_LOW.equals(active)) {
					// default is active low reset
					resetObj.add(PROP_ACTIVE, ACTIVE_LOW);
				}

				if (!resetObj.has(PROP_NAME)) {
					// compute default name
					if (ACTIVE_LOW.equals(resetObj.getAsJsonPrimitive(PROP_ACTIVE))) {
						resetObj.addProperty(PROP_NAME, "reset_n");
					} else {
						resetObj.addProperty(PROP_NAME, "reset");
					}
				}
			}
		}
	}

	private static final Pattern TERMINATE_TERM = Pattern
			.compile("([A-Za-z_][A-Za-z0-9_]*)\\.([A-Za-z_][A-Za-z0-9_]*)");

	private static final String TERMINATE_FORM = "terminate takes one or more \"instance.flag\" joined by \"&&\""
			+ " (each flag a bool state variable of that instance), e.g. \"a.finished && b.finished\"";

	/**
	 * TRAPS T219. A network's {@code terminate:} names the flags that end the run: one or more
	 * {@code instance.flag} joined by {@code &&} (decision 2026-11-08). Anything else used to be
	 * accepted silently and then split at the first '.', so {@code "a.finished && b.finished"}
	 * became the field name {@code "finished && b.finished"}: simulate died with a
	 * ClassFormatError and the generated testbench did not elaborate. Each term must now name an
	 * instance of this network and a bool state variable of it; every other form is a blocking
	 * error that shows the accepted one.
	 */
	private void checkTerminate(Instantiable instantiable, JsonElement terminate) {
		if (!terminate.isJsonPrimitive() || !terminate.getAsJsonPrimitive().isString()) {
			handler.addError(terminate, TERMINATE_FORM, ERR_TEST_VECTORS);
			return;
		}
		if (!(instantiable instanceof Network)) {
			return;
		}
		Network network = (Network) instantiable;
		for (String raw : terminate.getAsString().split("&&", -1)) {
			String term = raw.trim();
			Matcher m = TERMINATE_TERM.matcher(term);
			if (!m.matches()) {
				handler.addError(terminate, TERMINATE_FORM + "; \"" + term + "\" is not of that form",
						ERR_TEST_VECTORS);
				continue;
			}
			String instName = m.group(1);
			String flagName = m.group(2);
			Inst inst = null;
			List<String> names = new ArrayList<>();
			for (Inst candidate : network.getInstances()) {
				names.add(candidate.getName());
				if (instName.equals(candidate.getName())) {
					inst = candidate;
				}
			}
			if (inst == null) {
				handler.addError(terminate, "terminate: \"" + instName + "\" is not an instance of network "
						+ network.getName() + " (its instances: " + String.join(", ", names) + ")",
						ERR_TEST_VECTORS);
				continue;
			}
			Instantiable target = inst.getTask() != null ? inst.getTask() : inst.getEntity();
			if (target == null || target.eIsProxy()) {
				continue; // an unresolved task is reported where it is referenced
			}
			List<String> flags = new ArrayList<>();
			Variable flag = null;
			for (Variable variable : CgUtil.getVariables(target)) {
				if (isBoolStateVariable(variable)) {
					flags.add(variable.getName());
					if (flagName.equals(variable.getName())) {
						flag = variable;
					}
				}
			}
			if (flag == null) {
				handler.addError(terminate, "terminate: \"" + term + "\" must name a bool state variable of instance "
						+ instName + (flags.isEmpty() ? ", which has none" : " (it has: " + String.join(", ", flags) + ")"),
						ERR_TEST_VECTORS);
			}
		}
	}

	/** A scalar bool state variable: not a function, a parameter or an array. */
	private static boolean isBoolStateVariable(Variable variable) {
		if (!(variable.eContainer() instanceof VarDecl) || CgUtil.isFunction(variable)
				|| !variable.getDimensions().isEmpty()) {
			return false;
		}
		CgType type = ((VarDecl) variable.eContainer()).getType();
		if (type instanceof TypeDecl) {
			return "bool".equals(((TypeDecl) type).getSpec());
		}
		// a typedef: accept it rather than refuse a flag we cannot see through here
		return type instanceof TypeRef;
	}

	/**
	 * Checks the "test" property. We use an instantiable because the entity is not translated when
	 * we do this check (in the skeleton maker).
	 * 
	 * @param instantiable
	 *            instantiable
	 * @param test
	 *            test element
	 */
	private void checkTest(Instantiable instantiable, JsonElement test) {
		if (test == null) {
			return;
		}

		if (!test.isJsonObject()) {
			// test: true is valid for marking a network as a test entity
			// Only add error if it's not a boolean
			if (!test.isJsonPrimitive() || !test.getAsJsonPrimitive().isBoolean()) {
				handler.addError(test, "test must be an object or boolean", ERR_TEST_VECTORS);
			}
			return;
		}

		JsonObject objTest = test.getAsJsonObject();

		// "terminate" is a special key for simulation termination, not a port name
		if (objTest.has("terminate")) {
			checkTerminate(instantiable, objTest.get("terminate"));
			return;
		}

		Set<String> ports = new HashSet<>();
		// Array ports whose size is not a literal: their elements are accepted by PREFIX,
		// because the size is only known once the dimension expression is evaluated and this
		// check runs before that (it takes the AST, not a translated entity).
		Set<String> openArrayPrefixes = new HashSet<>();
		for (Variable port : CgUtil.getPorts(instantiable.getPortDecls())) {
			String name = port.getName();

			// An ARRAY port carries no vectors of its own: it fans out to one port per
			// element, so the vectors belong to `W_0`..`W_N-1`.
			if (!port.getDimensions().isEmpty()) {
				int size = literalSize(port);
				if (size < 0) {
					openArrayPrefixes.add(name);
					continue;
				}
				for (int i = 0; i < size; i++) {
					String elementName = name + "_" + i;
					ports.add(elementName);
					if (!objTest.has(elementName)) {
						handler.addError(objTest, "missing test values for array port element \""
								+ elementName + "\"");
						continue;
					}
					if (!objTest.get(elementName).isJsonArray()) {
						handler.addError(objTest, "test values for array port element \""
								+ elementName + "\" must be an array", ERR_TEST_VECTORS);
					}
				}
				continue;
			}

			ports.add(name);

			if (!objTest.has(name)) {
				handler.addError(objTest, "missing test values for port \"" + name + "\"");
				continue;
			}

			JsonElement values = objTest.get(name);
			if (!values.isJsonArray()) {
				handler.addError(objTest, "test values for port \"" + name + "\" must be an array",
						ERR_TEST_VECTORS);
				continue;
			}
			checkFrames(objTest, name, values.getAsJsonArray(), CgUtil.isFramed(port));
		}

		for (Entry<String, JsonElement> entry : objTest.entrySet()) {
			String name = entry.getKey();
			if (!ports.contains(name) && !isElementOf(openArrayPrefixes, name)) {
				handler.addError(objTest, "unknown port \"" + name + "\"");
			}
		}
	}

	/**
	 * Frames in test vectors (TRAPS T58): on a `framed` port each inner list is one frame --
	 * `a: [[1, 2, 3], [4, 5]]` -- or a flat list is a single frame. Nested lists anywhere else,
	 * or a framed port mixing frames with plain values, are refused here, before TestGenerator.
	 */
	private void checkFrames(JsonObject objTest, String name, JsonArray values, boolean framed) {
		int frames = 0;
		for (JsonElement value : values) {
			if (value.isJsonArray()) {
				frames++;
				for (JsonElement inner : value.getAsJsonArray()) {
					if (inner.isJsonArray()) {
						handler.addError(objTest, "test values for port \"" + name
								+ "\": a frame is a list of values, not of lists", ERR_TEST_VECTORS);
						return;
					}
				}
			}
		}
		if (frames == 0) {
			return;
		}
		if (!framed) {
			handler.addError(objTest, "test values for port \"" + name + "\" contain lists, which mark"
					+ " frames; only a `framed` port has frames -- declare it `framed`, or give one flat list",
					ERR_TEST_VECTORS);
		} else if (frames != values.size()) {
			handler.addError(objTest, "test values for framed port \"" + name + "\" mix frames and single"
					+ " values: write every frame as a list, e.g. [[1, 2, 3], [4, 5]], or give one flat list"
					+ " (a single frame)", ERR_TEST_VECTORS);
		}
	}

	/**
	 * The declared size of an array port when the dimension is an integer literal, or -1
	 * when it is anything else (a `const`, an expression) -- this check runs on the AST,
	 * before dimension expressions can be evaluated.
	 */
	private int literalSize(Variable port) {
		com.neosyn.cg.cg.CgExpression dim = port.getDimensions().get(0);
		if (dim instanceof com.neosyn.cg.cg.ExpressionInteger) {
			java.math.BigInteger value = ((com.neosyn.cg.cg.ExpressionInteger) dim).getValue();
			if (value != null && value.signum() > 0) {
				return value.intValue();
			}
		}
		return -1;
	}

	/** True when {@code name} is `<prefix>_<digits>` for one of the given array ports. */
	private boolean isElementOf(Set<String> arrayPrefixes, String name) {
		int underscore = name.lastIndexOf('_');
		if (underscore <= 0 || underscore == name.length() - 1) {
			return false;
		}
		String prefix = name.substring(0, underscore);
		if (!arrayPrefixes.contains(prefix)) {
			return false;
		}
		for (int i = underscore + 1; i < name.length(); i++) {
			if (!Character.isDigit(name.charAt(i))) {
				return false;
			}
		}
		return true;
	}

}
