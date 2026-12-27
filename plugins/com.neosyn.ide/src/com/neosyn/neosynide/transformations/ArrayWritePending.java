/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Goto;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;
import com.neosyn.models.util.EcoreHelper;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;

/**
 * Works out where a write of a ported array can still be pending.
 *
 * <p>The bypass on a read is needed only where a write can be pending: {@code a_we} is 0 in a
 * cycle unless an action that writes the array fired in the cycle before (it is reset to 0, and
 * defaulted to 0 every cycle). So a read keeps it only when its action (the action whose body,
 * combinational part or guard holds the read) leaves a state that a writing action can enter. When
 * that cannot be told (no FSM: every action may fire every cycle; a read in a function; an action
 * on no transition; a transition without a target) the bypass stays.
 */
final class ArrayWritePending {

	private ArrayWritePending() {
	}

	/**
	 * The states the actor can be in, in the cycle right after an action that writes {@code array}
	 * fired: the only cycles in which its {@code a_we} can be 1. Null when that cannot be told, and
	 * then every read keeps its bypass.
	 *
	 * <p>An action that fires on a transition leaves the FSM where its body's {@code Goto}s put it
	 * (the Verilog printer prints them as {@code FSM <= ...}), or at the transition's target (what
	 * the VHDL printer assigns); both are counted. On a path through the body with no {@code Goto},
	 * the FSM keeps its state, so the transition's source counts too.
	 */
	static Set<State> statesAfterWrite(Actor actor, Var array) {
		if (!actor.hasFsm()) {
			// Every action may fire in every cycle.
			return null;
		}

		Set<State> after = Collections.newSetFromMap(new IdentityHashMap<>());
		for (Def def : array.getDefs()) {
			if (ArrayWriteQualifier.detached(def)) {
				continue;
			}
			Procedure procedure = EcoreHelper.getContainerOfType(def, Procedure.class);
			Action writer = ownerOf(actor, procedure);
			if (writer == null || writer.getBody() != procedure) {
				return null;
			}
			if (!addStatesAfter(actor.getFsm(), writer, after)) {
				return null;
			}
		}
		return after;
	}

	/** Adds the states {@code writer} can leave the FSM in; false when that cannot be told. */
	private static boolean addStatesAfter(FSM fsm, Action writer, Set<State> after) {
		boolean fires = false;
		for (Transition transition : fsm.getTransitions()) {
			if (transition.getAction() != writer) {
				continue;
			}
			fires = true;
			State source = transition.getSource();
			State target = transition.getTarget();
			if (source == null || target == null) {
				return false;
			}

			after.add(target);
			if (!alwaysGoes(writer.getBody().getBlocks()) || hasReturn(writer.getBody())) {
				after.add(source);
			}
			for (Iterator<EObject> it = writer.getBody().eAllContents(); it.hasNext();) {
				if (it.next() instanceof Goto gotoInst) {
					after.add(gotoInst.getTarget() == null ? source : gotoInst.getTarget());
				}
			}
		}
		// Not on any transition: nothing to reason about, keep every bypass.
		return fires;
	}

	/**
	 * Whether a write can be pending in the cycle {@code load} runs: true unless the load belongs to
	 * an action (its body, combinational part or guard) whose every transition leaves a state that
	 * is not in {@code pending}.
	 */
	static boolean writeCanBePending(Actor actor, Set<State> pending, InstLoad load) {
		if (pending == null) {
			return true;
		}
		Action reader = ownerOf(actor, EcoreHelper.getContainerOfType(load, Procedure.class));
		if (reader == null) {
			// A function: it can be called from anywhere.
			return true;
		}

		boolean fires = false;
		for (Transition transition : actor.getFsm().getTransitions()) {
			if (transition.getAction() == reader) {
				fires = true;
				if (transition.getSource() == null || pending.contains(transition.getSource())) {
					return true;
				}
			}
		}
		return !fires;
	}

	/** The action whose body, combinational part or scheduler is {@code procedure}; else null. */
	private static Action ownerOf(Actor actor, Procedure procedure) {
		if (procedure == null) {
			return null;
		}
		for (Action action : actor.getActions()) {
			if (action.getBody() == procedure || action.getCombinational() == procedure
					|| action.getScheduler() == procedure) {
				return action;
			}
		}
		return null;
	}

	/** True when every path through {@code blocks} runs a {@code Goto}. */
	private static boolean alwaysGoes(List<Block> blocks) {
		for (Block block : blocks) {
			if (block instanceof BlockBasic basic) {
				if (hasGoto(basic)) {
					return true;
				}
			} else if (block instanceof BlockIf blockIf) {
				if (ifAlwaysGoes(blockIf)) {
					return true;
				}
			} else if (block instanceof BlockWhile blockWhile) {
				if (blockWhile.getJoinBlock() != null && hasGoto(blockWhile.getJoinBlock())) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean ifAlwaysGoes(BlockIf blockIf) {
		boolean bothArms = alwaysGoes(blockIf.getThenBlocks()) && alwaysGoes(blockIf.getElseBlocks());
		boolean joinGoes = blockIf.getJoinBlock() != null && hasGoto(blockIf.getJoinBlock());
		return bothArms || joinGoes;
	}

	private static boolean hasGoto(BlockBasic block) {
		for (Instruction inst : block.getInstructions()) {
			if (inst instanceof Goto) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasReturn(Procedure procedure) {
		for (Iterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			if (it.next() instanceof InstReturn) {
				return true;
			}
		}
		return false;
	}
}
