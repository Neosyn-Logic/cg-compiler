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
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;
import com.neosyn.models.util.EcoreHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Which output {@code ready} signals a task's combinational process reads. {@link AddReadyAssignments}
 * builds that process from it and {@link ReadyLoopFinder} looks for loops with it, so the HDL and the
 * check cannot disagree.
 *
 * <p>The process is ONE block that drives the {@code ready} of every input, so a signal it reads in any
 * state reaches all of them.
 */
final class ReadyDependency {

	private ReadyDependency() {
	}

	/**
	 * The stream outputs whose slot must be free before {@code action} takes an input. A held producer
	 * (one stream output, on a direct held link) waits on it in every action that writes a synchronous
	 * output; any task waits on the stream outputs the action writes.
	 */
	static List<Port> outputsWaitedFor(Actor actor, Action action) {
		List<Port> readyOutputs = readyOutputs(actor);
		boolean held = StreamLinkMarker.isDirectHeldProducer(actor, readyOutputs);
		boolean waitsForAll = held && StreamLinkMarker.writesSyncOutput(action);

		List<Port> waited = new ArrayList<>();
		for (Port out : readyOutputs) {
			if (waitsForAll || action.getOutputPattern().getPorts().contains(out)) {
				waited.add(out);
			}
		}
		return waited;
	}

	/**
	 * True when the combinational process of {@code actor} reads the {@code ready} of {@code out}: an
	 * action that takes a stream input waits for it, or a guard or the process itself tests it
	 * ({@code out.ready()}). To be asked of the task as compiled, before the HDL transformations.
	 */
	static boolean processReads(Actor actor, Port out) {
		Set<Port> guarded = GuardedStreamReady.guardedPorts(actor);
		for (Action action : actor.getActions()) {
			if (takesStreamInput(action, guarded) && hasPortNamed(outputsWaitedFor(actor, action), out.getName())) {
				return true;
			}
			if (loads(action.getScheduler(), out) || loads(action.getCombinational(), out)) {
				return true;
			}
		}
		return false;
	}

	/** True when {@code action} consumes a stream input, listed in its pattern or read inside an {@code if}. */
	private static boolean takesStreamInput(Action action, Set<Port> guarded) {
		for (Port port : action.getInputPattern().getPorts()) {
			if (port.getInterface().isSyncReady()) {
				return true;
			}
		}
		for (Port port : guarded) {
			if (uses(action.getBody(), port)) {
				return true;
			}
		}
		return false;
	}

	/** True when {@code procedure} loads the {@code ready} signal of the output {@code out}. */
	private static boolean loads(Procedure procedure, Port out) {
		return !out.getAdditionalInputs().isEmpty() && uses(procedure, out.getAdditionalInputs().get(0));
	}

	/** True when {@code procedure} reads {@code variable}, as a load or inside an expression. */
	private static boolean uses(Procedure procedure, Var variable) {
		if (procedure == null) {
			return false;
		}
		for (InstLoad load : EcoreHelper.getObjects(procedure, InstLoad.class)) {
			if (load.getSource().getVariable() == variable) {
				return true;
			}
		}
		for (ExprVar expression : EcoreHelper.getObjects(procedure, ExprVar.class)) {
			if (expression.getUse().getVariable() == variable) {
				return true;
			}
		}
		return false;
	}

	/** The stream outputs of {@code actor}, in declaration order. */
	private static List<Port> readyOutputs(Actor actor) {
		List<Port> ports = new ArrayList<>();
		DpnFactory.eINSTANCE.getReadyPorts(actor.getOutputs()).forEach(ports::add);
		return ports;
	}

	private static boolean hasPortNamed(List<Port> ports, String name) {
		for (Port port : ports) {
			if (name.equals(port.getName())) {
				return true;
			}
		}
		return false;
	}
}
