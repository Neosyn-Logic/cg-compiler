/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.scheduler;

import com.google.common.collect.ImmutableSet;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.node.Node;
import java.util.ArrayList;
import java.util.List;

/**
 * This class defines FSM capabilities on top of the Schedule class. It overrides
 * {@link #startNewCycle()} to create a new transition, and has several methods to manipulate the
 * FSM being created.
 *
 * @author Synflow team (now Neosyn)
 *
 */
public class ScheduleFsm extends Schedule {

	private static void fillTransitions(List<Transition> transitions, Node node) {
		transitions.add(getTransition(node));
		for (Node child : node.getChildren()) {
			fillTransitions(transitions, child);
		}
	}

	/**
	 * Returns the transition associated with the given node.
	 * 
	 * @param node
	 *            a node
	 * @return a transition
	 */
	public static final Transition getTransition(Node node) {
		return (Transition) node.getContent();
	}

	/**
	 * Returns the current transition.
	 * 
	 * @return a transition
	 */
	public Transition getTransition() {
		return getTransition(getNode());
	}

	/**
	 * Returns the current transitions.
	 * 
	 * @return a transition
	 */
	public static final Iterable<Transition> getTransitions(Node node) {
		if (node.hasChildren()) {
			List<Transition> transitions = new ArrayList<>();
			fillTransitions(transitions, node);
			return transitions;
		}
		return ImmutableSet.of(getTransition(node));
	}

	/**
	 * Returns the current transitions.
	 * 
	 * @return a transition
	 */
	protected final Iterable<Transition> getTransitions() {
		return getTransitions(getNode());
	}

	/**
	 * Creates a new empty schedule that will use the given actor.
	 */
	public ScheduleFsm(IInstantiator instantiator, Actor actor) {
		super(instantiator, actor);

		setNode(new Node());

		FSM fsm = actor.getFsm();
		if (fsm == null) {
			// if the actor has no FSM, create one
			fsm = DpnFactory.eINSTANCE.createFSM();
			actor.setFsm(fsm);

			// adds an initial state
			State source = DpnFactory.eINSTANCE.createState();
			fsm.add(source);
			fsm.setInitialState(source);

			// and adds a transition departing from that state
			addTransitionFrom(source);
		}
	}

	/**
	 * Adds a transition from the given source state to a new target state (whose name is taken from
	 * the stateName attribute).
	 * 
	 * @param source
	 *            source state
	 */
	protected final Transition addTransitionFrom(State source) {
		FSM fsm = (FSM) source.eContainer();

		// create new transition
		Transition transition = DpnFactory.eINSTANCE.createTransition();
		transition.setSource(source);
		fsm.add(transition);

		// create action and associate to transition
		createAction(transition);

		// update node
		getNode().setContent(transition);

		return transition;
	}

	private void createAction(Transition transition) {
		Action action = DpnFactory.eINSTANCE.createActionNop();
		actor.getActions().add(action);
		transition.setAction(action);
	}

	/**
	 * Loop context for break/continue lowering: the loop-header state (target of
	 * `continue`) and the loop-exit state (target of `break`). Lives on the
	 * CycleScheduler pass's ScheduleFsm only; IfDeveloper has its own empty stack.
	 */
	public static final class LoopContext {
		public final State header;
		/**
		 * Target of a `continue`. For a `while` loop this is the header (re-test
		 * the condition); for a `for` loop containing a `continue` it is a
		 * dedicated state that runs the `after` (increment) clause before
		 * returning to the header, so `continue` does not skip the increment
		 * (C semantics).
		 */
		public final State continueTarget;
		public final State exit;

		LoopContext(State header, State continueTarget, State exit) {
			this.header = header;
			this.continueTarget = continueTarget;
			this.exit = exit;
		}
	}

	private final java.util.Deque<LoopContext> loops = new java.util.ArrayDeque<>();

	/** Pushes a loop context before visiting a loop body. */
	public void pushLoop(State header, State continueTarget, State exit) {
		loops.push(new LoopContext(header, continueTarget, exit));
	}

	/** Pops the innermost loop context after a loop body. */
	public void popLoop() {
		if (!loops.isEmpty()) {
			loops.pop();
		}
	}

	/** The innermost enclosing loop context, or null outside any loop. */
	public LoopContext currentLoop() {
		return loops.peek();
	}

	/** Creates a fresh empty state and adds it to the FSM. */
	public State newState() {
		State state = DpnFactory.eINSTANCE.createState();
		getFsm().add(state);
		return state;
	}

	/**
	 * Adds a new state and merges all transitions at this state.
	 *
	 * @return the new state
	 */
	public State fence() {
		State join = DpnFactory.eINSTANCE.createState();
		getFsm().add(join);
		mergeTransitions(join);
		return join;
	}

	@Override
	protected Action getAction(Node node) {
		return getTransition(node).getAction();
	}

	Actor getActor() {
		return actor;
	}

	public FSM getFsm() {
		return actor.getFsm();
	}

	/**
	 * The transitions still OPEN at this point (no target yet): the paths the next statement runs
	 * on. After a multi-cycle `if` the current set also holds transitions whose clock is over -- the
	 * pre-`if` one a fence closed (an `if` with a `break`), the break/continue branches -- and what
	 * they read or wrote is not "this clock". With none open (unreachable code), the node's own.
	 */
	List<Transition> openTransitions() {
		List<Transition> open = new ArrayList<>();
		for (Transition transition : getTransitions()) {
			if (transition.getTarget() == null) {
				open.add(transition);
			}
		}
		if (open.isEmpty()) {
			open.add(getTransition());
		}
		return open;
	}

	/**
	 * Asks the OPEN transitions only, as addToInputPattern records. It asked
	 * every transition of the set: `while (run) { x = din.read(); if (x == 3) { break; } y =
	 * din.read(); ... }` found `din` on the pre-`if` transition the `break`'s fence had closed, so
	 * the read of `y`, already a clock later, started ANOTHER clock: 3 clocks a pass instead of 2,
	 * and on a bare port a false re-read warning. hasBeenWritten, the same.
	 */
	@Override
	protected boolean hasBeenRead(Port port) {
		for (Transition transition : openTransitions()) {
			if (transition.getAction().getInputPattern().contains(port)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * After an `if` in which only some branches started a new cycle, several transitions are open
	 * at once, and a write that follows the `if` happens on whichever one is taken. It was recorded
	 * on getAction() -- the node's own transition, from BEFORE the branch -- so no live transition
	 * listed the port, and the simulator, which holds a producer on the output patterns, let it
	 * overwrite a value its consumer had not taken yet: `for (...) { if (i == 6) { fence; }
	 * D.write(x); }` into a consumer that paused delivered 1 then 12. Verilog derives
	 * its stall from the writes themselves and was right. Record it where hasBeenWritten looks.
	 */
	@Override
	protected void addToOutputPattern(Port port) {
		for (Transition transition : getTransitions()) {
			transition.getAction().getOutputPattern().add(port);
		}
	}

	/**
	 * After a multi-cycle `if`, the current node is the transition from BEFORE the `if` (already
	 * merged into the `if`'s state) and its children are the branch transitions -- some of them
	 * closed by a `break`/`continue`. A read that follows the `if` was recorded on the node's own
	 * transition, the one before it: `while (b) { n++; if (n == 15) { break; } b = bit.read(); }`
	 * made the loop header CONSUME a bit it never stored, so every iteration ate two items, and the
	 * simulator and the Verilog both decoded the wrong bits (the write side had the same flaw).
	 * Record it on the transitions still open (no target yet) -- the paths that actually run the
	 * read. With none open (unreachable code) fall back to the node's own action, as before.
	 */
	@Override
	protected void addToInputPattern(Port port, boolean peek) {
		List<Transition> open = new ArrayList<>();
		for (Transition transition : getTransitions()) {
			if (transition.getTarget() == null) {
				open.add(transition);
			}
		}
		if (open.isEmpty()) {
			super.addToInputPattern(port, peek);
			return;
		}
		for (Transition transition : open) {
			if (peek) {
				transition.getAction().getPeekPattern().add(port);
			} else {
				transition.getAction().getInputPattern().add(port);
			}
		}
	}

	@Override
	protected boolean hasBeenWritten(Port port) {
		for (Transition transition : openTransitions()) {
			if (transition.getAction().getOutputPattern().contains(port)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns <code>true</code> if there are more than one open-ended transition in parallel at
	 * this point. Equivalent to <code>getNode().hasChildren()</code>.
	 * 
	 * @return a boolean
	 */
	public boolean hasMultipleTransitions() {
		return getNode().hasChildren();
	}

	/**
	 * Merges all the current transitions at the given join state. Promotes peeks of all transitions
	 * in the process, and clears the current node's children afterwards.
	 *
	 * @param join
	 *            a join state
	 */
	public void mergeTransitions(State join) {
		for (Transition transition : getTransitions()) {
			promotePeeks(transition.getAction());

			// only merges transition if it has a dangling target
			if (transition.getTarget() == null) {
				transition.setTarget(join);
			}
		}
		getNode().clearChildren();
	}

	/**
	 * Sets the name of the current transition's source (or if it is already set, target).
	 * 
	 * @param name
	 *            state name
	 */
	public void setStateName(String name) {
		Transition transition = getTransition();
		if (transition != null && transition.getSource() != null) {
			State source = transition.getSource();

			if (source.getName() == null) {
				source.setName(name);
			}
		}
	}

	/**
	 * Makes {@code transition} the current node and creates its action.
	 */
	public void setTransition(Transition transition) {
		getNode().setContent(transition);
		createAction(transition);
	}

	@Override
	public void startNewCycle() {
		// For combinational actors, never start new cycles - check parent's disableCycles flag
		// This needs to delegate to super to check the flag first
		super.startNewCycle();
	}

	/**
	 * Internal method that actually starts a new cycle. Called by super.startNewCycle()
	 * after checking the disableCycles flag.
	 */
	@Override
	protected void doStartNewCycle() {
		// adds a new state and join all transitions at this state
		State join = fence();

		// start a new cycle from target
		startNewCycleFrom(join);
	}

	/**
	 * Starts a new cycle from the given source state.
	 * 
	 * @param source
	 *            source state
	 * @return the new transition created
	 */
	public Transition startNewCycleFrom(State source) {
		Transition transition = addTransitionFrom(source);
		newCycleStarted();
		return transition;
	}

}
