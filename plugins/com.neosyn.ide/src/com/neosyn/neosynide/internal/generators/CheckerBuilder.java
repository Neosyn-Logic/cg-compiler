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
import static com.neosyn.core.IProperties.PROP_TEST;
import static com.neosyn.core.IProperties.PROP_TEST_ALLOW;
import static java.lang.Math.max;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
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
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Var;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds the checker side of a test harness: the instances that read the DUT's outputs and compare them. */
final class CheckerBuilder {

	private final DpnFactory df = DpnFactory.eINSTANCE;

	private final IrFactory ir = IrFactory.eINSTANCE;

	private final HarnessParts parts;

	CheckerBuilder(HarnessParts parts) {
		this.parts = parts;
	}

	/** Cycles the checker keeps the test alive after its last check, to see writes past the vectors. */
	static final int GRACE_CYCLES = 300;

	private void addAssert(Action action, Var port, Expression value) {
		Expression assertExpr = ir.createExprBinary(ir.createExprVar(port), OpBinary.EQ, value);
		InstCall inst = ir.createInstCall();
		inst.setAssert(true);
		inst.getArguments().add(assertExpr);
		action.getBody().getLast().add(inst);
	}

	private void addLastPrint(Action action, Port port, int vector, boolean expected) {
		InstCall inst = ir.createInstCall();
		inst.setPrint(true);
		inst.getArguments().add(ir.createExprString("port " + port.getName() + ".last [vector "
				+ vector + "] expected " + expected + " -> "));
		inst.getArguments().add(ir.createExprVar(port.getLast()));
		action.getBody().getLast().add(inst);
	}

	/**
	 * On a MISMATCH only, one more line says which inputs the harness presented at that
	 * vector index, so a stimulus problem shows at once. (Not on every check: a passing run stays
	 * as quiet as it was, and an input named `errorIn` cannot make a pass look like an error to a
	 * reader that greps for the word.)
	 */
	private void addMismatchNote(Action action, Port port, int vector, JsonPrimitive expected, String inputs) {
		if (inputs.isEmpty()) {
			return;
		}
		BlockIf mismatch = ir.createBlockIf();
		mismatch.setJoinBlock(ir.createBlockBasic());
		mismatch.setCondition(ir.createExprBinary(ir.createExprVar(port), OpBinary.NE,
				parts.getExpression(port.getType(), expected)));
		BlockBasic then = ir.createBlockBasic();
		InstCall inst = ir.createInstCall();
		inst.setPrint(true);
		inst.getArguments().add(ir.createExprString("[testMismatch] port " + port.getName() + " [vector " + vector
				+ "]: expected " + expected.getAsString() + ", got "));
		inst.getArguments().add(ir.createExprVar(port));
		inst.getArguments().add(ir.createExprString(";" + inputs));
		then.add(inst);
		mismatch.getThenBlocks().add(then);
		action.getBody().getBlocks().add(mismatch);
	}

	private void addPrint(Action action, Port port, int vector, JsonPrimitive expected) {
		// One self-contained, machine-parseable line per checked port per vector:
		//   port <name> [vector <i>] expected <exp> -> <actual>
		// so a reader (human OR an LLM self-correcting from a failed run) sees the
		// port, which vector diverged, the expected value, and the actual value the
		// design produced — the actual is appended by the runtime print of the port.
		InstCall inst = ir.createInstCall();
		inst.setPrint(true);
		inst.getArguments().add(ir.createExprString("port " + port.getName() + " [vector "
				+ vector + "] expected " + expected.getAsString() + " -> "));
		inst.getArguments().add(ir.createExprVar(port));
		action.getBody().getLast().add(inst);
	}

	/**
	 * Creates the checker instance(s) and connects the given DUT's outputs to their inputs.
	 *
	 * <p>Each output port's vector lists that port's writes, in order, so each port must
	 * advance on its OWN writes. One checker FSM whose every state read every port waited for vector
	 * i of all ports at once: a task writing {@code every} on each input and {@code odd} on odd ones
	 * lost the {@code every} values written while the checker waited for {@code odd} (push has no
	 * back-pressure) and failed a correct design. So, as {@link StimulusBuilder#createStimulus} does for inputs,
	 * two or more checked outputs get one checker each, {@code expected_<port>}, and the harness
	 * ends when every checker has seen its last vector. Outputs with no vectors are never read;
	 * they stay on the first checker, as they were on the single one.
	 *
	 * <p>Only when every value is a write EVENT: each checked output has a valid signal (push or
	 * stream) and no {@code null} in its vector. A bare output has no write to wait for, so its
	 * vector i means "beside the other outputs' vector i" (InstructionQueue checks
	 * {@code can_accept} beside each {@code instr}), and a {@code null} is a POSITION in that
	 * shared sequence (MemRequest: {@code write_data: [null, null, null, null, 9320]}). Split
	 * apart, both were sampled on the wrong cycle -- the 8088 atoms caught it. Those vectors keep
	 * the single lock-step {@code expected} checker, built exactly as before; so does a task with
	 * one checked output.
	 *
	 * @param dpn
	 *            wrapper DPN
	 * @param dut
	 *            Design Under Test
	 */
	void createExpected(DPN dpn, Instance dut) {
		JsonObject test = dut.getEntity().getProperties().getAsJsonObject(PROP_TEST);
		List<Port> checked = new ArrayList<>();
		List<Port> unchecked = new ArrayList<>();
		for (Port output : dut.getEntity().getOutputs()) {
			JsonArray json = (test != null) ? test.getAsJsonArray(output.getName()) : null;
			(json != null && json.size() > 0 ? checked : unchecked).add(output);
		}

		List<String> flags = new ArrayList<>();
		if (checked.size() < 2 || !allWriteEvents(checked, test)) {
			addFlag(flags, createChecker(dpn, dut, "expected", dut.getEntity().getOutputs(), test));
		} else {
			Set<String> taken = new HashSet<>();
			dpn.getInstances().forEach(instance -> taken.add(instance.getName()));
			for (int k = 0; k < checked.size(); k++) {
				Port output = checked.get(k);
				List<Port> ports = new ArrayList<>();
				ports.add(output);
				if (k == 0) {
					ports.addAll(unchecked);
				}
				String name = "expected_" + output.getName();
				for (int n = 1; taken.contains(name); n++) {
					name = "expected_" + output.getName() + "_" + n;
				}
				taken.add(name);
				addFlag(flags, createChecker(dpn, dut, name, ports, test));
			}
		}

		if (!flags.isEmpty() && test != null) {
			for (Port output : checked) {
				new StallWatchdog(parts).create(dpn, dut, output, test);
			}
		}

		if (flags.isEmpty() && test != null && !test.has("terminate")) {
			// a `test:` block that lists expected values for NO output checks nothing,
			// and its HDL testbench had no way to end -- iverilog and GHDL ran forever. The
			// printers end it with a failure once the stimulus is spent plus a drain; see
			// getZeroCheckCycles. Only for the vector form: a `terminate:` names its own end.
			dpn.getProperties().addProperty(TestGenerator.PROP_ZERO_CHECK_CYCLES,
					parts.maxStimulus + TestGenerator.ZERO_CHECK_DRAIN);
		}

		if (!flags.isEmpty()) {
			JsonObject terminate = new JsonObject();
			if (flags.size() == 1) {
				terminate.addProperty("terminate", flags.get(0));
			} else {
				JsonArray all = new JsonArray();
				flags.forEach(all::add);
				terminate.add("terminate", all);
			}
			dpn.getProperties().add(PROP_TEST, terminate);
		}
	}

	/** A push output the stall watchdog taps. */
	private static boolean isTappable(Port output) {
		InterfaceType iface = output.getInterface();
		return iface != null && iface.isSync() && !iface.isSyncReady() && !iface.isSyncAck();
	}

	/**
	 * The too-many-writes warning applies to a push output of a task with at least one
	 * input that has a test vector, unless a {@code // cg-allow tooManyWrites} silences it.
	 */
	static boolean tooManyScoped(Instance dut, JsonObject test, Port output) {
		if (test == null || !isTappable(output) || test.getAsJsonArray(output.getName()) == null) {
			return false;
		}
		JsonArray allow = dut.getEntity().getProperties().getAsJsonArray(PROP_TEST_ALLOW);
		if (allow != null) {
			for (JsonElement e : allow) {
				if (e.getAsString().equals(output.getName())) {
					return false;
				}
			}
		}
		for (Port in : dut.getEntity().getInputs()) {
			JsonArray json = test.getAsJsonArray(in.getName());
			if (json != null && json.size() > 0) {
				return true;
			}
		}
		return false;
	}

	/** True when each port's vector lists write events only: a valid signal, no null entry. */
	private static boolean allWriteEvents(List<Port> ports, JsonObject test) {
		for (Port port : ports) {
			if (port.getInterface() == null || !port.getInterface().isSync()) {
				return false;
			}
			for (JsonElement value : test.getAsJsonArray(port.getName())) {
				if (value.isJsonNull() || value.isJsonArray() && hasNull(value.getAsJsonArray())) {
					return false;
				}
			}
		}
		return true;
	}

	private static boolean hasNull(JsonArray frame) {
		for (JsonElement value : frame) {
			if (value.isJsonNull()) {
				return true;
			}
		}
		return false;
	}

	private static void addFlag(List<String> flags, String flag) {
		if (flag != null) {
			flags.add(flag);
		}
	}

	/**
	 * Creates one checker instance reading the given DUT outputs, with an FSM that checks their
	 * vectors in lock-step: state i reads vector i of every port that has one.
	 *
	 * @return the checker's done flag as an {@code <instance>.<variable>} path, or null when it
	 *         checks nothing
	 */
	private String createChecker(DPN dpn, Instance dut, String instanceName, List<Port> outputs,
			JsonObject test) {
		JsonArray clocks = dpn.getProperties().getAsJsonArray(PROP_CLOCKS);
		String clock = clocks.get(clocks.size() - 1).getAsString();
		Instance expected = parts.createInstance(dpn, instanceName, clock);

		Map<Port, Vectors> ports = new HashMap<>();
		int numValues = tapOutputs(dpn, dut, expected, outputs, test, ports);
		if (numValues == 0) {
			expected.getEntity().getProperties().addProperty(PROP_EMPTY, true);
		}

		FSM fsm = parts.createFsm(expected);
		State state = addLatencyCycles(fsm, dut);

		Var allChecked = numValues > 0 ? declareAllChecked((Actor) expected.getEntity()) : null;

		boolean grace = false;
		for (Port output : outputs) {
			grace |= tooManyScoped(dut, test, output);
		}
		for (int i = 0; i < numValues; i++) {
			Action action = checkAction(dut, test, expected, ports, i);
			boolean lastValue = i == numValues - 1 && allChecked != null;
			if (lastValue && !grace) {
				action.getBody().getLast().add(ir.createInstStore(allChecked, ir.createExprBool(true)));
			}
			state = parts.addTransition(fsm, state, action);
			if (lastValue && grace) {
				addGraceWait(fsm, state, expected);
				state = parts.addTransition(fsm, state, finishAction(allChecked));
			}
		}

		ensureOneAction((Actor) expected.getEntity());
		return allChecked == null ? null : expected.getName() + "." + allChecked.getName();
	}

	/**
	 * Connects each checked DUT output to the checker and collects the vectors of the ones that
	 * have one.
	 *
	 * @return the length of the longest vector
	 */
	private int tapOutputs(DPN dpn, Instance dut, Instance expected, List<Port> outputs, JsonObject test,
			Map<Port, Vectors> ports) {
		int numValues = 0;
		for (Port output : outputs) {
			// Read the DUT output with the SAME interface it declares. A sync-ready output keeps its
			// valid/ready handshake so the checker WAITS for each emitted value instead of sampling a
			// fixed cycle: the DUT may emit at an irregular rate (e.g. a reduction that emits once per
			// group), where a fixed-cycle read would sample a held, stale value.
			InterfaceType iface = output.getInterface();
			Port input = df.createPort(output.getType(), output.getName(), iface, output.isFramed(),
					expected.getEntity().getInputs());
			dpn.getGraph().add(df.createConnection(new Endpoint(dut, output), new Endpoint(expected, input)));

			if (test != null) {
				JsonArray json = test.getAsJsonArray(input.getName());
				if (json != null) {
					Vectors values = new Vectors(input, json);
					numValues = max(numValues, values.size());
					ports.put(input, values);
				}
			}
		}
		return numValues;
	}

	/**
	 * Adds an empty skip transition to account for the 1-cycle latency of synchronous entities,
	 * then the cycles the task spends in setup(), where it writes nothing. Skipped for network
	 * DUTs with stream ports: the valid/ready handshake already synchronises, so the checker
	 * waits for valid output data without a fixed skip cycle.
	 *
	 * @return the state the first check starts from
	 */
	private State addLatencyCycles(FSM fsm, Instance dut) {
		State state = fsm.getInitialState();
		if (!parts.dutHasStreamPorts && dut.getEntity().getProperties().getAsJsonArray(PROP_CLOCKS).size() > 0) {
			state = parts.addTransition(fsm, state, df.createActionNop());
			for (int w = 0; w < parts.setupCycles; w++) {
				state = parts.addTransition(fsm, state, df.createActionNop());
			}
		}
		return state;
	}

	/**
	 * Declares the flag the checker sets when it checks its LAST vector, and the synthetic network
	 * terminates on it. Without it a testbench generated from a task's {@code test:} vectors
	 * checked every vector and then ran the clock until the harness timed out, so iverilog could
	 * never report a pass. The name must not be one of the checker's ports, which are named after
	 * the DUT's outputs.
	 */
	private Var declareAllChecked(Actor checker) {
		Set<String> taken = new HashSet<>();
		for (Port input : checker.getInputs()) {
			taken.add(input.getName());
		}
		String name = "all_checked";
		for (int n = 1; taken.contains(name); n++) {
			name = "all_checked_" + n;
		}
		Var allChecked = ir.createVar(ir.createTypeBool(), name, true);
		allChecked.setInitialValue(ir.createExprBool(false));
		checker.getVariables().add(allChecked);
		return allChecked;
	}

	/** The action that checks entry {@code i} of every vector that has one. */
	private Action checkAction(Instance dut, JsonObject test, Instance expected, Map<Port, Vectors> ports, int i) {
		Action action = df.createActionNop();
		for (Port input : expected.getEntity().getInputs()) {
			Vectors values = ports.get(input);
			if (values != null && i < values.size() && !values.values.get(i).isJsonNull()) {
				action.getInputPattern().add(input);

				JsonPrimitive primitive = values.values.get(i).getAsJsonPrimitive();
				Expression value = parts.getExpression(input.getType(), primitive);
				addPrint(action, input, i, primitive);
				addMismatchNote(action, input, i, primitive, FailureNotes.inputsAt(dut, test, i));
				addAssert(action, input, value);
				if (values.lasts != null) {
					// the frame boundary is checked with its value
					boolean last = values.lasts.get(i);
					addLastPrint(action, input, i, last);
					addAssert(action, input.getLast(), ir.createExprBool(last));
				}
			}
		}
		return action;
	}

	/** Stays alive GRACE_CYCLES more, so the watchers can see writes past the vectors. */
	private void addGraceWait(FSM fsm, State state, Instance expected) {
		Var waited = ir.createVar(ir.createTypeInt(32, false), "grace_cycles", true);
		waited.setInitialValue(ir.createExprInt(0));
		((Actor) expected.getEntity()).getVariables().add(waited);
		Action wait = df.createActionNop();
		wait.getBody().getLast().add(ir.createInstStore(waited, ir.createExprBinary(
				ir.createExprVar(waited), OpBinary.PLUS, ir.createExprInt(1))));
		wait.getScheduler().getLast().add(ir.createInstReturn(ir.createExprBinary(
				ir.createExprVar(waited), OpBinary.LT, ir.createExprInt(GRACE_CYCLES))));
		parts.addSelfTransition(fsm, state, wait, false);
	}

	private Action finishAction(Var allChecked) {
		Action end = df.createActionNop();
		end.getBody().getLast().add(ir.createInstStore(allChecked, ir.createExprBool(true)));
		return end;
	}

	/**
	 * Guarantees at least one action on the synthetic checker. With a stream output the skip cycle
	 * is suppressed (the handshake provides timing), and a test block with no values for it adds
	 * nothing, which would leave zero actions and crash the external actor compiler and the HDL
	 * printers. Mirrors the empty-stimulus path: one "always true" no-op action.
	 */
	private void ensureOneAction(Actor actor) {
		if (actor.getActions().isEmpty()) {
			Action action = df.createActionNop();
			action.getScheduler().getLast().add(ir.createInstReturn(ir.createExprBool(true)));
			actor.getActions().add(action);
			action.getBody().setName("action_main");
			action.getCombinational().setName("comb_main");
			action.getScheduler().setName("isSchedulable_main");
		}
	}
}
