/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgPackage;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.CommentTranslator;
import com.neosyn.cg.internal.compiler.passes.IrPassChain;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Unit;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * Handles transformation of C⏚ AST to IR (Intermediate Representation).
 * This includes scheduling and code generation for tasks, networks, and bundles.
 */
public class TransformationHandler {

	private final IInstantiator instantiator;

	// Track transformed actors to prevent re-transformation
	private final Set<String> transformedActorNames = new HashSet<>();

	/**
	 * The actor each name was transformed as, this run. A file compiled after the
	 * one that holds a task sees its own copy of that task, skipped as already transformed -- ports,
	 * no actions -- so the request/reply check took a peer from another file for one that never
	 * answers and stayed silent. It reads the transformed one instead ({@link #bodyOf}).
	 */
	private final Map<String, Actor> transformedActors = new HashMap<>();

	// Transform errors collected this run (entity name included) so the caller
	// can surface them instead of losing them to stderr — see IrGenerationHandler.
	private final List<String> transformErrors = new ArrayList<>();

	/**
	 * Names of the entities whose transform threw, so a later pass can SKIP them rather
	 * than emit them. A failed transform leaves the actor half-built: the HDL backend
	 * happily prints it as a module with the right ports and a body that drives nothing,
	 * which elaborates and synthesises and computes nothing (the same shape as a SHA256 step once
	 * had). Carried as names, not parsed back out of the
	 * message strings.
	 */
	private final Set<String> failedEntityNames = new HashSet<>();

	/**
	 * IR-chain warnings of this run, with position and quick fix, for generateIR's result;
	 * keyed so a task transformed once per specialization reports each warning once.
	 */
	private final Map<String, IrWarning> irWarnings = new LinkedHashMap<>();

	private final RequestReplyCheck requestReplyCheck;

	public List<IrWarning> getIrWarnings() {
		return new ArrayList<>(irWarnings.values());
	}

	public List<String> getTransformErrors() {
		return transformErrors;
	}

	/** Entities whose transform threw this run. See {@link #failedEntityNames}. */
	public Set<String> getFailedEntityNames() {
		return failedEntityNames;
	}

	/** Forgets the errors and pending request-reply checks of the previous run. */
	public void clearTransformErrors() {
		transformErrors.clear();
		pendingRequestReplyChecks.clear();
		failedEntityNames.clear();
		irWarnings.clear();
	}

	/**
	 * Non-null while generate holds the transform CRASH lines back until its blocking check has
	 * run. Generate must build IR BEFORE that check (validating first breaks cross-file
	 * resolution: 16 census failures), so a crash on code the front end then refuses
	 * (a bool added into a u4) used to be printed FIRST, ahead of the real errors. The deadlock
	 * error is a finding of its own, not a crash, and is still printed at once.
	 */
	private List<String> heldPrints;

	/** Hold the transform crash lines instead of printing them; see {@link #heldPrints}. */
	public void holdPrints() {
		heldPrints = new ArrayList<>();
	}

	/**
	 * True while simulate holds the crash lines across its WHOLE run. Simulate builds
	 * the IR of the project with no target file, so the IR handler's own hold never applies, and it
	 * validates the named file only afterwards: a crash on code that check then refuses (a variable
	 * shift inside a ternary) was printed ahead of the real error. While the caller holds, a release
	 * from inside the IR handler keeps (true) or drops (false) the lines but never prints them.
	 */
	private boolean callerHold;

	/** Simulate's hold, released by {@link #releaseForCaller}; see {@link #callerHold}. */
	public void holdForCaller() {
		callerHold = true;
		if (heldPrints == null) {
			heldPrints = new ArrayList<>();
		}
	}

	/** End simulate's hold: print the held lines, or drop them (it refused the run). */
	public void releaseForCaller(boolean print) {
		callerHold = false;
		releasePrints(print);
	}

	/** Stop holding: print the held lines, or drop them (the run is refused for blocking errors). */
	public void releasePrints(boolean print) {
		if (callerHold) {
			if (!print && heldPrints != null) {
				for (String line : heldPrints) {
					ServerUtils.debugLog("[Transform] not printed (blocking errors refused the run): " + line);
				}
				heldPrints.clear();
			}
			return;
		}
		List<String> held = heldPrints;
		heldPrints = null;
		if (held == null) {
			return;
		}
		for (String line : held) {
			if (print) {
				Diagnostics.print(line);
			} else {
				ServerUtils.debugLog("[Transform] not printed (blocking errors refused the run): " + line);
			}
		}
	}

	private void printError(String line) {
		if (heldPrints != null) {
			heldPrints.add(line);
		} else {
			Diagnostics.print(line);
		}
	}

	/** Creates a handler that instantiates entities with the given instantiator. */
	public TransformationHandler(IInstantiator instantiator) {
		this.instantiator = instantiator;
		this.requestReplyCheck = new RequestReplyCheck(new RequestReplyWalk(this::bodyOf), transformErrors,
				irWarnings, failedEntityNames);
	}

	/**
	 * Clear tracking state for fresh transformation.
	 */
	public void clearTrackingState() {
		transformedActorNames.clear();
		transformedActors.clear();
	}

	/**
	 * Transform all entities in a module.
	 */
	public void transformModule(Module module) {
		ServerUtils.debugLog("[Transform] transformModule() called");

		// Do not transform a source the front end has ALREADY rejected. The parser or linker already said
		// precisely what is wrong, with a file and a line; running the IR pipeline anyway hits the wreckage
		// (a null-named port, a branch with no body, an unresolved reference) and prints a crash naming the
		// compiler's own internals ABOVE the real diagnostic. `generate` and `simulate` refuse such a file
		// anyway, so nothing downstream wants this IR. Not silent to the developer: it is logged. Validation
		// runs through ValidationHelper on a separate path, so the @Check findings are unaffected.
		Resource res = module.eResource();
		if (res != null && !res.getErrors().isEmpty()) {
			ServerUtils.debugLog("[Transform] SKIPPED: " + res.getErrors().size()
					+ " unresolved error(s) in " + res.getURI()
					+ " — the front end already reported them; transforming a broken"
					+ " source only produces a second, misleading error.");
			return;
		}

		// Translate comments
		new CommentTranslator(instantiator).doSwitch(module);

		for (CgEntity cxEntity : module.getEntities()) {
			ServerUtils.debugLog("[Transform] Processing entity: " + cxEntity.getName());

			instantiator.forEachMapping(cxEntity, entity -> transformEntity(cxEntity, entity));
		}

		// Also transform every specialization created during this transform. A
		// specialization is filed under its TEMPLATE cx entity, so a cross-file
		// specialization (e.g. LoadKey specialized from a parameterized Expander in
		// another file) is keyed under a template NOT in this module, and the loop above
		// never reaches it -- leaving the specialized actor with ports but NO compiled
		// BODY, so at simulation it never fires and the design deadlocks. Dispatch on the
		// TEMPLATE's kind, exactly as the module loop does; transformTask's
		// already-transformed guard makes this idempotent for same-module specializations.
		// Mirrors the specialization serialization pass in IrGenerationHandler.
		instantiator.forEachSpecialization(this::transformEntity);

		// ...and the comments of their own files (otherwise the header of an inline
		// task's HDL depended on which file instantiating its network was compiled last).
		new CommentTranslator(instantiator).translateSpecializations();

		ServerUtils.debugLog("[Transform] transformModule() completed");
	}

	/**
	 * Transforms one IR entity using its source Cx entity to pick the pipeline.
	 */
	private void transformEntity(CgEntity cxEntity, Entity entity) {
		if (entity == null) {
			ServerUtils.debugLog("[Transform] Entity mapping is null, skipping");
			return;
		}

		switch (cxEntity.eClass().getClassifierID()) {
			case CgPackage.BUNDLE:
				transformBundle((Bundle) cxEntity, (Unit) entity);
				break;

			case CgPackage.NETWORK:
				transformNetwork((Network) cxEntity, (DPN) entity);
				break;

			case CgPackage.TASK:
				transformTask((Task) cxEntity, (Actor) entity);
				break;

			default:
				// Anything else (an enum, a type) has no IR of its own.
				break;
		}
	}

	/**
	 * Transform a bundle to a unit.
	 */
	public void transformBundle(Bundle bundle, Unit unit) {
		ServerUtils.debugLog("[Transform] transformBundle: " + bundle.getName());
		IrPassChain.transformBundle(instantiator, bundle, unit);
	}

	/**
	 * Transform inner tasks of a network.
	 */
	public void transformNetwork(Network network, DPN dpn) {
		ServerUtils.debugLog("[Transform] transformNetwork: " + network.getName());
		List<Instance> inner = new ArrayList<>();
		for (Inst inst : network.getInstances()) {
			Task task = inst.getTask();
			if (task != null) {
				Instance instance = instantiator.getMapping(dpn, inst);
				if (instance != null && instance.getEntity() instanceof Actor) {
					Actor actor = (Actor) instance.getEntity();
					transformTask(task, actor);
					inner.add(instance);
				}
			}
		}
		// after ALL tasks are scheduled: the check needs the peer's actions too -- and the peer may
		// be a task of another file, or inside a sub-network, transformed later in the run (checked
		// here, such a peer was never seen to answer). The caller runs the checks
		// once every file is transformed (runPendingRequestReplyChecks).
		for (Instance instance : inner) {
			pendingRequestReplyChecks.add(new PendingCheck(dpn, instance));
		}
	}

	/** The request/reply checks of this run, made once every file is transformed. */
	private final List<PendingCheck> pendingRequestReplyChecks = new ArrayList<>();

	/** A task of a network whose request/reply check waits for the whole run to be transformed. */
	private static final class PendingCheck {
		final DPN network;
		final Instance instance;

		PendingCheck(DPN network, Instance instance) {
			this.network = network;
			this.instance = instance;
		}
	}

	/** Run the request/reply checks recorded since the last call; after the run's last transformModule. */
	public void runPendingRequestReplyChecks() {
		List<PendingCheck> pending = new ArrayList<>(pendingRequestReplyChecks);
		pendingRequestReplyChecks.clear();
		for (PendingCheck check : pending) {
			requestReplyCheck.check(check.network, check.instance, (Actor) check.instance.getEntity());
		}
	}

	/**
	 * {@code actor}, or, when this copy was skipped as already transformed (no actions), the actor
	 * its name was transformed as -- see {@link #transformedActors}.
	 */
	private Actor bodyOf(Actor actor) {
		if (!actor.getActions().isEmpty()) {
			return actor;
		}
		Actor done = transformedActors.get(actor.getName());
		return done != null && !done.getActions().isEmpty() ? done : actor;
	}

	/**
	 * Transform a task to an actor through {@link IrPassChain} (the chain the test suite's
	 * CgGenerator runs too), once per actor per run; a crash is recorded, not thrown.
	 */
	public void transformTask(Task task, Actor actor) {
		String actorName = actor.getName();
		ServerUtils.debugLog("[Transform] transformTask: " + task.getName() + " -> " + actorName);

		// Skip if already transformed
		if (transformedActorNames.contains(actorName)) {
			ServerUtils.debugLog("[Transform]   SKIPPING (already transformed): " + actorName);
			return;
		}
		transformedActorNames.add(actorName);
		transformedActors.put(actorName, actor);

		try {
			String uri = task.eResource() == null || task.eResource().getURI() == null ? null
					: task.eResource().getURI().toString();
			IrPassChain.transformTask(instantiator, task, actor, Diagnostics::warning, finding -> {
				if (uri != null) {
					IrWarning w = IrWarning.of(uri, finding);
					irWarnings.putIfAbsent(w.key(), w);
				}
			});
			ServerUtils.debugLog("[Transform]   Completed: " + actor.getActions().size() + " actions, "
					+ countInstructions(actor) + " instructions for " + actorName);

		} catch (Exception e) {
			StringWriter sw = new StringWriter();
			e.printStackTrace(new PrintWriter(sw));
			ServerUtils.debugLog("[Transform] ERROR transforming " + actorName + ": " + e.getClass().getName()
					+ ": " + e.getMessage() + "\n" + sw.toString());
			// Surface failures the way the LSP / CLI user actually sees them.
			// Without this, IR-gen NPEs silently produce malformed .ir files
			// and the downstream HDL pass drops the entity without telling anyone.
			transformErrors.add("Transform error in " + actorName + ": "
					+ e.getClass().getSimpleName() + " — " + e.getMessage());
			failedEntityNames.add(actorName);
			// a source with a syntax or link error already blocks the build, and a
			// half-parsed entity makes the transform fail in ways that say nothing about the
			// source ("Port not found for variable"). Printed first, that line hid the real
			// errors from a reader and from a model repairing its code. Keep it recorded, print
			// it only when the sources are clean -- then it IS the news.
			if (!hasParseOrLinkErrors(task)) {
				printError("Transform error in " + actorName + ": "
						+ e.getClass().getSimpleName() + " — " + e.getMessage()
						+ " (for the stack trace, re-run with -Dneosyn.debug.ir=true: it is written to "
						+ "~/neosyn-ir-debug.log)");
			}
		}
	}

	private static boolean hasParseOrLinkErrors(EObject object) {
		Resource r = object.eResource();
		if (r == null || r.getResourceSet() == null) {
			return false;
		}
		for (Resource each : r.getResourceSet().getResources()) {
			if (!each.getErrors().isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Count total instructions across all action body procedures.
	 */
	private int countInstructions(Actor actor) {
		int total = 0;
		for (Action action : actor.getActions()) {
			total += instructionsIn(action.getBody().getBlocks());
			total += instructionsIn(action.getScheduler().getBlocks());
		}
		return total;
	}

	/** Counts the instructions of the basic blocks among {@code blocks}. */
	private static int instructionsIn(List<Block> blocks) {
		int total = 0;
		for (Block block : blocks) {
			if (block instanceof BlockBasic) {
				total += ((BlockBasic) block).getInstructions().size();
			}
		}
		return total;
	}
}
