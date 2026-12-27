/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators;

import static com.neosyn.core.IProperties.ACTIVE_LOW;
import static com.neosyn.core.IProperties.DEFAULT_CLOCK;
import static com.neosyn.core.IProperties.PROP_ACTIVE;
import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static com.neosyn.core.IProperties.PROP_NAME;
import static com.neosyn.core.IProperties.PROP_RESETS;
import static com.neosyn.core.IProperties.PROP_SYNTHETIC;
import static com.neosyn.core.IProperties.PROP_TYPE;
import static com.neosyn.core.IProperties.RESET_ASYNCHRONOUS;
import static com.neosyn.models.ir.util.IrUtil.array;
import static com.neosyn.models.ir.util.IrUtil.obj;

import com.google.gson.JsonPrimitive;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Goto;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.util.IrUtil;
import java.math.BigInteger;

/** What the stimulus and the checker of a test harness share: the factories, the timing facts, and the FSM helpers. */
final class HarnessParts {

	private final DpnFactory df = DpnFactory.eINSTANCE;

	private final IrFactory ir = IrFactory.eINSTANCE;

	/** True when the DUT has stream ports (valid/ready handshake manages timing). */
	final boolean dutHasStreamPorts;

	/** The cycles the DUT task spends in setup() before loop() runs. */
	final int setupCycles;

	/** The longest stimulus vector, in values: one value a cycle when the DUT takes them. */
	int maxStimulus;

	HarnessParts(boolean dutHasStreamPorts, int setupCycles) {
		this.dutHasStreamPorts = dutHasStreamPorts;
		this.setupCycles = setupCycles;
	}

	/**
	 * Add a new transition from source in the given FSM using the given action.
	 * 
	 * @return the newly-created target state
	 */
	State addTransition(FSM fsm, State source, Action action) {
		String name = "s" + (Integer.parseInt(source.getName().substring(1)) + 1);

		State target = df.createState(name);
		fsm.add(target);

		// add return true to scheduler
		InstReturn inst = ir.createInstReturn(ir.createExprBool(true));
		action.getScheduler().getLast().add(inst);

		// add goto target to body
		Goto stGoto = DpnFactory.eINSTANCE.createGoto();
		stGoto.setTarget(target);
		IrUtil.getLast(action.getBody().getBlocks()).add(stGoto);

		// add action to actor
		Actor actor = (Actor) fsm.eContainer();
		actor.getActions().add(action);
		action.getBody().setName("action_" + source.getName());
		action.getCombinational().setName("comb_" + source.getName());
		action.getScheduler().setName("isSchedulable_" + action.getBody().getName());

		// add transition referencing action
		Transition transition = df.createTransition(source, target);
		fsm.add(transition);
		transition.setAction(action);

		return target;
	}

	/**
	 * Like {@link #addTransition} but loops the state back to itself, so the action keeps
	 * firing rather than the FSM falling into an empty terminal state.
	 */
	void addSelfTransition(FSM fsm, State state, Action action) {
		addSelfTransition(fsm, state, action, true);
	}

	void addSelfTransition(FSM fsm, State state, Action action, boolean alwaysSchedulable) {
		if (alwaysSchedulable) {
			action.getScheduler().getLast().add(ir.createInstReturn(ir.createExprBool(true)));
		}

		Goto stGoto = DpnFactory.eINSTANCE.createGoto();
		stGoto.setTarget(state);
		IrUtil.getLast(action.getBody().getBlocks()).add(stGoto);

		Actor actor = (Actor) fsm.eContainer();
		actor.getActions().add(action);
		// a state can hold several actions (the stall watchdog): keep their names apart
		Actor owner = (Actor) fsm.eContainer();
		String suffix = "_hold";
		String holdPrefix = "action_" + state.getName() + "_hold";
		long taken = owner.getActions().stream()
				.filter(a -> a.getBody().getName() != null && a.getBody().getName().startsWith(holdPrefix))
				.count();
		suffix = taken == 0 ? "_hold" : "_hold_" + (taken + 1);
		action.getBody().setName("action_" + state.getName() + suffix);
		action.getCombinational().setName("comb_" + state.getName() + suffix);
		action.getScheduler().setName("isSchedulable_" + action.getBody().getName());

		Transition transition = df.createTransition(state, state);
		fsm.add(transition);
		transition.setAction(action);
	}

	FSM createFsm(Instance instance) {
		FSM fsm = df.createFSM();
		((Actor) instance.getEntity()).setFsm(fsm);

		State state = df.createState("s0");
		fsm.add(state);
		fsm.setInitialState(state);

		return fsm;
	}

	/**
	 * Creates an instance of a newly-created actor using the given name, and adds it to the dpn.
	 * 
	 * @param dpn
	 *            wrapper DPN
	 * @param name
	 *            name of the instance to create
	 * @return the new instance
	 */
	Instance createInstance(DPN dpn, String name, String clock) {
		Actor actor = df.createActor();
		actor.setName(dpn.getPackage() + "." + dpn.getSimpleName() + "_" + name);
		actor.setFileName(dpn.getFileName());

		// set actor properties
		actor.setProperties(obj(PROP_CLOCKS, array(DEFAULT_CLOCK), PROP_RESETS,
				array(obj(PROP_TYPE, RESET_ASYNCHRONOUS, PROP_ACTIVE, ACTIVE_LOW, PROP_NAME, "reset_n")),
				PROP_SYNTHETIC, true));

		Instance instance = df.createInstance(name, actor);
		dpn.add(instance);

		// set instance properties
		instance.setProperties(obj(PROP_CLOCKS, obj("clock", clock), PROP_RESETS, obj("reset_n", "reset_n")));

		return instance;
	}

	Expression getExpression(Type target, JsonPrimitive primitive) {
		// Coerce the literal to the PORT's type so the generated stimulus-store
		// and expected-compare stay same-typed. A bool port written/checked with
		// numeric 0/1 vectors (the shape an LLM naturally writes for a flag), or an
		// int port with true/false, would otherwise build a mixed bool/int
		// comparison — which has no common type and NPEs the bytecode compiler.
		boolean targetIsBool = target != null && target.isBool();
		boolean targetIsInt = target != null && target.isInt();
		Expression expr;
		if (primitive.isBoolean()) {
			boolean b = primitive.getAsBoolean();
			expr = targetIsInt
					? ir.createExprInt(b ? BigInteger.ONE : BigInteger.ZERO)
					: ir.createExprBool(b);
		} else if (primitive.isNumber()) {
			expr = targetIsBool
					? ir.createExprBool(primitive.getAsBigInteger().signum() != 0)
					: ir.createExprInt(primitive.getAsBigInteger());
		} else if (primitive.isString()) {
			expr = ir.createExprString(primitive.getAsString());
		} else {
			return null;
		}

		return expr;
	}
}
