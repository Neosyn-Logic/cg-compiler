/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.CgConstants.PROP_READ;

import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.scheduler.ScheduleFindings;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/**
 * A port written at several places of
 * one pass of {@code loop()} can only take one value per cycle, so the scheduler starts a new cycle
 * at each further write: the pass now takes several cycles on that path. A {@code push} input has no
 * ready -- its sender never waits -- so if the scheduled loop reads it in only some of its states,
 * a value sent while the task is in another state is gone, silently, in the simulator and the HDL
 * alike (StreetTwo: 1 of 4 events counted).
 *
 * <p>Checked on the scheduled FSM, where one state is one cycle, and only when the extra states
 * come from such a write (recorded by Schedule.write): a task that waits with {@code idle()} or
 * {@code fence;} chose its timing and is not flagged. The message carries the fix a model or a
 * human can apply directly: decide in a local, write the port once.
 */
public final class PushInputMissedCheck {

	/** The diagnostic code the editor's quick fix is keyed on. */
	public static final String CODE = "T227";

	private PushInputMissedCheck() {
	}

	/** One warning per (push input, written port), as {@code file:line: message}. */
	public static List<String> missedPushInputs(Actor actor, Map<Transition, Set<Port>> guardedReads) {
		List<String> texts = new ArrayList<>();
		for (IrFinding f : findings(actor, guardedReads)) {
			texts.add(f.text);
		}
		return texts;
	}

	/**
	 * The same warnings, each with its quick fix ({@link PushWriteOnceFix}) when one is offered.
	 *
	 * @param guardedReads
	 *            {@link #guardedReads(Actor)}, taken right after scheduling
	 */
	public static List<IrFinding> findings(Actor actor, Map<Transition, Set<Port>> guardedReads) {
		List<IrFinding> warnings = new ArrayList<>();
		Set<ScheduleFindings.WriteSplit> splits = ScheduleFindings.writeSplits(actor);
		FSM fsm = actor.getFsm();
		if (splits.isEmpty() || fsm == null || fsm.getStates().size() < 2) {
			return warnings;
		}

		// Which push inputs each state reads, so a port read in only some states stands out.
		Map<State, Set<Port>> readIn = new LinkedHashMap<>();
		for (State state : fsm.getStates()) {
			readIn.put(state, new HashSet<>());
		}
		for (Transition t : fsm.getTransitions()) {
			Set<Port> ports = readIn.get(t.getSource());
			if (t.getAction() == null || ports == null) {
				continue;
			}
			addReads(ports, t, guardedReads);
		}

		// One write per output is enough to name the quick fix.
		Map<String, StatementWrite> splitPorts = alternativeWrites(splits);

		// A push input read in some states but not all loses the values sent in the others.
		String file = actor.getFileName() == null ? "?" : actor.getFileName().replaceAll(".*[/\\\\]", "");
		int states = fsm.getStates().size();
		for (Port in : actor.getInputs()) {
			if (in.getInterface() != InterfaceType.SYNC) {
				continue;
			}
			int reading = countStatesReading(in, readIn);
			if (reading == 0 || reading == states) {
				continue;
			}
			for (Map.Entry<String, StatementWrite> e : splitPorts.entrySet()) {
				warnings.add(missedWarning(file, in, e.getKey(), e.getValue(), reading, states));
			}
		}
		return warnings;
	}

	/**
	 * Adds the ports the transition's action reads, in a pattern or under the port's own {@code available()}
	 * (which is in no pattern), to {@code ports}.
	 */
	private static void addReads(Set<Port> ports, Transition t, Map<Transition, Set<Port>> guardedReads) {
		Action a = t.getAction();
		if (a != null && a.getInputPattern() != null) {
			ports.addAll(a.getInputPattern().getPorts());
		}
		if (a != null && a.getPeekPattern() != null) {
			ports.addAll(a.getPeekPattern().getPorts());
		}
		ports.addAll(guardedReads.getOrDefault(t, Collections.emptySet()));
	}

	/** Returns in how many states {@code in} is read. */
	private static int countStatesReading(Port in, Map<State, Set<Port>> readIn) {
		int reading = 0;
		for (Set<Port> ports : readIn.values()) {
			if (ports.contains(in)) {
				reading++;
			}
		}
		return reading;
	}

	/**
	 * Returns, per output port, its first write that sits in separate {@code if}s. A serializer
	 * ({@code dout.write(a); dout.write(b);}, or writes in a for/while) MEANS its cycles, as in the ARP, AES, SHA
	 * and PHY cores; this check is for writes in separate {@code if}s that the author meant as alternatives.
	 */
	private static Map<String, StatementWrite> alternativeWrites(Set<ScheduleFindings.WriteSplit> splits) {
		Map<String, StatementWrite> splitPorts = new LinkedHashMap<>();
		for (ScheduleFindings.WriteSplit s : splits) {
			if (!splitPorts.containsKey(s.port.getName()) && inSeparateIfs(s.write)) {
				splitPorts.put(s.port.getName(), s.write);
			}
		}
		return splitPorts;
	}

	/** Builds the warning for push input {@code in}, which the write of {@code out} spreads over several cycles. */
	private static IrFinding missedWarning(String file, Port in, String out, StatementWrite write, int reading,
			int states) {
		Set<Integer> lines = writeLines(write);
		int first = lines.isEmpty() ? line(write) : lines.iterator().next();
		return new IrFinding(file + ":" + first + ": push input `" + in.getName() + "` can be missed: `" + out
				+ "` is written at " + lines.size() + " places in one pass of loop() (lines "
				+ join(lines) + "), so the pass takes up to " + states + " cycles and `" + in.getName()
				+ "` is read in only " + reading + " of them -- a value sent in another cycle is lost"
				+ " (a push sender never waits). If at most one of these writes happens per pass,"
				+ " decide in a local and write once at the end: `bool send = false; ... send = true;"
				+ " ... if (send) { " + out + ".write(v); }` -- or make `" + in.getName()
				+ "` a stream input, so its sender waits.", CODE, PushWriteOnceFix.compute(write));
	}

	/** Actor property: push input name -> the one-line note of {@link #note}, for the test harness. */
	public static final String PROP_PUSH_READS = "push_loop_reads";

	/** The diagnostic code of the "push input read in only some cycles" warning. */
	public static final String CODE_TEST = IssueCodes.WARN_PUSH_INPUT_NOT_READ_EVERY_CYCLE;

	/**
	 * The ONE line of text, shared by the editor warning and the test harness's
	 * failure lines (Fast Sim, Verilog, VHDL print the same).
	 */
	public static String note(String port, int reading, int total) {
		return "input '" + port + "' is a push input the task reads in only " + reading + " of " + total
				+ " cycles of its loop: entries driven in the other cycles are never read (a push sender never waits),"
				+ " so later outputs are shifted or missing. Use 'in stream' (it has a ready) or give the task a"
				+ " state that reads '" + port + "' every cycle.";
	}

	/**
	 * Per push input, {reading, total}: how many of the states of one pass of loop() (setup()'s
	 * states left out) read it. Only where it is read in some of them and not all.
	 */
	public static Map<Port, int[]> loopReads(Actor actor, Map<Transition, Set<Port>> guardedReads) {
		Map<Port, int[]> result = new LinkedHashMap<>();
		FSM fsm = actor.getFsm();
		if (fsm == null || fsm.getStates().size() < 2) {
			return result;
		}

		// Only the states of loop() count, not those of setup().
		Set<State> loop = reachableFrom(loopStart(actor, fsm));
		if (loop.size() < 2) {
			return result;
		}

		// Which push inputs each loop state reads.
		Map<State, Set<Port>> readIn = new LinkedHashMap<>();
		for (State st : loop) {
			readIn.put(st, new HashSet<>());
		}
		for (Transition t : fsm.getTransitions()) {
			Set<Port> ports = readIn.get(t.getSource());
			if (ports != null) {
				addReads(ports, t, guardedReads);
			}
		}

		// A push input read in some loop states but not all is the one at risk.
		for (Port in : actor.getInputs()) {
			if (in.getInterface() != InterfaceType.SYNC) {
				continue;
			}
			int reading = countStatesReading(in, readIn);
			if (reading > 0 && reading < loop.size()) {
				result.put(in, new int[] { reading, loop.size() });
			}
		}
		return result;
	}

	/** Returns the state where loop() starts: the initial state, or the one recorded after setup(). */
	private static State loopStart(Actor actor, FSM fsm) {
		State start = fsm.getInitialState();
		if (actor.getProperties() != null && actor.getProperties().has("setup_loop_state")) {
			int i = actor.getProperties().get("setup_loop_state").getAsInt();
			if (i >= 0 && i < fsm.getStates().size()) {
				start = fsm.getStates().get(i);
			}
		}
		return start;
	}

	/** Returns every state reachable from {@code start}, in visiting order. */
	private static Set<State> reachableFrom(State start) {
		Set<State> reached = new LinkedHashSet<>();
		Deque<State> todo = new ArrayDeque<>();
		todo.add(start);
		while (!todo.isEmpty()) {
			State st = todo.poll();
			if (st == null || !reached.add(st)) {
				continue;
			}
			for (Object o : st.getOutgoing()) {
				todo.add(((Transition) o).getTarget());
			}
		}
		return reached;
	}

	/**
	 * A push input with a {@code test:} vector that the task reads in only
	 * some cycles of its loop. The harness drives it every cycle, so the other entries are lost.
	 * Skipped where the split-write warning already warned about the same input, and where the vector has a null entry
	 * (the author paced the stimulus by hand).
	 */
	public static List<IrFinding> testFindings(Actor actor, Map<Port, int[]> reads, List<IrFinding> t227,
			java.util.function.Function<String, Integer> lineOf) {
		List<IrFinding> out = new ArrayList<>();
		com.google.gson.JsonObject props = actor.getProperties();
		if (props == null || !props.has("test") || !props.get("test").isJsonObject()) {
			return out;
		}
		com.google.gson.JsonObject test = props.getAsJsonObject("test");
		String file = actor.getFileName() == null ? "?" : actor.getFileName().replaceAll(".*[/\\\\]", "");
		for (Map.Entry<Port, int[]> e : reads.entrySet()) {
			String name = e.getKey().getName();
			com.google.gson.JsonElement v = test.get(name);
			if (v == null || !v.isJsonArray() || v.getAsJsonArray().size() == 0) {
				continue;
			}
			boolean hasNull = false;
			for (com.google.gson.JsonElement x : v.getAsJsonArray()) {
				hasNull |= x.isJsonNull();
			}
			boolean dup = false;
			for (IrFinding f : t227) {
				dup |= f.text.contains("push input `" + name + "` can be missed");
			}
			if (hasNull || dup) {
				continue;
			}
			out.add(new IrFinding(file + ":" + lineOf.apply(name) + ": " + note(name, e.getValue()[0], e.getValue()[1]),
					CODE_TEST, null));
		}
		return out;
	}

	/**
	 * Per transition, the push inputs it reads under their own {@code available()}
	 * -- a {@code P.read()} among the statements of its cycle. Such a read is in no pattern
	 * ({@code Schedule.read}), so the patterns alone say no state reads {@code P}. Must be taken
	 * right after scheduling: the transitions' bodies are what ActorTransformer turns into the
	 * actions' code, and they are empty after it.
	 */
	public static Map<Transition, Set<Port>> guardedReads(Actor actor) {
		Map<Transition, Set<Port>> byTransition = new HashMap<>();
		Map<Variable, Port> guarded = ScheduleFindings.guardedReads(actor);
		FSM fsm = actor.getFsm();
		if (guarded.isEmpty() || fsm == null) {
			return byTransition;
		}
		for (Transition t : fsm.getTransitions()) {
			Set<Port> ports = new HashSet<>();
			for (EObject statement : t.getBody()) {
				Iterator<EObject> it = EcoreUtil2.eAll(statement);
				while (it.hasNext()) {
					EObject o = it.next();
					if (o instanceof ExpressionVariable && PROP_READ.equals(((ExpressionVariable) o).getPropertyName())
							&& ((ExpressionVariable) o).getSource() != null) {
						Port port = guarded.get(((ExpressionVariable) o).getSource().getVariable());
						if (port != null) {
							ports.add(port);
						}
					}
				}
			}
			if (!ports.isEmpty()) {
				byTransition.put(t, ports);
			}
		}
		return byTransition;
	}

	/** The lines of every write in the same task to the port {@code write} writes. */
	private static Set<Integer> writeLines(StatementWrite write) {
		Set<Integer> lines = new TreeSet<>();
		Task task = EcoreUtil2.getContainerOfType(write, Task.class);
		Variable port = write.getPort() == null ? null : write.getPort().getVariable();
		if (task == null || port == null) {
			return lines;
		}
		for (StatementWrite w : EcoreUtil2.eAllOfType(task, StatementWrite.class)) {
			if (w.getPort() != null && w.getPort().getVariable() == port) {
				lines.add(line(w));
			}
		}
		return lines;
	}

	/**
	 * Whether two writes of {@code write}'s port sit in different {@code if} statements, neither
	 * inside the other: {@code if (a) { p.write(x); } if (b) { p.write(y); }}.
	 */
	private static boolean inSeparateIfs(StatementWrite write) {
		Task task = EcoreUtil2.getContainerOfType(write, Task.class);
		Variable port = write.getPort() == null ? null : write.getPort().getVariable();
		if (task == null || port == null) {
			return false;
		}
		List<StatementIf> ifs = new ArrayList<>();
		List<StatementWrite> writes = new ArrayList<>();
		for (StatementWrite w : EcoreUtil2.eAllOfType(task, StatementWrite.class)) {
			if (w.getPort() != null && w.getPort().getVariable() == port) {
				writes.add(w);
				ifs.add(EcoreUtil2.getContainerOfType(w.eContainer(), StatementIf.class));
			}
		}
		for (int i = 0; i < writes.size(); i++) {
			for (int j = i + 1; j < writes.size(); j++) {
				StatementIf a = ifs.get(i);
				StatementIf b = ifs.get(j);
				if (a != null && b != null && a != b && !EcoreUtil2.isAncestor(a, writes.get(j))
						&& !EcoreUtil2.isAncestor(b, writes.get(i))) {
					return true;
				}
			}
		}
		return false;
	}

	private static int line(StatementWrite w) {
		INode node = NodeModelUtils.findActualNodeFor(w);
		return node == null ? 0 : node.getStartLine();
	}

	private static String join(Set<Integer> lines) {
		StringBuilder b = new StringBuilder();
		for (int l : lines) {
			b.append(b.length() == 0 ? "" : ", ").append(l);
		}
		return b.toString();
	}
}
