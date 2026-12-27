/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators;

import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static com.neosyn.core.IProperties.PROP_EMPTY;
import static com.neosyn.core.IProperties.PROP_RESETS;
import static com.neosyn.core.IProperties.PROP_TEST;
import static com.neosyn.models.ir.util.IrUtil.obj;
import static java.lang.Math.max;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Var;

/** Builds the stimulus side of a test harness: one instance per input of the DUT, each driving its vector. */
final class StimulusBuilder {

	private final DpnFactory df = DpnFactory.eINSTANCE;

	private final IrFactory ir = IrFactory.eINSTANCE;

	private final HarnessParts parts;

	StimulusBuilder(HarnessParts parts) {
		this.parts = parts;
	}

	/**
	 * Creates a "stimulus" instance and connect its outputs to the given DUT's inputs.
	 * 
	 * @param dpn
	 *            wrapper DPN
	 * @param dut
	 *            Design Under Test
	 */
	void createStimulus(DPN dpn, Instance dut) {
		JsonArray clocks = dpn.getProperties().getAsJsonArray(PROP_CLOCKS);
		String clock = clocks.get(0).getAsString();
		JsonObject test = dut.getEntity().getProperties().getAsJsonObject(PROP_TEST);

		// ONE stimulus instance PER input port, each with its OWN FSM — rather than a
		// single lockstep FSM whose every state writes every port. Per-port so inputs
		// consumed at DIFFERENT rates advance INDEPENDENTLY: a stream read once per
		// group (`if (cnt == 0) bias.read()`) is presented exactly when the DUT takes
		// it, paced by that port's ready. The lockstep stimulus advanced all ports
		// together, so it presented a slow-rate input on the wrong cycle and the DUT
		// dropped it (a conditional-read reduction then read a stale value). For inputs
		// read every cycle — the common case — each per-port FSM still advances every
		// cycle, so the behaviour (and timing) is unchanged.
		for (Port input : dut.getEntity().getInputs()) {
			// Drive the stimulus output with the SAME interface the DUT input
			// declares. A sync-ready input keeps its ready handshake so the per-port
			// stimulus is PACED by the DUT actually taking each value — required for a
			// CONDITIONAL read (a value read once per group must be presented on the
			// cycle the DUT reads it, not every cycle). (Previously sync-ready/ack task
			// inputs were downgraded to push here, which drives every cycle regardless
			// of ready and so mis-paced conditional reads; for an every-cycle read the
			// two are equivalent because ready is asserted every cycle.)
			InterfaceType iface = input.getInterface();

			Instance stimulus = parts.createInstance(dpn, "stimulus_" + input.getName(), clock);
			// associate this stimulus's reset with the shared reset_stimulus
			stimulus.getProperties().add(PROP_RESETS, obj("reset_n", "reset_stimulus"));

			Port output = df.createPort(input.getType(), input.getName(), iface, input.isFramed(),
					stimulus.getEntity().getOutputs());
			dpn.getGraph().add(df.createConnection(
					new Endpoint(stimulus, output), new Endpoint(dut, input)));

			JsonArray json = (test != null) ? test.getAsJsonArray(input.getName()) : null;
			if (json == null || json.size() == 0) {
				makeEmptyStimulus(stimulus);
				continue;
			}
			Vectors values = new Vectors(input, json);
			parts.maxStimulus = max(parts.maxStimulus, values.size());

			FSM fsm = parts.createFsm(stimulus);
			State source = fsm.getInitialState();
			// a task that has a setup() spends its first cycles there and reads nothing,
			// so a push input would lose the values driven meanwhile. Idle until its loop() starts.
			// A handshaking (sync) input needs no delay: its value is held until the task takes it.
			boolean handshake = iface != null && (iface.isSyncReady() || iface.isSyncAck());
			for (int w = 0; !handshake && w < parts.setupCycles; w++) {
				source = parts.addTransition(fsm, source, df.createActionNop());
			}
			for (int i = 0; i < values.size(); i++) {
				Action action = df.createActionNop();
				BlockBasic block = action.getBody().getLast();

				// A null vector entry drives nothing this step (the FSM still advances).
				if (!values.values.get(i).isJsonNull()) {
					action.getOutputPattern().add(output);
					Expression value = parts.getExpression(output.getType(), values.values.get(i).getAsJsonPrimitive());
					block.add(ir.createInstStore(0, output, value));
					storeSignals(block, output, values, i);
				}

				source = parts.addTransition(fsm, source, action);
			}

			// Keep driving the LAST value, with valid asserted, instead of going quiet.
			//
			// The terminal state was empty, and `valid` is defaulted low every cycle, so
			// the stimulus stopped dead after N vectors. A PIPELINED dut cannot drain in
			// that time: in a two-stage network the first stage's output is registered, so
			// it reaches the second stage a cycle after the inputs that produced it -- by
			// which time the other stimulus has dropped its valid and the second stage
			// never fires for the last datum. The result was a network that checked N-1 of
			// N vectors (all of them CORRECT) and then hung forever, because `expected`
			// was still waiting for a value that could no longer arrive.
			//
			// Restricted to a DPN dut on purpose. A task dut has a single cycle of latency,
			// which the skip cycle in createExpected already covers, and every task fixture
			// passes today; holding there would drive extra values that nothing checks and
			// could change any fixture that counts its inputs.
			int end = values.size() - 1;
			if (dut.getEntity() instanceof DPN && !values.values.get(end).isJsonNull()) {
				Action hold = df.createActionNop();
				BlockBasic holdBlock = hold.getBody().getLast();
				hold.getOutputPattern().add(output);
				Expression last = parts.getExpression(output.getType(),
						values.values.get(end).getAsJsonPrimitive());
				holdBlock.add(ir.createInstStore(0, output, last));
				storeSignals(holdBlock, output, values, end);
				parts.addSelfTransition(fsm, source, hold);
			}
		}
	}

	/**
	 * Raises the handshake signals of a stimulus output for vector {@code i}; on a framed port
	 * {@code last} is not a handshake but the vector's frame boundary.
	 */
	private void storeSignals(BlockBasic block, Port output, Vectors values, int i) {
		for (Var signal : output.getAdditionalOutputs()) {
			boolean high = signal != output.getLast() || values.lasts.get(i);
			block.add(ir.createInstStore(0, signal, ir.createExprBool(high)));
		}
	}

	/** Marks a stimulus instance as having no test values and gives it a single no-op action. */
	private void makeEmptyStimulus(Instance stimulus) {
		stimulus.getEntity().getProperties().addProperty(PROP_EMPTY, true);

		Action action = df.createActionNop();
		action.getScheduler().getLast().add(ir.createInstReturn(ir.createExprBool(true)));

		Actor actor = (Actor) stimulus.getEntity();
		actor.getActions().add(action);
		action.getBody().setName("action_main");
		action.getCombinational().setName("comb_main");
		action.getScheduler().setName("isSchedulable_main");
	}
}
