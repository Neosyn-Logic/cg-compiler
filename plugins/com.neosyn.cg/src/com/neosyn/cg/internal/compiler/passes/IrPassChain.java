/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler.passes;

import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import com.google.gson.JsonElement;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.ActorTransformer;
import com.neosyn.cg.internal.compiler.BareRereadCheck;
import com.neosyn.cg.internal.compiler.CombinationalForwardCheck;
import com.neosyn.cg.internal.compiler.FramedLastCheck;
import com.neosyn.cg.internal.compiler.PushInputMissedCheck;
import com.neosyn.cg.internal.compiler.FunctionTransformer;
import com.neosyn.cg.internal.compiler.IrFinding;
import com.neosyn.cg.internal.compiler.TaskShape;
import com.neosyn.cg.internal.scheduler.CombinationalScheduler;
import com.neosyn.cg.internal.scheduler.CycleScheduler;
import com.neosyn.cg.internal.scheduler.IfScheduler;
import com.neosyn.cg.internal.scheduler.Schedule;
import com.neosyn.cg.internal.scheduler.experimental.ExperimentalScheduler;
import com.neosyn.core.transformations.ProcedureTransformation;
import com.neosyn.core.transformations.SchedulerTransformation;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.dpn.Unit;
import com.neosyn.models.ir.transform.StoreOnceTransformation;

/**
 * The AST-to-IR pass chain for one task or bundle: scheduler choice, lowering, the checks that need
 * the lowered actor, and the post-passes. {@link com.neosyn.cg.generator.CgGenerator} (the test suite's path) and the LSP's
 * {@code TransformationHandler} (the shipped jar) both call it. Each used to carry its own copy, and
 * the copies drifted: the jar ran two checks the suite never did, and the two chose the scheduler in
 * a different order (REFACTOR 3.2; the jar's behaviour is the one kept here).
 */
public final class IrPassChain {

	private IrPassChain() {
	}

	/** Transforms {@code bundle}'s constant functions into procedures of {@code unit}. */
	public static void transformBundle(IInstantiator instantiator, Bundle bundle, Unit unit) {
		transformConstantFunctions(instantiator, unit, CgUtil.getVariables(bundle));
		new ProcedureTransformation(new LoadStoreReplacer()).doSwitch(unit);
	}

	/**
	 * Schedules and lowers {@code task} into {@code actor}, from a clean actor (a re-run starts over).
	 * Findings that do not stop the build go to {@code warnings}.
	 */
	public static void transformTask(IInstantiator instantiator, Task task, Actor actor,
			Consumer<String> warnings) {
		transformTask(instantiator, task, actor, warnings, finding -> {
		});
	}

	/**
	 * As {@link #transformTask(IInstantiator, Task, Actor, Consumer)}; every warning also goes to
	 * {@code findings} with its line, the code of its check and, when one is offered, a quick fix --
	 * what the editor shows in place (TRAPS T227).
	 */
	public static void transformTask(IInstantiator instantiator, Task task, Actor actor,
			Consumer<String> warnings, Consumer<IrFinding> findings) {
		actor.getActions().clear();
		actor.setFsm(null);
		Schedule.forgetReadsAfterWrite(actor);

		transformConstantFunctions(instantiator, actor, CgUtil.getVariables(task));

		Variable setup = TaskShape.setup(task);
		Variable loop = TaskShape.loop(task);
		boolean combinational = TaskShape.isCombinational(actor);

		JsonElement schedulerProp = actor.getProperties().get("scheduler");
		if (schedulerProp != null && "experimental".equals(schedulerProp.getAsString())) {
			new ExperimentalScheduler(instantiator, actor).schedule(setup, loop);
		} else if (combinational) {
			// one action, no FSM complexity (a temporary FSM keeps the infrastructure working)
			new CombinationalScheduler(instantiator, actor).schedule(setup, loop);
		} else {
			new CycleScheduler(instantiator, actor).schedule(setup, loop);
			new IfScheduler(instantiator, actor).visit();
		}

		// T45 option C: taken before ActorTransformer empties the transitions' bodies
		Map<Transition, Set<Port>> guardedReads = combinational ? Map.of() : PushInputMissedCheck.guardedReads(actor);

		ActorTransformer actorTransformer = new ActorTransformer(instantiator, actor);
		actorTransformer.visit();

		// TRAPS T282: a bare port read again in the same pass takes a clock (decision 11-19: warn).
		// Not in a combinational task: its one action holds every arm (the 8088 ALU reads `op1` once
		// per arm of an if/else chain), and no clock starts there.
		if (!combinational) {
			for (String w : BareRereadCheck.rereads(actor)) {
				warnings.accept(w);
				findings.accept(new IrFinding(w, "T282", null));
			}
		}
		// TRAPS T58: `din.last` outside the cycle of a read of `din` reads a stale wire
		for (String w : FramedLastCheck.lastOutsideRead(actor)) {
			warnings.accept(w);
			findings.accept(new IrFinding(w, "T58", null));
		}
		// TRAPS T160: a combinational task's actions fire every cycle -- an unguarded forward of a
		// handshaked input presents its output as valid every cycle (what killed the MAC receive path, T158)
		if (combinational) {
			for (String w : CombinationalForwardCheck.unguardedForwards(actor)) {
				warnings.accept(w);
				findings.accept(new IrFinding(w, "T160", null));
			}
		} else {
			// TRAPS T227: a port written at several places splits loop() over several cycles; a push
			// input read in only some of them loses what is sent in the others
			for (IrFinding f : PushInputMissedCheck.findings(actor, guardedReads)) {
				warnings.accept(f.text);
				findings.accept(f);
			}
		}

		// FsmBeautifier names the procedures ("comb_s0", "isSchedulable_s0") the bytecode compiler needs
		new FsmBeautifier().visit(actor);
		if (combinational) {
			new CombinationalVisitor().visit(actor);
			// the HDL printers see hasFsm=false and print the actions directly
			actor.setFsm(null);
		} else {
			// locals used over more than one cycle become state variables
			new VariablePromoter(actor.getVariables(), actorTransformer.getDeclarationCopies()).visit(actor);
			new ProcedureTransformation(new LoadStoreReplacer()).doSwitch(actor);
			new CombinationalVisitor().visit(actor);
			new SchedulerTransformation(new StoreOnceTransformation()).doSwitch(actor);
			// T274: forward the stores into the scheduler's own array copies BEFORE they go
			new SchedulerTransformation(new SchedulerArrayForwarder()).doSwitch(actor);
			new SchedulerTransformation(new SideEffectRemover()).doSwitch(actor);
		}
	}

	private static void transformConstantFunctions(IInstantiator instantiator, Entity entity,
			Iterable<Variable> variables) {
		for (Variable variable : variables) {
			if (CgUtil.isFunctionConstant(variable)) {
				new FunctionTransformer(instantiator, entity).doSwitch(variable);
			}
		}
	}

}
