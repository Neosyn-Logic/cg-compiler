/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler.passes;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.ActorTransformer;
import com.neosyn.cg.internal.compiler.BareRereadCheck;
import com.neosyn.cg.internal.compiler.CombinationalForwardCheck;
import com.neosyn.cg.internal.compiler.FramedLastCheck;
import com.neosyn.cg.internal.compiler.FunctionTransformer;
import com.neosyn.cg.internal.compiler.IrFinding;
import com.neosyn.cg.internal.compiler.PushInputMissedCheck;
import com.neosyn.cg.internal.compiler.TaskShape;
import com.neosyn.cg.internal.scheduler.CombinationalScheduler;
import com.neosyn.cg.internal.scheduler.CycleScheduler;
import com.neosyn.cg.internal.scheduler.IfScheduler;
import com.neosyn.cg.internal.scheduler.Schedule;
import com.neosyn.cg.internal.scheduler.experimental.ExperimentalScheduler;
import com.neosyn.cg.validation.WarningAllow;
import com.neosyn.core.transformations.ProcedureTransformation;
import com.neosyn.core.transformations.SchedulerTransformation;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.dpn.Unit;
import com.neosyn.models.ir.transform.StoreOnceTransformation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/**
 * The AST-to-IR pass chain for one task or bundle: scheduler choice, lowering, the checks that need
 * the lowered actor, and the post-passes. {@link com.neosyn.cg.generator.CgGenerator} (the test suite's path)
 * and the LSP's
 * {@code TransformationHandler} (the shipped jar) both call it, so the two paths cannot drift apart: the
 * checks and the order in which the scheduler is chosen are the same for both.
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
	 * what the editor shows in place.
	 */
	public static void transformTask(IInstantiator instantiator, Task task, Actor actor,
			Consumer<String> warnings, Consumer<IrFinding> findings) {
		// A re-run starts from a clean actor.
		actor.getActions().clear();
		actor.setFsm(null);
		Schedule.forgetReadsAfterWrite(actor);

		transformConstantFunctions(instantiator, actor, CgUtil.getVariables(task));

		// The scheduler decides the cycles; a combinational task has none.
		boolean combinational = TaskShape.isCombinational(actor);
		scheduleTask(instantiator, task, actor, combinational);

		// Taken before ActorTransformer empties the transitions' bodies.
		Map<Transition, Set<Port>> guardedReads = combinational ? Map.of() : PushInputMissedCheck.guardedReads(actor);

		ActorTransformer actorTransformer = new ActorTransformer(instantiator, actor);
		actorTransformer.visit();

		// The checks need the lowered actor and must run before the post-passes rewrite it.
		Reporter reporter = new Reporter(task, warnings, findings);
		checkTask(task, actor, combinational, guardedReads, reporter);

		postProcess(actor, combinational, actorTransformer);
	}

	/** Runs the scheduler that fits the task: experimental on request, combinational, or cycle + if. */
	private static void scheduleTask(IInstantiator instantiator, Task task, Actor actor, boolean combinational) {
		Variable setup = TaskShape.setup(task);
		Variable loop = TaskShape.loop(task);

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
	}

	/** Sends each warning to the plain-text consumer and, with its code, to the findings consumer. */
	private static final class Reporter {
		private final Consumer<String> warnings;
		private final Consumer<IrFinding> findings;

		private final Task task;

		Reporter(Task task, Consumer<String> warnings, Consumer<IrFinding> findings) {
			this.task = task;
			this.warnings = warnings;
			this.findings = findings;
		}

		void report(String text, String code) {
			report(new IrFinding(text, code, null));
		}

		void report(IrFinding finding) {
			// These warnings come after validation, so their cg-allow is read here.
			if (WarningAllow.nameOf(finding.code) != null
					&& WarningAllow.isAllowedAt(WarningAllow.pragmas(task), finding.code, finding.line)) {
				return;
			}
			warnings.accept(finding.text);
			findings.accept(finding);
		}
	}

	/** Runs the warnings that need the lowered actor: re-reads, stale {@code last}, forwards, push inputs. */
	private static void checkTask(Task task, Actor actor, boolean combinational,
			Map<Transition, Set<Port>> guardedReads, Reporter reporter) {
		// A bare port read again in the same pass takes a clock (a warning, not an error).
		// Not in a combinational task: its one action holds every arm (the 8088 ALU reads `op1` once
		// per arm of an if/else chain), and no clock starts there.
		if (!combinational) {
			for (String w : BareRereadCheck.rereads(actor)) {
				reporter.report(w, "T282");
			}
		}

		// `din.last` outside the cycle of a read of `din` reads a stale wire.
		for (String w : FramedLastCheck.lastOutsideRead(actor)) {
			reporter.report(w, "T58");
		}

		if (combinational) {
			// A combinational task's actions fire every cycle -- an unguarded forward of a
			// handshaked input presents its output as valid every cycle (what killed the MAC receive path).
			for (String w : CombinationalForwardCheck.unguardedForwards(actor)) {
				reporter.report(w, "T160");
			}
		} else {
			checkPushInputs(task, actor, guardedReads, reporter);
		}
	}

	/** Warns about push inputs a loop() reads in only some of its cycles. */
	private static void checkPushInputs(Task task, Actor actor, Map<Transition, Set<Port>> guardedReads,
			Reporter reporter) {
		// A port written at several places splits loop() over several cycles; a push
		// input read in only some of them loses what is sent in the others.
		List<IrFinding> splitWrites = PushInputMissedCheck.findings(actor, guardedReads);
		for (IrFinding f : splitWrites) {
			reporter.report(f);
		}

		// A push input the task reads in only some cycles of its loop. The harness
		// of a `test:` block gets the one-line note (it adds it to its failure lines); the editor
		// gets a warning when the input has a test vector.
		Map<Port, int[]> reads = PushInputMissedCheck.loopReads(actor, guardedReads);
		if (reads.isEmpty()) {
			return;
		}
		JsonObject notes = new JsonObject();
		for (Map.Entry<Port, int[]> e : reads.entrySet()) {
			notes.addProperty(e.getKey().getName(),
					PushInputMissedCheck.note(e.getKey().getName(), e.getValue()[0], e.getValue()[1]));
		}
		actor.getProperties().add(PushInputMissedCheck.PROP_PUSH_READS, notes);
		for (IrFinding f : PushInputMissedCheck.testFindings(actor, reads, splitWrites, port -> readLine(task, port))) {
			reporter.report(f);
		}
	}

	/** Names the procedures, then runs the IR passes the back ends rely on. */
	private static void postProcess(Actor actor, boolean combinational, ActorTransformer actorTransformer) {
		// FsmBeautifier names the procedures ("comb_s0", "isSchedulable_s0") the bytecode compiler needs
		new FsmBeautifier().visit(actor);

		if (combinational) {
			new CombinationalVisitor().visit(actor);
			// the HDL printers see hasFsm=false and print the actions directly
			actor.setFsm(null);
			return;
		}

		// locals used over more than one cycle become state variables
		new VariablePromoter(actor.getVariables(), actorTransformer.getDeclarationCopies()).visit(actor);
		new ProcedureTransformation(new LoadStoreReplacer()).doSwitch(actor);
		new CombinationalVisitor().visit(actor);
		new SchedulerTransformation(new StoreOnceTransformation()).doSwitch(actor);
		// Forward the stores into the scheduler's own array copies BEFORE they go
		new SchedulerTransformation(new SchedulerArrayForwarder()).doSwitch(actor);
		new SchedulerTransformation(new SideEffectRemover()).doSwitch(actor);
	}

	private static void transformConstantFunctions(IInstantiator instantiator, Entity entity,
			Iterable<Variable> variables) {
		for (Variable variable : variables) {
			if (CgUtil.isFunctionConstant(variable)) {
				new FunctionTransformer(instantiator, entity).doSwitch(variable);
			}
		}
	}

	/** The line of the first read of the input {@code port} in {@code task}, else of its loop(). */
	private static int readLine(Task task, String port) {
		for (ExpressionVariable e : EcoreUtil2.eAllOfType(task, ExpressionVariable.class)) {
			if (isReadOf(e, port)) {
				INode n = NodeModelUtils.findActualNodeFor(e);
				if (n != null) {
					return n.getStartLine();
				}
			}
		}
		Variable loop = TaskShape.loop(task);
		INode n = loop == null ? null : NodeModelUtils.findActualNodeFor(loop);
		return n == null ? 1 : n.getStartLine();
	}

	/** Returns whether {@code e} is the expression {@code port.read}. */
	private static boolean isReadOf(ExpressionVariable e, String port) {
		boolean isRead = "read".equals(e.getPropertyName());
		boolean hasSource = e.getSource() != null && e.getSource().getVariable() != null;
		return isRead && hasSource && port.equals(e.getSource().getVariable().getName());
	}
}
