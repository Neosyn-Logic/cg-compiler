/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.graph.Edge;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The counting rule of the request/reply check. A layer that reads three values before it answers is never
 * answered if the sender writes the third value in the very action that waits for the answer: the first two
 * requests went out, the third waits for the reply the layer cannot give yet.
 */
final class RequestSupply {
	private RequestSupply() {
	}

	/** The fewest reads of the input on the way to each state, and the fewest before an answer is written. */
	private static final class ReadCosts {
		final Map<State, Integer> reads = new HashMap<>();
		int answer = Integer.MAX_VALUE;
		boolean changed;

		/** Takes one transition into account; guards are ignored, which can only lower the counts. */
		void visit(Transition transition, Port in) {
			Integer before = reads.get(transition.getSource());
			Action action = transition.getAction();
			if (before == null || action == null) {
				return;
			}
			int after = before + (readsPort(action, in) ? 1 : 0);
			if (writesHandshakedOutput(action)) {
				answer = Math.min(answer, after);
			} else if (reads.getOrDefault(transition.getTarget(), Integer.MAX_VALUE) > after) {
				reads.put(transition.getTarget(), after);
				changed = true;
			}
		}
	}

	/**
	 * How many actions of {@code receiver} that read {@code in} come before its first write of an output,
	 * the fewest over all paths of its FSM; 1 when it has no FSM or never answers.
	 */
	static int requestsNeeded(Actor receiver, Port in) {
		if (!receiver.hasFsm() || receiver.getFsm() == null || receiver.getFsm().getInitialState() == null) {
			return 1;
		}

		// Repeat over the transitions until no count drops: the FSM is small.
		ReadCosts costs = new ReadCosts();
		costs.reads.put(receiver.getFsm().getInitialState(), 0);
		do {
			costs.changed = false;
			for (Transition transition : receiver.getFsm().getTransitions()) {
				costs.visit(transition, in);
			}
		} while (costs.changed);
		return costs.answer == Integer.MAX_VALUE ? 1 : Math.max(costs.answer, 1);
	}

	/**
	 * Whether {@code sender} can send fewer than {@code needed} requests on {@code out} before the action that
	 * writes {@code out} and reads {@code reply}: every other action writing {@code out} counts once. Unsure
	 * (no FSM, or a loop inside the task that may repeat a write) says {@code false}: no refusal.
	 */
	static boolean tooFewBeforeAnswer(Actor sender, Port out, Port reply, int needed) {
		if (needed < 2 || !sender.hasFsm() || sender.getFsm() == null
				|| sender.getFsm().getInitialState() == null || hasInnerLoop(sender)) {
			return false;
		}

		// Each other action that writes the port sends one request; the waiting action sends its own too late.
		int sent = 0;
		for (Action action : RequestReplyWalk.allActions(sender)) {
			boolean writesOut = action.getOutputPattern() != null && action.getOutputPattern().contains(out);
			if (writesOut && !readsPort(action, reply)) {
				sent++;
			}
		}
		return sent < needed;
	}

	/** Whether the FSM has a cycle that does not go back to the initial state (a loop inside one loop()). */
	private static boolean hasInnerLoop(Actor actor) {
		State initial = actor.getFsm().getInitialState();
		Set<State> done = new HashSet<>();
		Set<State> onPath = new HashSet<>();
		return cyclic(initial, initial, done, onPath);
	}

	private static boolean cyclic(State state, State initial, Set<State> done, Set<State> onPath) {
		if (onPath.contains(state)) {
			return true;
		}
		if (!done.add(state)) {
			return false;
		}
		onPath.add(state);
		for (Edge edge : state.getOutgoing()) {
			if (edge instanceof Transition && ((Transition) edge).getTarget() != initial
					&& cyclic(((Transition) edge).getTarget(), initial, done, onPath)) {
				return true;
			}
		}
		onPath.remove(state);
		return false;
	}

	private static boolean readsPort(Action action, Port port) {
		return action.getInputPattern() != null && action.getInputPattern().contains(port);
	}

	private static boolean writesHandshakedOutput(Action action) {
		if (action.getOutputPattern() == null) {
			return false;
		}
		for (Port port : action.getOutputPattern().getPorts()) {
			if (RequestReplyWalk.handshaked(port)) {
				return true;
			}
		}
		return false;
	}
}
