/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators;

import static com.neosyn.core.IProperties.DEFAULT_CLOCK;
import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static com.neosyn.core.IProperties.PROP_NAME;
import static com.neosyn.core.IProperties.PROP_RESETS;
import static com.neosyn.core.IProperties.PROP_SYNTHETIC;
import static com.neosyn.core.IProperties.PROP_TEST;
import static com.neosyn.models.ir.util.IrUtil.array;
import static com.neosyn.models.ir.util.IrUtil.obj;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.xtext.xbase.lib.StringExtensions;

/**
 * Builds the simulation harness for a test network: it synthesises the stimulus and
 * expected-output actors that drive and check the design under test (marked
 * {@code PROP_SYNTHETIC + PROP_EMPTY}, later compiled by {@code ExternalActorCompiler} for
 * Fast Sim and by the testbench printers for HDL) from the network's {@code test} property.
 */
public class TestGenerator {

	/**
	 * The DPN factory.
	 */
	private final DpnFactory df = DpnFactory.eINSTANCE;

	/** Cycles of silence on a checked push output after which the stall watchdog fails. */
	static final int STALL_CYCLES = 100_000;

	/**
	 * Wraps the given entity in a network with two instances "stimulus" and "expected". The "stimulus"
	 * instance writes stimulus to <code>entity</code>, and the "expected" instance reads results from
	 * <code>entity</code> and asserts they match expected values.
	 *
	 * <p>The network returned has the same name as the entity.
	 */
	public DPN createDpn(Entity entity) {
		DPN dpn = df.createDPN();
		dpn.init();
		dpn.setFileName(entity.getFileName());
		dpn.setName(entity.getName());

		// just to get access to resource set
		entity.eResource().getContents().add(dpn);

		// add dut instance
		String name = StringExtensions.toFirstLower(entity.getSimpleName());
		Instance dut = df.createInstance(name, entity);
		dpn.add(dut);

		setProperties(dut, entity);
		setProperties(dpn, entity);

		// here we go!
		HarnessParts parts = new HarnessParts(hasStreamPorts(entity), countSetupCycles(entity));
		new StimulusBuilder(parts).createStimulus(dpn, dut);
		new CheckerBuilder(parts).createExpected(dpn, dut);

		return dpn;
	}

	/**
	 * Set on the harness of a {@code test:} block that checks NO output: the number of
	 * clock cycles after reset at which its HDL testbench stops with a "verified nothing" failure.
	 */
	public static final String PROP_ZERO_CHECK_CYCLES = "zero_check_cycles";

	/**
	 * The drain after the last stimulus value, in cycles. A task DUT answers one cycle after its
	 * input and a pipelined network a few cycles later, so 100 lets any realistic design show its
	 * whole response to the stimulus in the waveform and its prints, and still ends the run after
	 * about a microsecond of simulated time. Nothing is checked in it either way.
	 */
	static final int ZERO_CHECK_DRAIN = 100;

	/**
	 * The cycle at which the testbench of a harness that checks no output gives up,
	 * or -1 for any other entity.
	 */
	public static int getZeroCheckCycles(JsonObject properties) {
		if (properties == null || !properties.has(PROP_ZERO_CHECK_CYCLES)) {
			return -1;
		}
		return properties.get(PROP_ZERO_CHECK_CYCLES).getAsInt();
	}

	private boolean hasStreamPorts(Entity entity) {
		for (Port port : entity.getInputs()) {
			if (port.getInterface() != null && port.getInterface().isSyncReady()) {
				return true;
			}
		}
		for (Port port : entity.getOutputs()) {
			if (port.getInterface() != null && port.getInterface().isSyncReady()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The {@code terminate:} flags of an entity's {@code test} property, each an
	 * {@code <instance>.<variable>} path; the run ends when ALL of them are true. A user writes
	 * them as one string, joined by {@code &&},
	 * {@code "a.finished && b.finished"}; EntityPropertiesChecker refuses any other form. The
	 * harness this class builds for a task with two or more checked outputs carries an ARRAY,
	 * one flag per checker. Empty when there is none.
	 */
	public static List<String> getTerminatePaths(JsonObject properties) {
		List<String> paths = new ArrayList<>();
		if (properties == null || !properties.has(PROP_TEST) || !properties.get(PROP_TEST).isJsonObject()) {
			return paths;
		}
		JsonElement terminate = properties.getAsJsonObject(PROP_TEST).get("terminate");
		if (terminate == null || terminate.isJsonNull()) {
			return paths;
		}
		if (terminate.isJsonArray()) {
			terminate.getAsJsonArray().forEach(path -> paths.add(path.getAsString()));
		} else {
			for (String path : terminate.getAsString().split("&&")) {
				paths.add(path.trim());
			}
		}
		paths.removeIf(String::isEmpty);
		return paths;
	}

	/** Actor property set by the cycle scheduler (CycleScheduler.PROP_LOOP_STATE). */
	private static final String PROP_LOOP_STATE = "setup_loop_state";

	/**
	 * The number of cycles a task spends in {@code setup()} before its {@code loop()}
	 * first runs: the length of the single path of transitions from the FSM's initial state to the
	 * state the scheduler recorded as the start of loop(). 0 for a task without setup(), and also
	 * where the count cannot be known or the author's vectors already account for it: a setup that
	 * branches or loops (its length depends on data), or one that reads or writes a port itself.
	 */
	static int countSetupCycles(Entity entity) {
		if (!(entity instanceof Actor) || ((Actor) entity).getFsm() == null
				|| entity.getProperties() == null
				|| !entity.getProperties().has(PROP_LOOP_STATE)) {
			return 0;
		}
		int index = entity.getProperties().get(PROP_LOOP_STATE).getAsInt();
		List<State> states = ((Actor) entity).getFsm().getStates();
		if (index < 0 || index >= states.size()) {
			return 0;
		}
		State target = states.get(index);
		int n = 0;
		State state = ((Actor) entity).getFsm().getInitialState();
		while (state != null && state != target) {
			if (state.getOutgoing().size() != 1 || n > 1000) {
				return 0;
			}
			Transition transition = (Transition) state.getOutgoing().get(0);
			Action action = transition.getAction();
			if (action != null && (!action.getInputPattern().isEmpty() || !action.getPeekPattern().isEmpty()
					|| !action.getOutputPattern().isEmpty())) {
				return 0;
			}
			n++;
			state = transition.getTarget();
		}
		return state == null ? 0 : n;
	}

	private void setProperties(DPN dpn, Entity entity) {
		JsonObject properties = new JsonObject();
		properties.add(PROP_SYNTHETIC, new JsonPrimitive(true));

		JsonArray clocks = new JsonArray();
		JsonArray clocksDeclared = entity.getProperties().getAsJsonArray(PROP_CLOCKS);
		if (clocksDeclared.size() > 0) {
			for (JsonElement clock : clocksDeclared) {
				clocks.add(clock);
			}
		} else {
			// DPN must always have a clock (even though DUT may not)
			clocks.add(DEFAULT_CLOCK);
		}
		properties.add(PROP_CLOCKS, clocks);

		// note: order of resets is important, stimulus needs to be reset first
		JsonArray resets = array(obj("name", "reset_stimulus"), obj("name", "reset_n"));
		properties.add(PROP_RESETS, resets);

		dpn.setProperties(properties);
	}

	private void setProperties(Instance dut, Entity entity) {
		JsonObject clocks = new JsonObject();
		JsonObject resetAssoc = new JsonObject();

		JsonArray clocksDeclared = entity.getProperties().getAsJsonArray(PROP_CLOCKS);
		if (clocksDeclared.size() > 0) {
			// if DUT has clocks
			for (JsonElement clock : clocksDeclared) {
				String clockName = clock.getAsString();
				clocks.add(clockName, new JsonPrimitive(clockName));
			}

			JsonArray resets = entity.getProperties().getAsJsonArray(PROP_RESETS);
			for (JsonElement reset : resets) {
				String resetName = reset.getAsJsonObject().getAsJsonPrimitive(PROP_NAME).getAsString();
				resetAssoc.add(resetName, new JsonPrimitive(resetName));
			}
		}

		dut.setProperties(obj(PROP_CLOCKS, clocks, PROP_RESETS, resetAssoc));
	}

}
