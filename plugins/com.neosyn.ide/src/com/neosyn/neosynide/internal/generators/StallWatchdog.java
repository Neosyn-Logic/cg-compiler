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
import static java.lang.Math.max;

import com.google.gson.JsonArray;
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

/** Builds the watchdog that fails a test whose checked output stops being written. */
final class StallWatchdog {

	private final DpnFactory df = DpnFactory.eINSTANCE;

	private final IrFactory ir = IrFactory.eINSTANCE;

	private final HarnessParts parts;

	StallWatchdog(HarnessParts parts) {
		this.parts = parts;
	}

	/** The cycle after which every push input vector has been presented. */
	private int inputsEnd(Instance dut, JsonObject test) {
		int end = parts.setupCycles;
		for (Port in : dut.getEntity().getInputs()) {
			JsonArray json = test.getAsJsonArray(in.getName());
			InterfaceType ii = in.getInterface();
			boolean handshake = ii != null && (ii.isSyncReady() || ii.isSyncAck());
			if (json != null && json.size() > 0 && !handshake) {
				end = max(end, parts.setupCycles + new Vectors(in, json).size());
			}
		}
		return end;
	}

	/**
	 * A checked output that stops being written leaves the checker waiting for
	 * a value that never comes: Fast Sim ran to its 10M-cycle limit and the HDL testbench for ever,
	 * saying nothing about why. This taps the output (a push port can be read by two instances)
	 * and, after {@link TestGenerator#STALL_CYCLES} cycles without a write, fails with ONE line that says how
	 * many times it was written against how many entries its vector has, and how far each input's
	 * vector went. Only for a push output: a stream output's handshake cannot be shared.
	 */
	void create(DPN dpn, Instance dut, Port output, JsonObject test) {
		InterfaceType iface = output.getInterface();
		if (iface == null || !iface.isSync() || iface.isSyncReady() || iface.isSyncAck()) {
			return;
		}
		JsonArray clocks = dpn.getProperties().getAsJsonArray(PROP_CLOCKS);
		String clock = clocks.get(clocks.size() - 1).getAsString();
		Instance watch = parts.createInstance(dpn, "watch_" + output.getName(), clock);
		Port input = df.createPort(output.getType(), output.getName(), iface, output.isFramed(),
				watch.getEntity().getInputs());
		dpn.getGraph().add(df.createConnection(new Endpoint(dut, output), new Endpoint(watch, input)));

		// the counters live in the watchdog actor; the excess-write ones only when a warning is wanted
		boolean warn = CheckerBuilder.tooManyScoped(dut, test, output);
		StallVars vars = declareStallVars((Actor) watch.getEntity(), output, warn);

		int entries = new Vectors(output, test.getAsJsonArray(output.getName())).size();
		String tail = stallTail(dut, test, entries);

		FSM fsm = parts.createFsm(watch);
		State state = fsm.getInitialState();
		parts.addSelfTransition(fsm, state, stallOnWrite(dut, test, output, input, vars, entries));
		parts.addSelfTransition(fsm, state, stallFail(output, vars, tail), false);
		parts.addSelfTransition(fsm, state, stallTick(vars));
	}

	/** The counters of a stall watchdog; the last three exist only when it also warns about excess writes. */
	private static final class StallVars {
		Var idle;
		Var writes;
		Var cycle;
		Var prev;
		Var warned;

		boolean warns() {
			return cycle != null;
		}
	}

	/** Adds the watchdog's counters to its actor, in a fixed order so the generated code is stable. */
	private StallVars declareStallVars(Actor actor, Port output, boolean warn) {
		StallVars vars = new StallVars();
		vars.idle = ir.createVar(ir.createTypeInt(32, false), "silent_cycles", true);
		vars.idle.setInitialValue(ir.createExprInt(0));
		vars.writes = ir.createVar(ir.createTypeInt(32, false), "writes", true);
		vars.writes.setInitialValue(ir.createExprInt(0));
		actor.getVariables().add(vars.idle);
		actor.getVariables().add(vars.writes);
		if (warn) {
			vars.cycle = ir.createVar(ir.createTypeInt(32, false), "cycle", true);
			vars.cycle.setInitialValue(ir.createExprInt(0));
			vars.prev = ir.createVar(output.getType(), "previous", true);
			vars.prev.setInitialValue(parts.getExpression(output.getType(), new JsonPrimitive(0)));
			vars.warned = ir.createVar(ir.createTypeInt(32, false), "warned", true);
			vars.warned.setInitialValue(ir.createExprInt(0));
			actor.getVariables().add(vars.cycle);
			actor.getVariables().add(vars.prev);
			actor.getVariables().add(vars.warned);
		}
		return vars;
	}

	/** The end of the stall message: how long the silence was and how far each input's vector went. */
	private String stallTail(Instance dut, JsonObject test, int entries) {
		StringBuilder tail = new StringBuilder(" times, then nothing for " + TestGenerator.STALL_CYCLES
				+ " cycles; its vector has " + entries
				+ " entries (outputs are matched in WRITE order, not per cycle).");
		for (Port in : dut.getEntity().getInputs()) {
			JsonArray json = test.getAsJsonArray(in.getName());
			if (json == null || json.size() == 0) {
				tail.append(" input '").append(in.getName()).append("' has no vector.");
				continue;
			}
			int n = new Vectors(in, json).size();
			InterfaceType ii = in.getInterface();
			boolean handshake = ii != null && (ii.isSyncReady() || ii.isSyncAck());
			tail.append(" input '").append(in.getName()).append("' had ").append(n).append(" vector entries");
			tail.append(handshake ? "." : "; they ran out at cycle " + (parts.setupCycles + n) + ".");
		}
		tail.append(FailureNotes.pushNotes(dut.getEntity(), test));
		return tail.toString();
	}

	/** A write: count it, and the silence starts over. */
	private Action stallOnWrite(Instance dut, JsonObject test, Port output, Port input, StallVars vars,
			int entries) {
		Action write = df.createActionNop();
		write.getInputPattern().add(input);
		if (vars.warns()) {
			write.getBody().getBlocks().add(excessWriteWarning(dut, test, output, input, vars, entries));
		}
		BlockBasic body = write.getBody().getLast();
		if (vars.warns()) {
			body.add(ir.createInstStore(vars.prev, ir.createExprVar(input)));
		}
		body.add(ir.createInstStore(vars.idle, ir.createExprInt(0)));
		body.add(ir.createInstStore(vars.writes, ir.createExprBinary(ir.createExprVar(vars.writes), OpBinary.PLUS,
				ir.createExprInt(1))));
		if (vars.warns()) {
			body.add(ir.createInstStore(vars.cycle, ir.createExprBinary(ir.createExprVar(vars.cycle), OpBinary.PLUS,
					ir.createExprInt(1))));
		}
		return write;
	}

	/** A NEW value written after the vector was checked and every input vector used: warn once. */
	private BlockIf excessWriteWarning(Instance dut, JsonObject test, Port output, Port input, StallVars vars,
			int entries) {
		BlockIf excess = ir.createBlockIf();
		excess.setJoinBlock(ir.createBlockBasic());
		Expression more = ir.createExprBinary(ir.createExprVar(vars.writes), OpBinary.GE, ir.createExprInt(entries));
		more = ir.createExprBinary(more, OpBinary.LOGIC_AND,
				ir.createExprBinary(ir.createExprVar(input), OpBinary.NE, ir.createExprVar(vars.prev)));
		more = ir.createExprBinary(more, OpBinary.LOGIC_AND, ir.createExprBinary(ir.createExprVar(vars.cycle),
				OpBinary.GT, ir.createExprInt(inputsEnd(dut, test))));
		more = ir.createExprBinary(more, OpBinary.LOGIC_AND,
				ir.createExprBinary(ir.createExprVar(vars.warned), OpBinary.EQ, ir.createExprInt(0)));
		excess.setCondition(more);
		BlockBasic then = ir.createBlockBasic();
		InstCall note = ir.createInstCall();
		note.setPrint(true);
		note.getArguments().add(ir.createExprString("warning [tooManyWrites] output '" + output.getName()
				+ "' wrote a new value ("));
		note.getArguments().add(ir.createExprVar(input));
		note.getArguments().add(ir.createExprString(") at cycle "));
		note.getArguments().add(ir.createExprVar(vars.cycle));
		note.getArguments().add(ir.createExprString(" after its vector's " + entries
				+ " entries were checked and every input vector was used; if it is free-running, add more expected"
				+ " values or put // cg-allow tooManyWrites: <reason> above its vector entry"));
		then.add(note);
		then.add(ir.createInstStore(vars.warned, ir.createExprInt(1)));
		excess.getThenBlocks().add(then);
		return excess;
	}

	/** The silence is long enough: print the stall line and fail. */
	private Action stallFail(Port output, StallVars vars, String tail) {
		Action fail = df.createActionNop();
		InstCall print = ir.createInstCall();
		print.setPrint(true);
		print.getArguments().add(ir.createExprString("[testStall] output '" + output.getName() + "' written "));
		print.getArguments().add(ir.createExprVar(vars.writes));
		print.getArguments().add(ir.createExprString(tail));
		fail.getBody().getLast().add(print);
		InstCall check = ir.createInstCall();
		check.setAssert(true);
		check.getArguments().add(ir.createExprBinary(ir.createExprVar(vars.idle), OpBinary.LT,
				ir.createExprInt(TestGenerator.STALL_CYCLES)));
		fail.getBody().getLast().add(check);
		fail.getScheduler().getLast().add(ir.createInstReturn(ir.createExprBinary(ir.createExprVar(vars.idle),
				OpBinary.GE, ir.createExprInt(TestGenerator.STALL_CYCLES))));
		return fail;
	}

	/** Otherwise one more silent cycle. */
	private Action stallTick(StallVars vars) {
		Action tick = df.createActionNop();
		if (vars.warns()) {
			tick.getBody().getLast().add(ir.createInstStore(vars.cycle, ir.createExprBinary(
					ir.createExprVar(vars.cycle), OpBinary.PLUS, ir.createExprInt(1))));
		}
		tick.getBody().getLast().add(ir.createInstStore(vars.idle, ir.createExprBinary(ir.createExprVar(vars.idle),
				OpBinary.PLUS, ir.createExprInt(1))));
		return tick;
	}
}
