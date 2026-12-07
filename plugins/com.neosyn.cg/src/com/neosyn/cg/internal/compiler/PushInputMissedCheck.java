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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.scheduler.Schedule;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;

/**
 * TRAPS T227 (decision 2026-11-08: "warning and auto suggest"). A port written at several places of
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
		Set<Schedule.WriteSplit> splits = Schedule.writeSplits(actor);
		FSM fsm = actor.getFsm();
		if (splits.isEmpty() || fsm == null || fsm.getStates().size() < 2) {
			return warnings;
		}
		Map<State, Set<Port>> readIn = new LinkedHashMap<>();
		for (State state : fsm.getStates()) {
			readIn.put(state, new HashSet<>());
		}
		for (Transition t : fsm.getTransitions()) {
			Action a = t.getAction();
			Set<Port> ports = readIn.get(t.getSource());
			if (a == null || ports == null) {
				continue;
			}
			if (a.getInputPattern() != null) {
				ports.addAll(a.getInputPattern().getPorts());
			}
			if (a.getPeekPattern() != null) {
				ports.addAll(a.getPeekPattern().getPorts());
			}
			// T45 option C: a read under the port's own available() is in no pattern
			ports.addAll(guardedReads.getOrDefault(t, Collections.emptySet()));
		}
		Map<String, StatementWrite> splitPorts = new LinkedHashMap<>();
		for (Schedule.WriteSplit s : splits) {
			// a serializer -- `dout.write(a); dout.write(b);`, or writes in a for/while -- MEANS its
			// cycles (ARP_Send, AddRoundKey, SHA256, PhyMIIMI on the 11-08 census); T227 is writes in
			// separate `if`s that the author meant as alternatives
			if (!splitPorts.containsKey(s.port.getName()) && inSeparateIfs(s.write)) {
				splitPorts.put(s.port.getName(), s.write);
			}
		}
		String file = actor.getFileName() == null ? "?" : actor.getFileName().replaceAll(".*[/\\\\]", "");
		int states = fsm.getStates().size();
		for (Port in : actor.getInputs()) {
			if (in.getInterface() != InterfaceType.SYNC) {
				continue;
			}
			int reading = 0;
			for (Set<Port> ports : readIn.values()) {
				if (ports.contains(in)) {
					reading++;
				}
			}
			if (reading == 0 || reading == states) {
				continue;
			}
			for (Map.Entry<String, StatementWrite> e : splitPorts.entrySet()) {
				String out = e.getKey();
				Set<Integer> lines = writeLines(e.getValue());
				int first = lines.isEmpty() ? line(e.getValue()) : lines.iterator().next();
				warnings.add(new IrFinding(file + ":" + first + ": push input `" + in.getName() + "` can be missed: `" + out
						+ "` is written at " + lines.size() + " places in one pass of loop() (lines "
						+ join(lines) + "), so the pass takes up to " + states + " cycles and `" + in.getName()
						+ "` is read in only " + reading + " of them -- a value sent in another cycle is lost"
						+ " (a push sender never waits). If at most one of these writes happens per pass,"
						+ " decide in a local and write once at the end: `bool send = false; ... send = true;"
						+ " ... if (send) { " + out + ".write(v); }` -- or make `" + in.getName()
						+ "` a stream input, so its sender waits.", CODE, PushWriteOnceFix.compute(e.getValue())));
			}
		}
		return warnings;
	}

	/**
	 * T45 option C: per transition, the push inputs it reads under their own {@code available()}
	 * -- a {@code P.read()} among the statements of its cycle. Such a read is in no pattern
	 * ({@code Schedule.read}), so the patterns alone say no state reads {@code P}. Must be taken
	 * right after scheduling: the transitions' bodies are what ActorTransformer turns into the
	 * actions' code, and they are empty after it.
	 */
	public static Map<Transition, Set<Port>> guardedReads(Actor actor) {
		Map<Transition, Set<Port>> byTransition = new HashMap<>();
		Map<Variable, Port> guarded = Schedule.guardedReads(actor);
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
				StatementIf a = ifs.get(i), b = ifs.get(j);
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
