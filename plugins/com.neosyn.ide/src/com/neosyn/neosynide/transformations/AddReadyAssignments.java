/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import static com.google.common.collect.Iterables.isEmpty;
import static com.google.common.collect.Iterables.transform;
import static com.neosyn.models.util.SwitchUtil.DONE;

import com.neosyn.core.transformations.Transformation;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.graph.Edge;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprTernary;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Var;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Adds the combinational {@code ready}-signal assignments for an actor's stream input
 * ports: in each state, a port's {@code ready} is asserted for the action(s) that consume
 * it (gated by {@code !stall}), and a default action deasserts it otherwise so a stalled
 * consumer never advances its producer. For a registered producer read that transitions
 * away from the port, {@code ready} is pulsed only while waiting (valid == 0) so exactly
 * one element is taken. Runs before {@link AddBufferedInputs}, which relies on these
 * assignments to know which ports each action consumes.
 */
public class AddReadyAssignments extends Transformation {

	private static final DpnFactory dpn = DpnFactory.eINSTANCE;

	private static final IrFactory ir = IrFactory.eINSTANCE;

	private Var stall;

	/**
	 * When true (Verilog backend only), a consumer input port that {@link StreamLinkMarker} tagged
	 * as fed by a direct held-task producer gets the standard {@code ready = !stall} handshake
	 * instead of the registered-producer {@code ready = !stall && !valid} pulse. Verilog and VHDL
	 * pass true; the bytecode backend passes false and keeps the historical behaviour (its DPN
	 * scheduler abstracts handshake timing).
	 */
	private final boolean heldStreamHandshake;

	/** Actor currently being transformed (for reading its {@link StreamLinkMarker} marks). */
	private Actor currentActor;

	/** Creates the transformation with the historical ready handshake (no held-stream handshake). */
	public AddReadyAssignments() {
		this(false);
	}

	/** Creates the transformation; {@code heldStreamHandshake} enables the direct held-producer handshake. */
	public AddReadyAssignments(boolean heldStreamHandshake) {
		super(null);
		this.heldStreamHandshake = heldStreamHandshake;
	}

	/**
	 * True if {@code port} is a consumer input on a direct held-producer stream link (and the
	 * held handshake is enabled), meaning its {@code ready} must NOT be gated by {@code !valid}.
	 */
	private boolean isDirectHeldInput(Port port) {
		return heldStreamHandshake && StreamLinkMarker.isMarked(currentActor,
				StreamLinkMarker.PROP_DIRECT_HELD_INPUTS, port.getName());
	}

	/**
	 * The ready of a direct held input that {@code action} consumes. A held producer counts the
	 * value as taken on {@code valid && ready}, so ready must be high EXACTLY when the action can
	 * fire: high while it cannot, and the producer moves on from a value nobody read; low while it
	 * does, and the producer keeps presenting a value that was read, which is read again.
	 *
	 * <p>A held-path producer (one ready output, itself a direct held link) gates its WHOLE
	 * scheduler on that output's slot, so every action that writes a synchronous output waits on
	 * it. A stall-path actor gates each action only on the slots of the stream outputs IT writes (the
	 * printers' per-action guard), so its ready is that same per-action set; ANDing every output
	 * instead would let the action fire with ready low while another output waited, and a relay
	 * would read one value three times. No ready output, or none waited for: ready is true.
	 */
	private Expression directHeldInputReady(Action action) {
		// AND the free-slot condition of every output this action waits for.
		Expression cond = null;
		for (Port out : ReadyDependency.outputsWaitedFor(currentActor, action)) {
			Var outReady = out.getAdditionalInputs().get(0);
			Var outValid = out.getAdditionalOutputs().get(0);
			Expression slotFree = ir.or(ir.createExprVar(outReady), ir.not(outValid));
			cond = cond == null ? slotFree : ir.and(cond, slotFree);
		}
		if (cond == null) {
			return ir.createExprBool(true);
		}
		return cond;
	}

	/**
	 * Returns true if any action on a transition leaving {@code state} reads
	 * {@code port} in its input pattern — i.e. the consumer continues draining
	 * the same stream port in the next state.
	 */
	private boolean stateReadsPort(State state, Port port) {
		if (state == null) {
			return false;
		}
		for (Edge outgoing : state.getOutgoing()) {
			if (outgoing == null) {
				continue;
			}
			Action action = ((Transition) outgoing).getAction();
			if (action != null && (action.getInputPattern().getPorts().contains(port)
					|| guardedReady(action, port) != null)) {
				return true; // a read kept inside its if reads the port too
			}
		}
		return false;
	}

	/**
	 * The {@code ready = armCond ? 1 : !valid} GuardedStreamReady stored in {@code action}'s
	 * combinational procedure for a stream read it kept inside its if, or null.
	 */
	private static ExprTernary guardedReady(Action action, Port port) {
		if (action.getCombinational() == null || action.getInputPattern().getPorts().contains(port)) {
			return null;
		}
		Var ready = port.getAdditionalOutputs().get(0);
		for (InstStore store : EcoreHelper.getObjects(action.getCombinational(), InstStore.class)) {
			if (store.getTarget().getVariable() == ready && store.getValue() instanceof ExprTernary) {
				return (ExprTernary) store.getValue();
			}
		}
		return null;
	}

	/**
	 * Completes the ready of a stream read kept inside its if, in a task WITH a stream output.
	 * GuardedStreamReady stored {@code armCond ? 1 : !valid}; with a stall that is not
	 * yet what the split form did. In the arm: what the split read action stored, gated as the
	 * merged action is -- the action fires only when the slots of the outputs IT writes are free
	 * (the printers' per-action guard; the whole scheduler on a held producer), and it writes the
	 * other arms' outputs too, so ready waits for those slots, or the producer would count a value
	 * taken on a cycle the arm did not run. Out of the arm: the default action's back-pressure
	 * {@code !stall && !valid}. Without a stall the store stays as it is.
	 */
	private void completeGuardedReady(Action action, State target) {
		if (stall == null || isEmpty(dpn.getReadyPorts(currentActor.getOutputs()))) {
			return;
		}
		for (Port port : GuardedStreamReady.guardedPorts(currentActor)) {
			ExprTernary ternary = guardedReady(action, port);
			if (ternary == null) {
				continue;
			}
			if (!(ternary.getE1() instanceof ExprBool)) {
				throw new IllegalStateException("internal error (TRAPS T45 step 3.2): the ready of " + port.getName()
						+ " in " + action.getName() + " is no longer the one GuardedStreamReady stored");
			}
			Expression inArm = readyInsideArm(action, port, target);
			ternary.setE1(inArm);
			ternary.setE2(ir.and(ir.not(stall), ternary.getE2()));
		}
	}

	/** The ready of a guarded stream read in the cycles where its arm runs. */
	private Expression readyInsideArm(Action action, Port port, State target) {
		Expression inArm = directHeldInputReady(action);
		if (isDirectHeldInput(port)) {
			return inArm;
		}
		inArm = ir.and(inArm, ir.not(stall));

		// The registered-producer drain (see assertReadyForTransition).
		if (target != null && !stateReadsPort(target, port)) {
			inArm = ir.and(inArm, ir.not(port.getAdditionalInputs().get(0)));
		}
		return inArm;
	}

	private void addCombinationalAssignments(FSM fsm, List<Action> actions) {
		for (State state : fsm.getStates()) {
			if (state == null) {
				continue;
			}
			Iterable<Port> ports = computeReadyPorts(state);

			for (Edge outgoing : state.getOutgoing()) {
				if (outgoing != null) {
					assertReadyForTransition((Transition) outgoing, ports);
				}
			}

			// The default action deasserts ready for every port no action of this state consumes.
			Action defaultAction = createDefaultAction("defaultAction_" + state.getName(), ports);
			actions.add(defaultAction);

			Transition transition = DpnFactory.eINSTANCE.createTransition(state, null);
			transition.setAction(defaultAction);
		}
	}

	/**
	 * Adds combinational assignments to the list of actions in an actor with no FSM.
	 *
	 * @param actions a list of actions
	 */
	private void addCombinationalAssignments(List<Action> actions) {
		Iterable<Port> ports = computeReadyPorts(actions);
		for (Action action : actions) {
			BlockBasic block = action.getCombinational().getLast();

			// Only assert ready for the ports THIS action actually consumes (its input pattern),
			// mirroring the FSM path. Without this guard a CONDITIONAL stream read
			// (`if (cnt == 0) x.read();`) asserted ready in every action, so actions that don't
			// read the port still advanced its producer and AddBufferedInputs (which keys off the
			// ready-asserted ports) cleared its skid buffer: the value was dropped and the next
			// conditional read got a STALE one. A port outside this action's pattern falls through
			// to the default action's ready (assert-while-waiting), so a held value is captured but
			// never double-consumed.
			Set<Port> actionPorts = new LinkedHashSet<>(action.getInputPattern().getPorts());
			for (Port port : ports) {
				if (actionPorts.contains(port)) {
					Var ready = port.getAdditionalOutputs().get(0);
					block.add(ir.createInstStore(ready, noFsmReadyValue(action, port)));
				}
			}
			completeGuardedReady(action, null);
		}

		actions.add(createDefaultAction("defaultAction", ports));
	}

	private Expression noFsmReadyValue(Action action, Port port) {
		// Direct held-task RELAY (see the FSM path): a no-FSM loop relay (a single-action
		// loop { out.write(f(in.read())) }) must gate its input ready on its own output slot
		// being free, so backpressure propagates through the chain.
		if (isDirectHeldInput(port)) {
			return directHeldInputReady(action);
		}
		return readyWithStall(action);
	}

	/** Stores {@code ready} in the transition's action for the ports that action reads. */
	private void assertReadyForTransition(Transition transition, Iterable<Port> ports) {
		Action action = transition.getAction();
		if (action == null || action.getCombinational() == null) {
			return;
		}
		BlockBasic block = action.getCombinational().getLast();

		// Only set ready=true for ports that THIS action actually reads. Stall actions (e.g.
		// halted, !exec_ready) don't read stream ports and must NOT assert ready, otherwise the
		// producer advances its FIFO and data is lost while the consumer is stalled.
		Set<Port> actionPorts = new LinkedHashSet<>(action.getInputPattern().getPorts());
		for (Port port : ports) {
			if (actionPorts.contains(port)) {
				Var ready = port.getAdditionalOutputs().get(0);
				block.add(ir.createInstStore(ready, fsmReadyValue(action, port, transition.getTarget())));
			}
		}
		completeGuardedReady(action, transition.getTarget());
	}

	/**
	 * The value stored into {@code port}'s ready by {@code action}, which moves on to {@code target}.
	 */
	private Expression fsmReadyValue(Action action, Port port, State target) {
		// Direct held-task RELAY: this actor consumes `port` (a direct held link) AND produces one.
		// Its input ready must reflect its own downstream backpressure (assert only when the output
		// slot is free) so backpressure propagates combinationally through a ready chain. This
		// overrides the stall form.
		if (isDirectHeldInput(port)) {
			return directHeldInputReady(action);
		}

		Expression readyValue = readyWithStall(action);

		// Registered-producer drain: if this read transitions AWAY from reading `port` (the
		// target state does not read it again), the consumer takes a SINGLE element, so it must
		// pulse ready: assert it only while WAITING (valid==0) and deassert on the capture cycle.
		// A registered producer such as std.fifo.SynchronousFIFO pops one element per cycle that
		// ready is high, so holding ready through the capture cycle pops a second element the
		// consumer never takes, and it is lost (this dropped every UART byte after the first).
		// When the target state keeps reading the same port (a continuous/burst drain), ready
		// stays asserted for full throughput. A direct held-task producer is NOT registered: it
		// presents valid WITH the data and holds it, so the consumer must assert ready on the
		// transfer cycle; gating it by !valid would deadlock (valid && ready never coincide).
		if (target != null && !stateReadsPort(target, port)) {
			Var valid = port.getAdditionalInputs().get(0);
			readyValue = ir.and(readyValue, ir.not(valid));
		}
		return readyValue;
	}

	/**
	 * The ready of a consumed port before any drain gating. The action fires only when the slots of
	 * the stream outputs it writes are free, so ready waits for them too, not only for !stall. With
	 * no stall (no stream outputs), ready is always asserted.
	 */
	private Expression readyWithStall(Action action) {
		if (stall == null) {
			return ir.createExprBool(true);
		}
		return ir.and(directHeldInputReady(action), ir.not(stall));
	}

	/**
	 * Adds a store to the stall variable at the end of the body of each action that has ready
	 * output ports in its output pattern.
	 *
	 * @param actions a list of actions
	 */
	private void addStallAssignment(List<Action> actions) {
		for (Action action : actions) {
			Expression condition = null;
			for (Port port : dpn.getReadyPorts(action.getOutputPattern().getPorts())) {
				Var ready = port.getAdditionalInputs().get(0);
				condition = ir.or(condition, ir.not(ready));
			}

			// if any of the ready output ports is not ready, stall
			if (condition != null) {
				BlockBasic last = action.getBody().getLast();
				last.add(ir.createInstStore(0, stall, condition));
			}
		}
	}

	@Override
	public Void caseActor(Actor actor) {
		currentActor = actor;
		Iterable<Port> readyInputs = dpn.getReadyPorts(actor.getInputs());
		Iterable<Port> readyOutputs = dpn.getReadyPorts(actor.getOutputs());
		if (isEmpty(readyInputs) && isEmpty(readyOutputs)) {
			return DONE;
		}

		if (!isEmpty(readyOutputs)) {
			// The stall register holds the actor back while a ready output is not taken. The valid
			// assignments stay as the compiler generated them (valid <= 1): the stall path keeps
			// valid high until ready goes high, and replacing valid with ready would glitch valid
			// for one cycle and lose data in stream FIFOs.
			stall = ir.createVar(ir.createTypeBool(), "stall", true);
			actor.getVariables().add(stall);

			// Assign stall at the end of the body of each action that writes to ready outputs.
			addStallAssignment(actor.getActions());
		}

		// add combinational assignments to ready signals
		FSM fsm = actor.getFsm();
		if (fsm == null) {
			addCombinationalAssignments(actor.getActions());
		} else {
			addCombinationalAssignments(fsm, actor.getActions());
		}

		return DONE;
	}

	private Iterable<Port> computeReadyPorts(Iterable<Action> actions) {
		Set<Port> ports = new LinkedHashSet<>();
		for (Action action : actions) {
			for (Port port : action.getInputPattern().getPorts()) {
				if (port.getInterface().isSyncReady()) {
					ports.add(port);
				}
			}
		}
		return ports;
	}

	private Iterable<Port> computeReadyPorts(State state) {
		if (state == null || state.getOutgoing() == null) {
			return Collections.emptyList();
		}
		return computeReadyPorts(
				transform(state.getOutgoing(), edge -> edge == null ? null : ((Transition) edge).getAction()));
	}

	/** Creates the action that deasserts ready for {@code ports} while no other action consumes them. */
	private Action createDefaultAction(String name, Iterable<Port> ports) {
		Action dummy = DpnFactory.eINSTANCE.createActionNop();
		dummy.setName(name);
		dummy.getBody().setName(name);
		dummy.getScheduler().setName("isSchedulable_" + name);
		dummy.getCombinational().setName("comb_" + name);

		dummy.getScheduler().getLast().add(ir.createInstReturn(ir.createExprBool(true)));

		BlockBasic block = dummy.getCombinational().getLast();

		for (Port port : ports) {
			Var ready = port.getAdditionalOutputs().get(0);
			Var valid = port.getAdditionalInputs().get(0);
			block.add(ir.createInstStore(ready, ir.and(ir.not(stall), ir.not(valid))));
		}

		return dummy;
	}
}
