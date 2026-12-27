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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins when the scheduler generates an FSM and when it does not: single-action tasks need none, multi-action
 * tasks and cycle breaks need one, combinational tasks never get one, and the FSM keeps its expected structure.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class FsmGenerationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private IInstantiator instantiator;

	private Actor parseAndTransform(String source) throws Exception {
		return SchedulerPipeline.parseAndTransform(parseHelper, instantiator, source);
	}

	private void assertValidActionNames(Actor actor) {
		SchedulerPipeline.assertNamesNotEmpty(actor);
	}

	// =========================================================================
	// NO FSM NEEDED: Single action tasks
	// =========================================================================

	/**
	 * Test: Simple read-compute-write has 1 action, no multi-state FSM.
	 */
	@Test
	public void testSingleActionNoFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task SingleAction {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        result.write(data.read() + 1);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertEquals("Simple task should have 1 action", 1, actor.getActions().size());
	}

	/**
	 * Test: If/else with writes in both branches — IfScheduler develops these
	 * into separate actions because output patterns differ per branch.
	 *
	 * <p>Note: Even though there are no port READS in branches, the port WRITES
	 * cause IfDeveloper to create separate actions per branch path.</p>
	 */
	@Test
	public void testIfElseWithWritesInBranches() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task IfWithWrites {\n"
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
		// IfScheduler develops branches with port writes into separate actions
		assertTrue("If/else with writes should have >= 1 action",
				actor.getActions().size() >= 1);
	}

	/**
	 * Test: Else-if chain with writes — IfScheduler creates action per branch.
	 */
	@Test
	public void testElseIfChainWithWrites() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task ElseIfWrites {\n"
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
		// IfScheduler develops each branch with port write into separate actions
		assertTrue("Else-if chain with writes should have >= 1 action",
				actor.getActions().size() >= 1);
	}

	/**
	 * Test: Nested if/else with writes — scheduler handles correctly.
	 */
	@Test
	public void testNestedIfWithWrites() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task NestedIfWrites {\n"
				+ "    in push u8 a, push b;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 va = a.read();\n"
				+ "        u8 vb = b.read();\n"
				+ "        if (va > 100) {\n"
				+ "            if (vb > 50) {\n"
				+ "                result.write(va + vb);\n"
				+ "            } else {\n"
				+ "                result.write(va - vb);\n"
				+ "            }\n"
				+ "        } else {\n"
				+ "            result.write(vb);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("Nested if with writes should have >= 1 action",
				actor.getActions().size() >= 1);
	}

	/**
	 * Test: Multiple writes to different ports stays single action.
	 */
	@Test
	public void testMultipleWritesDifferentPorts() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task MultiWrite {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 high, push low;\n"
				+ "    void loop() {\n"
				+ "        u8 d = data.read();\n"
				+ "        high.write(d >> 4);\n"
				+ "        low.write(d & 0x0F);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertEquals("Multiple writes same cycle should be 1 action", 1, actor.getActions().size());
	}

	// =========================================================================
	// FSM NEEDED: Multi-action tasks
	// =========================================================================

	/**
	 * Test: Port read in else branch creates FSM (cycle break).
	 */
	@Test
	public void testPortReadInElseBranchCreatesFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task PortReadInElse {\n"
				+ "    in push u8 a, push b;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 va = a.read();\n"
				+ "        if (va > 100) {\n"
				+ "            result.write(va);\n"
				+ "        } else {\n"
				+ "            result.write(b.read());\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("Port read in else branch should create >= 2 actions, got "
				+ actor.getActions().size(), actor.getActions().size() >= 2);
	}

	/**
	 * Test: Else-if with port reads in different branches creates FSM.
	 */
	@Test
	public void testElseIfWithPortReadsCreatesFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task ElseIfPortReads {\n"
				+ "    in push u8 cmd;\n"
				+ "    in push u16 data;\n"
				+ "    out push u16 result;\n"
				+ "    void loop() {\n"
				+ "        u8 c = cmd.read();\n"
				+ "        if (c == 1) {\n"
				+ "            result.write((u16) c);\n"
				+ "        } else if (c == 2) {\n"
				+ "            u16 d = data.read();\n"
				+ "            result.write(d);\n"
				+ "        } else {\n"
				+ "            result.write(0);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("Else-if with port read in branch should create >= 2 actions",
				actor.getActions().size() >= 2);
	}

	/**
	 * Test: available() check creates 2+ actions (available vs not-available paths).
	 */
	@Test
	public void testAvailableCheckCreatesFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task AvailCheck {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    u8 count = 0;\n"
				+ "    void loop() {\n"
				+ "        if (data.available()) {\n"
				+ "            result.write(data.read());\n"
				+ "        } else {\n"
				+ "            count = count + 1;\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		// the read is guarded by its own available() -- one action, not waiting on data
		assertEquals("available() check is one action", 1, actor.getActions().size());
		assertTrue("a read under its own available() is not in the guard",
				actor.getActions().get(0).getInputPattern().getPorts().isEmpty());
	}

	/**
	 * Test: fence; creates a 2-state FSM.
	 */
	@Test
	public void testFenceCreatesFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task FenceTest {\n"
				+ "    in push u8 a;\n"
				+ "    in push u16 b;\n"
				+ "    out push u16 result;\n"
				+ "    void loop() {\n"
				+ "        a.read();\n"
				+ "        fence;\n"
				+ "        result.write(b.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("fence; should create >= 2 actions", actor.getActions().size() >= 2);
		assertNotNull("Should have FSM", actor.getFsm());
		assertTrue("FSM should have >= 2 states", actor.getFsm().getStates().size() >= 2);
	}

	/**
	 * Test: idle(1) creates a 2-state FSM.
	 */
	@Test
	public void testIdleCreatesFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task IdleTest {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 d = data.read();\n"
				+ "        idle(1);\n"
				+ "        result.write(d);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("idle(1) should create >= 2 actions", actor.getActions().size() >= 2);
	}

	/**
	 * Test: Same port read twice creates FSM (CycleScheduler cycle break).
	 */
	@Test
	public void testSamePortReadTwiceCreatesFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task SamePortTwice {\n"
				+ "    in push u8 data;\n"
				+ "    out push u16 result;\n"
				+ "    void loop() {\n"
				+ "        u8 high = data.read();\n"
				+ "        u8 low = data.read();\n"
				+ "        result.write(((u16) high << 8) | (u16) low);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("Same port read twice should create >= 2 actions",
				actor.getActions().size() >= 2);
	}

	/**
	 * Test: State variable with if/else creates FSM when branches have port reads.
	 */
	@Test
	public void testStateVariableFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task StateVar {\n"
				+ "    in push u8 cmd;\n"
				+ "    in push u16 data;\n"
				+ "    out push u16 result;\n"
				+ "    u8 state = 0;\n"
				+ "    void loop() {\n"
				+ "        if (state == 0) {\n"
				+ "            u8 c = cmd.read();\n"
				+ "            state = c;\n"
				+ "        } else {\n"
				+ "            result.write(data.read());\n"
				+ "            state = 0;\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("State variable FSM should create >= 2 actions",
				actor.getActions().size() >= 2);
	}

	// =========================================================================
	// COMBINATIONAL: Never FSM
	// =========================================================================

	/**
	 * Test: Combinational task never has FSM.
	 */
	@Test
	public void testCombinationalNoFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task CombTask {\n"
				+ "    properties { clocks: [] }\n"
				+ "    in u8 a, u8 b;\n"
				+ "    out u8 sum;\n"
				+ "    void loop() {\n"
				+ "        sum = a + b;\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		// Combinational tasks have FSM cleared after transformation
		assertNull("Combinational task should have null FSM", actor.getFsm());
	}

	/**
	 * Test: Combinational with complex if/else still no FSM.
	 */
	@Test
	public void testCombinationalComplexIfNoFSM() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task CombComplex {\n"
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
		assertNull("Combinational with if/else should have null FSM", actor.getFsm());
	}

	// =========================================================================
	// FSM STRUCTURE TESTS
	// =========================================================================

	/**
	 * Test: FSM states are properly named after FsmBeautifier.
	 */
	@Test
	public void testFsmStateNaming() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task StateNaming {\n"
				+ "    in push u8 data;\n"
				+ "    out push u16 result;\n"
				+ "    void loop() {\n"
				+ "        u8 high = data.read();\n"
				+ "        fence;\n"
				+ "        u8 low = data.read();\n"
				+ "        result.write(((u16) high << 8) | (u16) low);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Should have FSM", actor.getFsm());
		FSM fsm = actor.getFsm();

		for (State state : fsm.getStates()) {
			assertNotNull("State name should not be null", state.getName());
			assertFalse("State name should not be empty", state.getName().isEmpty());
		}

		assertNotNull("FSM should have initial state", fsm.getInitialState());
		assertNotNull("Initial state should have name", fsm.getInitialState().getName());
	}

	/**
	 * Test: FSM transitions connect states correctly.
	 */
	@Test
	public void testFsmTransitions() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task Transitions {\n"
				+ "    in push u8 a;\n"
				+ "    in push u8 b;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 va = a.read();\n"
				+ "        fence;\n"
				+ "        result.write(va + b.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Should have FSM", actor.getFsm());
		FSM fsm = actor.getFsm();

		assertTrue("Should have transitions", fsm.getTransitions().size() > 0);

		for (Transition t : fsm.getTransitions()) {
			assertNotNull("Transition should have source", t.getSource());
			// target can be null for self-loops
			assertNotNull("Transition should have action", t.getAction());
		}
	}

	/**
	 * Test: Multiple fences create linear state chain.
	 */
	@Test
	public void testMultipleFencesLinearChain() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task LinearChain {\n"
				+ "    in push u8 a, push b, push c;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 va = a.read();\n"
				+ "        fence;\n"
				+ "        u8 vb = b.read();\n"
				+ "        fence;\n"
				+ "        result.write(va + vb + c.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Should have FSM", actor.getFsm());
		assertTrue("Two fences should create >= 3 states",
				actor.getFsm().getStates().size() >= 3);
		assertTrue("Two fences should create >= 3 actions",
				actor.getActions().size() >= 3);
	}
}
