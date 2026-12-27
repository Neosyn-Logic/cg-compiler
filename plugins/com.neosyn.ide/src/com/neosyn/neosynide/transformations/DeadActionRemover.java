/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import static com.neosyn.models.util.SwitchUtil.DONE;

import com.neosyn.core.transformations.Transformation;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.List;

/**
 * Removes every action whose guard is the constant {@code false}.
 *
 * <p>The if-scheduler develops a cycle into one action per combination of the arms of its
 * port-touching {@code if}s. Some combinations cannot happen: Rv32iCpu's opcode chain sets
 * {@code is_store} in its store arm only, and a later {@code if (is_store) { obs_addr.write(..); }}
 * crosses with every other arm. Once the guard has been through SSA and {@link CodeCleaner}, such
 * an action's scheduler is {@code return false;}, and every back end still printed its whole
 * body behind {@code if (1'b0)} / {@code elsif false}: 11 of Rv32iCpu's 23 actions, 5332 of its
 * 11330 Verilog lines, a full second copy of the single-cycle datapath.
 *
 * <p>Runs LAST in each pipeline, after the handshake passes, so no decision any other pass makes
 * (RAM ports, buffered inputs, ready flags) sees a different set of actions: the only change is
 * that an action that can never fire is not printed. An action whose guard is anything but the
 * literal {@code false} is kept.
 */
public class DeadActionRemover extends Transformation {

	/** Creates the transformation; it needs no visitor, it drops actions directly. */
	public DeadActionRemover() {
		super(null);
	}

	/** Whether this scheduler procedure is exactly {@code return false;}. */
	static boolean neverFires(Procedure scheduler) {
		if (scheduler == null || !scheduler.getLocals().isEmpty() || scheduler.getBlocks().size() != 1
				|| !(scheduler.getBlocks().get(0) instanceof BlockBasic)) {
			return false;
		}
		List<Instruction> insts = ((BlockBasic) scheduler.getBlocks().get(0)).getInstructions();
		return insts.size() == 1 && insts.get(0) instanceof InstReturn
				&& ConstantFolder.isFalse(((InstReturn) insts.get(0)).getValue());
	}

	@Override
	public Void caseActor(Actor actor) {
		List<Action> dead = new ArrayList<>();
		for (Action action : actor.getActions()) {
			if (neverFires(action.getScheduler())) {
				dead.add(action);
			}
		}
		if (dead.isEmpty()) {
			return DONE;
		}

		FSM fsm = actor.getFsm();
		if (fsm != null) {
			for (Transition transition : new ArrayList<>(fsm.getTransitions())) {
				if (dead.contains(transition.getAction())) {
					fsm.remove(transition);
				}
			}
		}
		actor.getActions().removeAll(dead);
		return DONE;
	}

}
