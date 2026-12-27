/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation.properties;

import static com.neosyn.cg.CgConstants.PROP_TYPE;
import static com.neosyn.cg.CgConstants.TYPE_COMBINATIONAL;
import static com.neosyn.cg.validation.IssueCodes.ERR_CLOCK_NAME;
import static com.neosyn.cg.validation.IssueCodes.ERR_TEST_VECTORS;
import static com.neosyn.cg.validation.IssueCodes.WARN_TEST_MISSING_INPUT_VECTOR;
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
import static com.neosyn.models.ir.util.IrUtil.array;
import static com.neosyn.models.ir.util.IrUtil.obj;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgType;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.cg.TypeRef;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map.Entry;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks the properties of an entity: clocks, resets, {@code type}, and the {@code test} block (its vectors, the
 * network's {@code terminate:} flags), filling in the defaults for what is missing or invalid.
 */
public class EntityPropertiesChecker extends PropertiesChecker {

	private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	private static final Pattern TERMINATE_TERM = Pattern
			.compile("([A-Za-z_][A-Za-z0-9_]*)\\.([A-Za-z_][A-Za-z0-9_]*)");

	private static final String TERMINATE_FORM = "terminate takes one or more \"instance.flag\" joined by \"&&\""
			+ " (each flag a bool state variable of that instance), e.g. \"a.finished && b.finished\"";

	/** The widest port whose stimulus values are checked against its width. */
	private static final int MAX_CHECKED_WIDTH = 4096;

	/** Whether a stimulus wider than its port blocks the build (an error) or only warns. */
	static final boolean WIDE_INPUT_VALUE_BLOCKING = false;

	private final ToIntFunction<Variable> widthOf;

	/**
	 * Creates a checker that does not check the width of test values.
	 *
	 * @param handler
	 *            receives the errors and warnings
	 */
	public EntityPropertiesChecker(IJsonErrorHandler handler) {
		this(handler, null);
	}

	/**
	 * Creates a checker.
	 *
	 * @param handler
	 *            receives the errors and warnings
	 * @param widthOf
	 *            the width in bits of a port's value (of one element for an array port), or -1
	 *            when it is not an integer or cannot be known here; null checks no width
	 */
	public EntityPropertiesChecker(IJsonErrorHandler handler, ToIntFunction<Variable> widthOf) {
		super(handler);
		this.widthOf = widthOf;
	}

	private void checkClocksDeclared(JsonObject properties) {
		applyShortcut(properties, ABBR_CLOCK);

		// if there are no clocks, or if they are not valid, use default clock
		JsonElement clocks = properties.get(PROP_CLOCKS);
		if (clocks == null || !checkClockArray(clocks)) {
			properties.add(PROP_CLOCKS, array(DEFAULT_CLOCK));
			return;
		}

		// A clock name becomes a port of the HDL, so it must be an identifier: `clocks: ["9clk"]` built into
		// `posedge 9clk`, which does not parse.
		for (JsonElement clock : clocks.getAsJsonArray()) {
			if (!IDENTIFIER.matcher(clock.getAsString()).matches()) {
				handler.addError(clock, "clock name \"" + clock.getAsString()
						+ "\" is not an identifier (a letter or _, then letters, digits or _)",
						ERR_CLOCK_NAME);
			}
		}
	}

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
			// A reset kept as a string (`properties { reset: "ready" }`) crashed the HDL emitter.
			if (checkResetObject(reset, "")) {
				fillResetDefaults(reset.getAsJsonObject());
			}
		}
	}

	private static void fillResetDefaults(JsonObject resetObj) {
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
			// The default name follows the polarity.
			if (ACTIVE_LOW.equals(resetObj.getAsJsonPrimitive(PROP_ACTIVE))) {
				resetObj.addProperty(PROP_NAME, "reset_n");
			} else {
				resetObj.addProperty(PROP_NAME, "reset");
			}
		}
	}

	/**
	 * Checks a network's {@code terminate:}, which names the flags that end the run: one or more
	 * {@code instance.flag} joined by {@code &&}. Each term must name an instance of this network and a bool state
	 * variable of it; every other form is a blocking error that shows the accepted one.
	 *
	 * <p>Anything looser would be split at the first '.', so {@code "a.finished && b.finished"} would become the
	 * field name {@code "finished && b.finished"}: simulation dies with a ClassFormatError and the generated
	 * testbench does not elaborate.
	 */
	private void checkTerminate(Instantiable instantiable, JsonElement terminate) {
		if (!terminate.isJsonPrimitive() || !terminate.getAsJsonPrimitive().isString()) {
			handler.addError(terminate, TERMINATE_FORM, ERR_TEST_VECTORS);
			return;
		}
		if (!(instantiable instanceof Network network)) {
			return;
		}

		for (String raw : terminate.getAsString().split("&&", -1)) {
			checkTerminateTerm(network, terminate, raw.trim());
		}
	}

	private void checkTerminateTerm(Network network, JsonElement terminate, String term) {
		Matcher m = TERMINATE_TERM.matcher(term);
		if (!m.matches()) {
			handler.addError(terminate, TERMINATE_FORM + "; \"" + term + "\" is not of that form",
					ERR_TEST_VECTORS);
			return;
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
			return;
		}

		Instantiable target = inst.getTask() != null ? inst.getTask() : inst.getEntity();
		if (target == null || target.eIsProxy()) {
			// An unresolved task is reported where it is referenced.
			return;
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
			String flagList = flags.isEmpty() ? ", which has none" : " (it has: " + String.join(", ", flags) + ")";
			handler.addError(terminate, "terminate: \"" + term + "\" must name a bool state variable of instance "
					+ instName + flagList, ERR_TEST_VECTORS);
		}
	}

	/** A scalar bool state variable: not a function, a parameter or an array. */
	private static boolean isBoolStateVariable(Variable variable) {
		if (!(variable.eContainer() instanceof VarDecl) || CgUtil.isFunction(variable)
				|| !variable.getDimensions().isEmpty()) {
			return false;
		}
		CgType type = ((VarDecl) variable.eContainer()).getType();
		if (type instanceof TypeDecl typeDecl) {
			return "bool".equals(typeDecl.getSpec());
		}
		// A typedef is accepted rather than refusing a flag that cannot be seen through here.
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
			// `test: true` marks a network as a test entity; anything else but a boolean is an error.
			if (!test.isJsonPrimitive() || !test.getAsJsonPrimitive().isBoolean()) {
				handler.addError(test, "test must be an object or boolean", ERR_TEST_VECTORS);
			}
			return;
		}

		JsonObject objTest = test.getAsJsonObject();

		// "terminate" is a special key for simulation termination, not a port name.
		if (objTest.has("terminate")) {
			checkTerminate(instantiable, objTest.get("terminate"));
			return;
		}

		Set<String> ports = new HashSet<>();
		// Array ports whose size is not a literal have their elements accepted by prefix: the size is only known
		// once the dimension expression is evaluated, and this check runs on the AST before that.
		Set<String> openArrayPrefixes = new HashSet<>();
		for (Variable port : CgUtil.getPorts(instantiable.getPortDecls())) {
			checkPortVectors(objTest, port, ports, openArrayPrefixes);
		}

		for (Entry<String, JsonElement> entry : objTest.entrySet()) {
			String name = entry.getKey();
			if (!ports.contains(name) && !isElementOf(openArrayPrefixes, name)) {
				handler.addError(objTest, "unknown port \"" + name + "\"");
			}
		}

		warnIfNoOutputIsChecked(instantiable, objTest);
	}

	/** Checks the vectors the test block gives for one port, and records the port names it accounts for. */
	private void checkPortVectors(JsonObject objTest, Variable port, Set<String> ports,
			Set<String> openArrayPrefixes) {
		String name = port.getName();

		// An array port carries no vectors of its own: it fans out to one port per element, so the vectors belong
		// to `W_0`..`W_N-1`.
		if (!port.getDimensions().isEmpty()) {
			checkArrayPortVectors(objTest, port, ports, openArrayPrefixes);
			return;
		}

		ports.add(name);

		if (!objTest.has(name)) {
			reportMissingVectors(objTest, port);
			return;
		}

		JsonElement values = objTest.get(name);
		if (!values.isJsonArray()) {
			handler.addError(objTest, "test values for port \"" + name + "\" must be an array",
					ERR_TEST_VECTORS);
			return;
		}
		checkFrames(objTest, name, values.getAsJsonArray(), CgUtil.isFramed(port));
		if (CgUtil.isInput(port)) {
			checkInputWidths(port, name, values.getAsJsonArray());
		}
	}

	private void checkArrayPortVectors(JsonObject objTest, Variable port, Set<String> ports,
			Set<String> openArrayPrefixes) {
		String name = port.getName();
		int size = literalSize(port);
		if (size < 0) {
			openArrayPrefixes.add(name);
			return;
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
			} else if (CgUtil.isInput(port)) {
				checkInputWidths(port, elementName, objTest.get(elementName).getAsJsonArray());
			}
		}
	}

	private void reportMissingVectors(JsonObject objTest, Variable port) {
		String name = port.getName();
		if (CgUtil.isInput(port)) {
			// The harness drives an input that has no vector with its default, every cycle, so the outputs cannot
			// match.
			handler.addWarning(objTest, "missing test values for port \"" + name
					+ "\": input \"" + name + "\" has no vector in test:, so the harness drives its default"
					+ " value on every cycle; add `" + name + ": [ ... ]` (one entry per cycle) to test:",
					WARN_TEST_MISSING_INPUT_VECTOR);
		} else {
			handler.addError(objTest, "missing test values for port \"" + name + "\"");
		}
	}

	/**
	 * Warns when the test block compares no output. Such a test verifies nothing whatever it drives, and one
	 * whose design has no output port ran Fast Sim to its cycle limit and the HDL testbench forever, with no word
	 * from the compiler. It is a warning, not an error (a test may warn); the run itself fails as "verified
	 * nothing".
	 */
	private void warnIfNoOutputIsChecked(Instantiable instantiable, JsonObject objTest) {
		List<String> outputs = new ArrayList<>();
		boolean checksAnOutput = false;
		for (Variable port : CgUtil.getPorts(instantiable.getPortDecls())) {
			String name = port.getName();
			if (name != null && !CgUtil.isInput(port)) {
				outputs.add(name);
				checksAnOutput |= listsValuesFor(objTest, port);
			}
		}
		if (checksAnOutput) {
			return;
		}

		String what = outputs.isEmpty()
				? "\"" + instantiable.getName() + "\" has no output port"
				: "no expected values for any output (" + String.join(", ", outputs) + ")";
		String fix = outputs.isEmpty()
				? "Check the design from a test network: a monitor task that asserts what the design"
						+ " does and sets a bool flag named in `terminate:`"
				: "List the values an output must produce, e.g. `" + outputs.get(0)
						+ ": [...]`, or check the design from a monitor task with `terminate:`";
		handler.addWarning(objTest, "this test checks nothing: " + what + ", so no value is ever"
				+ " compared and the run fails as \"verified nothing\" (Fast Sim: executed ZERO checks;"
				+ " the HDL testbench stops after its stimulus). " + fix);
	}

	/**
	 * Checks that a stimulus value fits its input port. The test bench drives the port's low bits, so `a: [0x1F]`
	 * on a u4 would drive 0xF: a typo becoming a different, valid-looking stimulus in Fast Sim and both HDL test
	 * benches, where `u4 n = w;` with a wider w is refused.
	 *
	 * <p>A value fits when no bit is lost: it is a W-bit pattern read as unsigned or as two's complement
	 * (-2^(W-1) .. 2^W - 1), so `0xFF` and `-1` on an i8 and `-1` on a u8 (all ones) stay accepted. Output values
	 * are not checked here: an expected value is compared in full, so a wrong one already fails the run.
	 */
	private void checkInputWidths(Variable port, String name, JsonArray values) {
		int width = widthOf == null ? -1 : widthOf.applyAsInt(port);
		if (width <= 0 || width > MAX_CHECKED_WIDTH) {
			return;
		}
		BigInteger max = BigInteger.ONE.shiftLeft(width).subtract(BigInteger.ONE);
		BigInteger min = BigInteger.ONE.shiftLeft(width - 1).negate();
		for (JsonElement value : values) {
			if (value.isJsonArray()) {
				// A frame: its values go to the same port.
				checkInputWidths(port, name, value.getAsJsonArray());
				continue;
			}
			if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
				continue;
			}
			BigInteger v;
			try {
				v = value.getAsJsonPrimitive().getAsBigInteger();
			} catch (NumberFormatException e) {
				continue;
			}
			if (v.compareTo(max) > 0 || v.compareTo(min) < 0) {
				BigInteger driven = v.mod(BigInteger.ONE.shiftLeft(width));
				String message = "test value " + show(v) + " does not fit in the " + width + "-bit input port \""
						+ name + "\": the test would drive " + show(driven) + " (its low " + width
						+ " bits). Fix the value, or widen the port";
				if (WIDE_INPUT_VALUE_BLOCKING) {
					handler.addError(value, message, ERR_TEST_VECTORS);
				} else {
					handler.addWarning(value, message);
				}
			}
		}
	}

	private static String show(BigInteger v) {
		boolean showAsHex = v.signum() >= 0 && v.compareTo(BigInteger.valueOf(9)) > 0;
		return showAsHex ? "0x" + v.toString(16).toUpperCase(Locale.ROOT) + " (" + v + ")" : v.toString();
	}

	/**
	 * True when the test block lists at least one expected value for the given output port, or for
	 * an element of it when it is an array port. An empty list checks nothing, as in TestGenerator.
	 */
	private static boolean listsValuesFor(JsonObject objTest, Variable port) {
		String name = port.getName();
		if (port.getDimensions().isEmpty()) {
			return isNonEmptyArray(objTest.get(name));
		}
		for (Entry<String, JsonElement> entry : objTest.entrySet()) {
			String key = entry.getKey();
			if (key.startsWith(name + "_") && key.substring(name.length() + 1).matches("[0-9]+")
					&& isNonEmptyArray(entry.getValue())) {
				return true;
			}
		}
		return false;
	}

	private static boolean isNonEmptyArray(JsonElement values) {
		return values != null && values.isJsonArray() && values.getAsJsonArray().size() > 0;
	}

	/**
	 * Frames in test vectors: on a `framed` port each inner list is one frame --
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
		CgExpression dim = port.getDimensions().get(0);
		if (dim instanceof ExpressionInteger integer) {
			BigInteger value = integer.getValue();
			if (value != null && value.signum() > 0) {
				return value.intValue();
			}
		}
		return -1;
	}

	/** Returns true when {@code name} is {@code <prefix>_<digits>} for one of the given array ports. */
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
