/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the full scheduler pipeline for control flow (if/else, loops, nesting), combinational tasks and
 * networks of inline tasks.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ComprehensiveSchedulerControlFlowTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private IInstantiator instantiator;

	private Entity getIrEntity(CgEntity cxEntity) {
		return SchedulerPipeline.irEntity(instantiator, cxEntity);
	}

	private void transformTask(Actor actor, Task task) {
		SchedulerPipeline.transformTask(instantiator, actor, task);
	}

	/** Parses, instantiates and transforms a single-task module, and returns its actor. */
	private Actor parseAndTransform(String source) throws Exception {
		Actor actor = SchedulerPipeline.parseAndTransform(parseHelper, instantiator, source);
		assertTrue("Actor should have actions after transformation", actor.getActions().size() > 0);
		return actor;
	}

	private void assertValidActionNames(Actor actor) {
		SchedulerPipeline.assertNamesPresent(actor);
	}

	// =========================================================================
	// IF/ELSE CONTROL FLOW TESTS
	// =========================================================================

	/**
	 * Test: Simple if/else with no cycle breaks (remains single action).
	 */
	@Test
	public void testSimpleIfElseNoCycleBreak() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task SimpleIf {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 d = data.read();\n"
				+ "        if (d > 100) {\n"
				+ "            result.write(d);\n"
				+ "        } else {\n"
				+ "            result.write(0);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		// Simple if/else without port reads = stays as 1 action
		assertTrue("Simple if should have >= 1 action", actor.getActions().size() >= 1);
	}

	/**
	 * Test: If/else with port read in one branch creates separate actions.
	 */
	@Test
	public void testIfWithPortReadInBranch() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task IfPortRead {\n"
				+ "    in push u8 a, push b;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 va = a.read();\n"
				+ "        if (va > 100) {\n"
				+ "            result.write(va);\n"
				+ "        } else {\n"
				+ "            u8 vb = b.read();\n"
				+ "            result.write(vb);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		// Port read in else branch creates cycle break → multiple actions
		assertTrue("Port read in if branch should create >= 2 actions, got " + actor.getActions().size(),
				actor.getActions().size() >= 2);
	}

	/**
	 * Test: Deeply nested if-statements do not crash (Path exhaustion regression).
	 */
	@Test
	public void testDeeplyNestedIfs() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task DeepNested {\n"
				+ "    in push u8 a, push b;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 va = a.read();\n"
				+ "        u8 vb = b.read();\n"
				+ "        if (va > 200) {\n"
				+ "            if (vb > 200) {\n"
				+ "                result.write(va + vb);\n"
				+ "            } else {\n"
				+ "                result.write(va - vb);\n"
				+ "            }\n"
				+ "        } else {\n"
				+ "            if (vb > 100) {\n"
				+ "                if (va > 50) {\n"
				+ "                    result.write(vb - va);\n"
				+ "                } else {\n"
				+ "                    result.write(vb + va);\n"
				+ "                }\n"
				+ "            } else {\n"
				+ "                result.write(0);\n"
				+ "            }\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("Deeply nested ifs should produce actions", actor.getActions().size() >= 1);
	}

	/**
	 * Test: If with available() check (peek pattern).
	 */
	@Test
	public void testAvailableCheck() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task AvailCheck {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    u8 count = 0;\n"
				+ "    void loop() {\n"
				+ "        if (data.available()) {\n"
				+ "            u8 d = data.read();\n"
				+ "            result.write(d);\n"
				+ "        } else {\n"
				+ "            count = count + 1;\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		// `data.read()` is guarded by `data.available()`, so it never waits -- one action
		// whose guard does not wait on `data` (until option C: one action per arm)
		assertEquals("available() check is one action", 1, actor.getActions().size());
		assertTrue("a read under its own available() is not in the guard",
				actor.getActions().get(0).getInputPattern().getPorts().isEmpty());
	}

	/**
	 * Test: Chained else-if pattern.
	 */
	@Test
	public void testElseIfChain() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task ElseIfChain {\n"
				+ "    in push u8 cmd;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 c = cmd.read();\n"
				+ "        if (c == 1) {\n"
				+ "            result.write(10);\n"
				+ "        } else if (c == 2) {\n"
				+ "            result.write(20);\n"
				+ "        } else if (c == 3) {\n"
				+ "            result.write(30);\n"
				+ "        } else {\n"
				+ "            result.write(0);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("Else-if chain should have actions", actor.getActions().size() >= 1);
	}

	// =========================================================================
	// COMBINATIONAL TASK TESTS
	// =========================================================================

	/**
	 * Test: Simple combinational task (no clock).
	 */
	@Test
	public void testCombinationalTask() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task CombALU {\n"
				+ "    properties { clocks: [] }\n"
				+ "    in u8 a, u8 b, u2 op;\n"
				+ "    out u8 result;\n"
				+ "    void loop() {\n"
				+ "        if (op == 0) {\n"
				+ "            result = a + b;\n"
				+ "        } else if (op == 1) {\n"
				+ "            result = a - b;\n"
				+ "        } else if (op == 2) {\n"
				+ "            result = a & b;\n"
				+ "        } else {\n"
				+ "            result = a | b;\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("Combinational task should have actions", actor.getActions().size() >= 1);
	}

	/**
	 * Test: Combinational mux (address routing).
	 */
	@Test
	public void testCombinationalMux() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task CombMux {\n"
				+ "    properties { clocks: [] }\n"
				+ "    in u16 a, u16 b, u16 c, u2 sel;\n"
				+ "    out u16 result;\n"
				+ "    void loop() {\n"
				+ "        if (sel == 0) {\n"
				+ "            result = a;\n"
				+ "        } else if (sel == 1) {\n"
				+ "            result = b;\n"
				+ "        } else {\n"
				+ "            result = c;\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Combinational with bit manipulation.
	 */
	@Test
	public void testCombinationalBitOps() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task BitOps {\n"
				+ "    properties { clocks: [] }\n"
				+ "    in u16 segment, u16 offset;\n"
				+ "    out u20 physical;\n"
				+ "    void loop() {\n"
				+ "        physical = ((u20) segment << 4) + (u20) offset;\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	// =========================================================================
	// NETWORK TESTS
	// =========================================================================

	/**
	 * Test: Simple network with two inline tasks.
	 */
	@Test
	public void testSimpleNetwork() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "network SimplePipeline {\n"
				+ "    properties { test: true }\n"
				+ "    producer = new task {\n"
				+ "        out push u8 data;\n"
				+ "        u8 count = 0;\n"
				+ "        void loop() {\n"
				+ "            data.write(count);\n"
				+ "            count = count + 1;\n"
				+ "        }\n"
				+ "    };\n"
				+ "    consumer = new task {\n"
				+ "        out push u8 result;\n"
				+ "        void loop() {\n"
				+ "            result.write(producer.data.read() + 1);\n"
				+ "        }\n"
				+ "    };\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());

		CgEntity cxEntity = module.getEntities().get(0);
		assertTrue("Should be a Network", cxEntity instanceof Network);
		Network network = (Network) cxEntity;

		instantiator.update(module);
		Entity entity = getIrEntity(cxEntity);
		assertNotNull("DPN entity should exist", entity);
		DPN dpn = (DPN) entity;

		// Transform all inline tasks
		for (Inst inst : network.getInstances()) {
			Task task = inst.getTask();
			if (task != null) {
				Instance instance = instantiator.getMapping(dpn, inst);
				assertNotNull("Instance mapping for " + inst.getName(), instance);
				Actor actor = (Actor) instance.getEntity();
				assertNotNull("Actor for " + inst.getName(), actor);
				transformTask(actor, task);

				assertTrue("Actor " + inst.getName() + " should have > 0 actions",
						actor.getActions().size() > 0);
				assertValidActionNames(actor);
			}
		}
	}

	/**
	 * Test: Network with multiple inline tasks and complex connections.
	 */
	@Test
	public void testNetworkWithMultipleInlineTasks() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "network MultiTaskNet {\n"
				+ "    properties { test: true }\n"
				+ "    source = new task {\n"
				+ "        out push u8 val;\n"
				+ "        u8 n = 0;\n"
				+ "        void loop() {\n"
				+ "            val.write(n);\n"
				+ "            n = n + 1;\n"
				+ "        }\n"
				+ "    };\n"
				+ "    doubler = new task {\n"
				+ "        out push u16 result;\n"
				+ "        void loop() {\n"
				+ "            u8 v = source.val.read();\n"
				+ "            result.write((u16) v * 2);\n"
				+ "        }\n"
				+ "    };\n"
				+ "    sink = new task {\n"
				+ "        out push u16 output;\n"
				+ "        void loop() {\n"
				+ "            output.write(doubler.result.read());\n"
				+ "        }\n"
				+ "    };\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());

		CgEntity cxEntity = module.getEntities().get(0);
		Network network = (Network) cxEntity;

		instantiator.update(module);
		Entity entity = getIrEntity(cxEntity);
		DPN dpn = (DPN) entity;

		int taskCount = 0;
		for (Inst inst : network.getInstances()) {
			Task task = inst.getTask();
			if (task != null) {
				Instance instance = instantiator.getMapping(dpn, inst);
				assertNotNull("Instance mapping for " + inst.getName(), instance);
				Actor actor = (Actor) instance.getEntity();
				transformTask(actor, task);
				assertValidActionNames(actor);
				taskCount++;
			}
		}
		assertEquals("Should have 3 inline tasks", 3, taskCount);
	}

	/**
	 * Test: Network with inline task containing available() check.
	 */
	@Test
	public void testNetworkWithAvailableCheck() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "network AvailNet {\n"
				+ "    properties { test: true }\n"
				+ "    producer = new task {\n"
				+ "        out push u8 data;\n"
				+ "        void loop() {\n"
				+ "            data.write(42);\n"
				+ "        }\n"
				+ "    };\n"
				+ "    handler = new task {\n"
				+ "        out push u8 result;\n"
				+ "        u8 count = 0;\n"
				+ "        void loop() {\n"
				+ "            if (producer.data.available()) {\n"
				+ "                result.write(producer.data.read());\n"
				+ "            } else {\n"
				+ "                count = count + 1;\n"
				+ "            }\n"
				+ "        }\n"
				+ "    };\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());

		CgEntity cxEntity = module.getEntities().get(0);
		Network network = (Network) cxEntity;

		instantiator.update(module);
		Entity entity = getIrEntity(cxEntity);
		DPN dpn = (DPN) entity;

		for (Inst inst : network.getInstances()) {
			Task task = inst.getTask();
			if (task != null) {
				Instance instance = instantiator.getMapping(dpn, inst);
				Actor actor = (Actor) instance.getEntity();
				transformTask(actor, task);
				assertValidActionNames(actor);

				if ("handler".equals(inst.getName())) {
					// the read is guarded by its own available(), so it never waits and
					// the if stays one action, with the port out of the guard (was >= 2 actions)
					assertEquals("Handler with available() is one action", 1, actor.getActions().size());
					assertTrue("a read under its own available() is not in the guard",
							actor.getActions().get(0).getInputPattern().getPorts().isEmpty());
				}
			}
		}
	}
}
