/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.core.util.CoreUtil;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.graph.Edge;
import com.neosyn.models.util.BuiltinPortTypeResolver;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** The graph walk behind the request/reply deadlock check. */
final class RequestReplyWalk {

	/** A step of the walk: an input endpoint, inside the sub-network instances {@code path}. */
	private static final class Hop {
		final List<Instance> path;
		final Endpoint at;
		final Hop from;

		Hop(List<Instance> path, Endpoint at, Hop from) {
			this.path = path;
			this.at = at;
			this.from = from;
		}

		List<Object> key() {
			List<Object> key = new ArrayList<>(path);
			key.add(at);
			return key;
		}
	}

	/**
	 * The built-ins whose output can only follow an input of the same token: input port name -> the
	 * output it feeds. A FIFO's {@code dout} needs its {@code din}; a std.math Multiply's {@code p} and a
	 * Divide's {@code q} need both operands {@code a} and {@code b}. With a Multiply
	 * or Divide as the peer, {@code ma.write(x); mb.write(y); v = mp.read();} in one cycle said
	 * "Success!" and hung silently. Measured: the result is valid 1 cycle after the operands in Fast
	 * Sim, 2 cycles (Multiply) and ~width+5 cycles (Divide, use_hard = 0) in iverilog -- never in the
	 * operands' own cycle. Like a FIFO, a result can be pending from an EARLIER request, so these are
	 * walked only when no request can be sent before the first reply (the {@code !strict} walk).
	 */
	private static final Map<String, Map<String, String>> PASS_THROUGH_BUILTINS = Map.of(
			"std.fifo.SynchronousFIFO", Map.of("din", "dout"),
			"std.fifo.AsynchronousFIFO", Map.of("din", "dout"),
			"std.math.Multiply", Map.of("a", "p", "b", "p"),
			"std.math.Divide", Map.of("a", "q", "b", "q"));

	private final Function<Actor, Actor> bodyOf;

	/**
	 * Creates a walk.
	 *
	 * @param bodyOf maps an actor to the copy that holds its actions: a file compiled after the one that holds
	 *        a task sees its own copy of that task, skipped as already transformed (ports, no actions), and
	 *        the check must read the transformed one
	 */
	RequestReplyWalk(Function<Actor, Actor> bodyOf) {
		this.bodyOf = bodyOf;
	}

	/**
	 * Whether the request arriving at {@code first} can only come back as {@code reply}: a walk
	 * from {@code first} along outputs that each hop can only write after reading the input the
	 * request reached it on. Returns the top-level instances crossed, the reply's producer last,
	 * or {@code null} when no such chain exists.
	 *
	 * <p>{@code strict}: a task hop needs EVERY action writing the output to read the input
	 * ({@link #replyNeedsRequest}); a sub-network or built-in ends the walk. The first
	 * version looked at the direct consumer only, so {@code seq.c -> relay -> dut -> seq.r} still
	 * hung silently on both backends.
	 *
	 * <p>{@code !strict} (only asked when no request can be sent before the first reply): a task
	 * hop needs no path from its initial state to a write of the output that skips reading the
	 * input ({@link #firstOutputNeedsInput} -- a peer that reads, then answers a cycle later); a
	 * SynchronousFIFO/AsynchronousFIFO's {@code dout} needs its {@code din}, a Multiply's {@code p} /
	 * Divide's {@code q} its operands; a sub-network is walked through. These four shapes still hung silently
	 * on all three backends. Anything else ends the walk: missing a case keeps the old behaviour, a wrong
	 * refusal would block a working design.
	 */
	List<String> requestReachesReply(DPN top, Endpoint first, Endpoint reply, boolean strict) {
		Deque<Hop> queue = new ArrayDeque<>();
		Set<List<Object>> seen = new HashSet<>();
		Hop start = new Hop(new ArrayList<>(), first, null);
		queue.add(start);
		seen.add(start.key());
		while (!queue.isEmpty()) {
			Hop hop = queue.poll();
			if (hop.path.isEmpty() && hop.at.equals(reply)) {
				return instancesCrossed(hop);
			}
			for (Hop next : successors(top, hop, strict)) {
				if (seen.add(next.key())) {
					queue.add(next);
				}
			}
		}
		return null;
	}

	/** Returns the names of the top-level instances the walk crossed to reach {@code hop}, in order. */
	private static List<String> instancesCrossed(Hop hop) {
		List<String> via = new ArrayList<>();
		for (Hop each = hop.from; each != null; each = each.from) {
			String name = each.path.isEmpty() ? each.at.getInstance().getName() : each.path.get(0).getName();
			if (via.isEmpty() || !via.get(0).equals(name)) {
				via.add(0, name);
			}
		}
		return via;
	}

	/** Returns the hops a request standing at {@code hop} can reach next; empty when the walk ends there. */
	private List<Hop> successors(DPN top, Hop hop, boolean strict) {
		Instance inst = hop.at.getInstance();
		if (inst == null) {
			// An output port of the sub-network we are in: continue in its parent.
			return strict || hop.path.isEmpty() ? Collections.emptyList() : leaveSubNetwork(top, hop);
		}
		if (inst.getEntity() instanceof DPN && !inst.getEntity().eIsProxy()) {
			return strict ? Collections.emptyList() : enterSubNetwork(hop, inst);
		}
		DPN here = hop.path.isEmpty() ? top : (DPN) hop.path.get(hop.path.size() - 1).getEntity();
		if (inst.getEntity() instanceof Actor && !inst.getEntity().eIsProxy()
				&& CoreUtil.getImplementation(inst.getEntity()) == null) {
			return throughTask(hop, inst, here, strict);
		}
		if (!strict && passThroughOutput(inst, hop.at.getPort()) != null) {
			return throughBuiltin(hop, inst, here);
		}
		return Collections.emptyList();
	}

	/** The request reached an output port of a sub-network: it continues where the parent wires that port. */
	private static List<Hop> leaveSubNetwork(DPN top, Hop hop) {
		List<Hop> next = new ArrayList<>();
		List<Instance> up = new ArrayList<>(hop.path.subList(0, hop.path.size() - 1));
		Instance sub = hop.path.get(hop.path.size() - 1);
		DPN parent = up.isEmpty() ? top : (DPN) up.get(up.size() - 1).getEntity();
		for (Connection connection : parent.getOutgoing(sub)) {
			if (connection.getSourcePort() != null && connection.getSourcePort().getName() != null
					&& connection.getSourcePort().getName().equals(hop.at.getPort().getName())) {
				next.add(new Hop(up, connection.getTargetEndpoint(), hop));
			}
		}
		return next;
	}

	/** The request reached an input port of a sub-network: it continues where the network wires that port. */
	private static List<Hop> enterSubNetwork(Hop hop, Instance inst) {
		List<Hop> next = new ArrayList<>();
		DPN inner = (DPN) inst.getEntity();
		List<Instance> down = new ArrayList<>(hop.path);
		down.add(inst);
		for (Port port : inner.getInputs()) {
			if (port.getName() != null && port.getName().equals(hop.at.getPort().getName())) {
				for (Connection connection : inner.getOutgoing(port)) {
					next.add(new Hop(down, connection.getTargetEndpoint(), hop));
				}
			}
		}
		return next;
	}

	/** The request reached a task: it continues from each output the task can only write after reading it. */
	private List<Hop> throughTask(Hop hop, Instance inst, DPN here, boolean strict) {
		List<Hop> next = new ArrayList<>();
		Actor actor = (Actor) inst.getEntity();
		Actor body = bodyOf.apply(actor);
		Port in = body == actor ? hop.at.getPort() : named(body.getInputs(), hop.at.getPort());
		for (Port out : actor.getOutputs()) {
			Port bodyOut = body == actor ? out : named(body.getOutputs(), out);
			if (!handshaked(out) || in == null || bodyOut == null) {
				continue;
			}
			boolean needs = replyNeedsRequest(body, bodyOut, in)
					|| (!strict && firstOutputNeedsInput(body, bodyOut, in));
			if (needs) {
				for (Endpoint to : here.getOutgoing(new Endpoint(inst, out))) {
					next.add(new Hop(hop.path, to, hop));
				}
			}
		}
		return next;
	}

	/** The request reached a built-in (a FIFO, a Multiply): it continues from the output it feeds. */
	private static List<Hop> throughBuiltin(Hop hop, Instance inst, DPN here) {
		List<Hop> next = new ArrayList<>();
		String outName = passThroughOutput(inst, hop.at.getPort());
		for (Connection connection : here.getOutgoing(inst)) {
			if (connection.getSourcePort() != null && outName.equals(connection.getSourcePort().getName())) {
				next.add(new Hop(hop.path, connection.getTargetEndpoint(), hop));
			}
		}
		return next;
	}

	/** The output of built-in {@code inst} that input {@code in} feeds (see PASS_THROUGH_BUILTINS); null if none. */
	private static String passThroughOutput(Instance inst, Port in) {
		if (in == null || in.getName() == null) {
			return null;
		}
		Map<String, String> ports = PASS_THROUGH_BUILTINS.get(BuiltinPortTypeResolver.getEntityTypeFromInstance(inst));
		return ports == null ? null : ports.get(in.getName());
	}

	/**
	 * Whether {@code actor} cannot write {@code out} before it has read {@code in} once: no path
	 * of its FSM from the initial state reaches an action that writes {@code out} without first
	 * crossing one that reads {@code in} (an action that does both is fine: it waits for the
	 * input). Guards are ignored, so a path that cannot run in practice only makes this say
	 * {@code false} -- no refusal. Without an FSM, {@link #replyNeedsRequest} already says it all.
	 */
	private static boolean firstOutputNeedsInput(Actor actor, Port out, Port in) {
		if (!actor.hasFsm() || actor.getFsm() == null || actor.getFsm().getInitialState() == null) {
			return false;
		}
		if (!anyActionWrites(actor, out)) {
			return false;
		}
		Deque<State> queue = new ArrayDeque<>();
		Set<State> seen = new HashSet<>();
		queue.add(actor.getFsm().getInitialState());
		seen.add(actor.getFsm().getInitialState());
		while (!queue.isEmpty()) {
			State state = queue.poll();
			for (Edge edge : state.getOutgoing()) {
				if (!(edge instanceof Transition)) {
					continue;
				}
				Transition transition = (Transition) edge;
				Action action = transition.getAction();
				if (action != null && action.getInputPattern() != null && action.getInputPattern().contains(in)) {
					continue; // the input is read here: what follows is after a request
				}
				if (action == null || (action.getOutputPattern() != null && action.getOutputPattern().contains(out))) {
					return false; // writes the output (or unknown) with no request read before
				}
				if (seen.add(transition.getTarget())) {
					queue.add(transition.getTarget());
				}
			}
		}
		return true;
	}

	/** Whether some action of {@code actor} writes {@code out}. */
	private static boolean anyActionWrites(Actor actor, Port out) {
		for (Action action : allActions(actor)) {
			if (action.getOutputPattern() != null && action.getOutputPattern().contains(out)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * A port whose read waits for a valid: push, stream, framed. A bare port ({@code in bool x})
	 * is read every cycle without waiting, so it can never hold a cycle back. The first
	 * version of the check took any synchronous port and refused `c.write(true); bool v = r.read();` on bare
	 * ports, which runs; with the sub-network/specialization peers now seen, it also refused the
	 * PWM cores' monitors (a bare `fault` written, a bare `hi` read, in one cycle).
	 */
	static boolean handshaked(Port port) {
		return port.isSynchronous() && port.getInterface() != null
				&& port.getInterface() != InterfaceType.BARE;
	}

	/**
	 * How many requests the task that {@code to} feeds must read before it can answer at all: 1 for anything
	 * but a task, whose first answer may need several values (a layer reading a whole input vector).
	 */
	int requestsNeededBy(Endpoint to) {
		Instance inst = to.getInstance();
		boolean isTask = inst != null && inst.getEntity() instanceof Actor && !inst.getEntity().eIsProxy()
				&& CoreUtil.getImplementation(inst.getEntity()) == null;
		if (!isTask) {
			return 1;
		}
		Actor actor = (Actor) inst.getEntity();
		Actor body = bodyOf.apply(actor);
		Port in = body == actor ? to.getPort() : named(body.getInputs(), to.getPort());
		return in == null ? 1 : RequestSupply.requestsNeeded(body, in);
	}

	/** The port of {@code ports} with the name of {@code port}, or null. */
	private static Port named(List<Port> ports, Port port) {
		for (Port candidate : ports) {
			if (candidate.getName() != null && candidate.getName().equals(port.getName())) {
				return candidate;
			}
		}
		return null;
	}

	/** The actor's actions and those its FSM's transitions run (the same ones, normally). */
	static Set<Action> allActions(Actor actor) {
		Set<Action> actions = new LinkedHashSet<>(actor.getActions());
		if (actor.hasFsm() && actor.getFsm() != null) {
			for (Transition transition : actor.getFsm().getTransitions()) {
				if (transition.getAction() != null) {
					actions.add(transition.getAction());
				}
			}
		}
		return actions;
	}

	/**
	 * Whether every action of {@code actor} that writes {@code out} also waits for {@code in}:
	 * then no {@code out} is sent before the first {@code in} arrives.
	 */
	static boolean everyWriterWaitsFor(Actor actor, Port out, Port in) {
		for (Action action : allActions(actor)) {
			if (action.getOutputPattern() != null && action.getOutputPattern().contains(out)
					&& (action.getInputPattern() == null || !action.getInputPattern().contains(in))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Whether the peer can only produce {@code reply} by consuming {@code request}: EVERY action
	 * that writes the reply also reads the request. SoC's bus slave writes its rdata in setup()
	 * and on every cycle whatever its select does, so the decoder that selects it and reads it
	 * back in one cycle is fine -- flagging it (the first version did) blocked a working design.
	 */
	private static boolean replyNeedsRequest(Actor peer, Port reply, Port request) {
		boolean writesReply = false;
		for (Action action : peer.getActions()) {
			if (action.getOutputPattern() != null && action.getOutputPattern().contains(reply)) {
				writesReply = true;
				if (action.getInputPattern() == null || !action.getInputPattern().contains(request)) {
					return false;
				}
			}
		}
		return writesReply;
	}

	/** Whether some action of {@code actor} reads {@code in} and writes {@code out} together. */
	static boolean sameAction(Actor actor, Port out, Port in) {
		for (Action action : actor.getActions()) {
			if (action.getOutputPattern() != null && action.getInputPattern() != null
					&& action.getOutputPattern().contains(out) && action.getInputPattern().contains(in)) {
				return true;
			}
		}
		return false;
	}
}
