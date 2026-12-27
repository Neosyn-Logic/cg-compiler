/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.CgConstants.NAME_LOOP;
import static com.neosyn.cg.CgConstants.NAME_SETUP;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.ActorTransformer;
import com.neosyn.cg.internal.compiler.passes.CombinationalVisitor;
import com.neosyn.cg.internal.compiler.passes.FsmBeautifier;
import com.neosyn.cg.internal.scheduler.CycleScheduler;
import com.neosyn.cg.internal.scheduler.IfScheduler;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.Procedure;
import org.eclipse.xtext.testing.util.ParseHelper;

/** Runs a task through the scheduler and transformer passes the way the generator does, for the scheduler tests. */
final class SchedulerPipeline {

	private SchedulerPipeline() {
	}

	/** The IR entity the instantiator mapped a source entity to. */
	static Entity irEntity(IInstantiator instantiator, CgEntity cxEntity) {
		Entity[] holder = { null };
		instantiator.forEachMapping(cxEntity, entity -> holder[0] = entity);
		return holder[0];
	}

	/** Runs the full synchronous transformation pipeline on a task. */
	static void transformTask(IInstantiator instantiator, Actor actor, Task task) {
		Variable setup = null;
		Variable loop = null;
		for (Variable function : CgUtil.getFunctions(task)) {
			String name = function.getName();
			if (NAME_SETUP.equals(name)) {
				setup = function;
			} else if (NAME_LOOP.equals(name)) {
				loop = function;
			}
		}

		// The passes depend on each other: schedule, develop the ifs, build actions, then tidy the FSM.
		new CycleScheduler(instantiator, actor).schedule(setup, loop);
		new IfScheduler(instantiator, actor).visit();
		new ActorTransformer(instantiator, actor).visit();
		new FsmBeautifier().visit(actor);
		new CombinationalVisitor().visit(actor);
	}

	/** Parses, instantiates and transforms a single-task module, and returns its actor. */
	static Actor parseAndTransform(ParseHelper<Module> parseHelper, IInstantiator instantiator, String source)
			throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(),
				module.eResource().getErrors().isEmpty());

		CgEntity cxEntity = module.getEntities().get(0);
		assertTrue("Should be a Task", cxEntity instanceof Task);

		instantiator.update(module);
		Entity entity = irEntity(instantiator, cxEntity);
		assertNotNull("Entity should exist", entity);
		assertTrue("Should be an Actor", entity instanceof Actor);
		Actor actor = (Actor) entity;

		transformTask(instantiator, actor, (Task) cxEntity);
		return actor;
	}

	/** Asserts that every action procedure has a non-empty name where it has one (bytecode needs them). */
	static void assertNamesNotEmpty(Actor actor) {
		for (Action action : actor.getActions()) {
			Procedure sched = action.getScheduler();
			Procedure body = action.getBody();
			if (sched != null && sched.getName() != null) {
				assertFalse("Scheduler name should not be empty", sched.getName().isEmpty());
			}
			if (body != null && body.getName() != null) {
				assertFalse("Body name should not be empty", body.getName().isEmpty());
			}
		}
	}

	/** Asserts that every action procedure has a name and that it is not empty (bytecode needs them). */
	static void assertNamesPresent(Actor actor) {
		for (Action action : actor.getActions()) {
			Procedure sched = action.getScheduler();
			Procedure body = action.getBody();
			if (sched != null) {
				assertNotNull("Scheduler name should not be null", sched.getName());
				assertFalse("Scheduler name should not be empty", sched.getName().isEmpty());
			}
			if (body != null) {
				assertNotNull("Body name should not be null", body.getName());
				assertFalse("Body name should not be empty", body.getName().isEmpty());
			}
		}
	}
}
