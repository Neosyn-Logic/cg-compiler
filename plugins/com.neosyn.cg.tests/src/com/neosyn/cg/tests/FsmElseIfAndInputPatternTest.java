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
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.core.transformations.PatternImplementation;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.graph.Edge;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;
import java.util.HashSet;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the FSM the scheduler generates for else-if chains, the input pattern of actions that read several
 * ports, and the folding of a loop's init-only entry cycle onto the incoming edges.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class FsmElseIfAndInputPatternTest {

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
	// ELSE-IF PATTERN TESTS (requested by user)
	// =========================================================================

	/**
	 * Test: 4-way else-if chain — each branch with write creates separate action.
	 *
	 * <p>The IfScheduler develops branches with output writes, creating one action
	 * per branch path. This is correct for hardware where each branch may have
	 * different output valid signals.</p>
	 */
	@Test
	public void testFourWayElseIfWithWrites() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task FourWayElseIf {\n"
				+ "    in push u8 selector;\n"
				+ "    out push u16 result;\n"
				+ "    void loop() {\n"
				+ "        u8 s = selector.read();\n"
				+ "        if (s == 0) {\n"
				+ "            result.write(100);\n"
				+ "        } else if (s == 1) {\n"
				+ "            result.write(200);\n"
				+ "        } else if (s == 2) {\n"
				+ "            result.write(300);\n"
				+ "        } else {\n"
				+ "            result.write(400);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		// IfScheduler creates action per branch when writes are present
		assertTrue("4-way else-if should have >= 1 action",
				actor.getActions().size() >= 1);
	}

	/**
	 * Test: Else-if with port read in MIDDLE branch creates FSM.
	 */
	@Test
	public void testElseIfPortReadMiddleBranch() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task ElseIfMiddleRead {\n"
				+ "    in push u8 cmd;\n"
				+ "    in push u8 extra;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 c = cmd.read();\n"
				+ "        if (c == 0) {\n"
				+ "            result.write(0);\n"
				+ "        } else if (c == 1) {\n"
				+ "            result.write(extra.read());\n"
				+ "        } else {\n"
				+ "            result.write(c);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("Else-if with port read in middle branch should create >= 2 actions",
				actor.getActions().size() >= 2);
	}

	/**
	 * Test: Else-if with available() in condition creates FSM.
	 */
	@Test
	public void testElseIfWithAvailable() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task ElseIfAvail {\n"
				+ "    in push u8 a, push b;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        if (a.available()) {\n"
				+ "            result.write(a.read());\n"
				+ "        } else if (b.available()) {\n"
				+ "            result.write(b.read());\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		// each arm reads only the port its own available() tests (the else-if's
		// condition is `b.available()`), so neither waits: one action, waiting on neither port
		assertEquals("Else-if with available() is one action", 1, actor.getActions().size());
		assertTrue("reads under their own available() are not in the guard",
				actor.getActions().get(0).getInputPattern().getPorts().isEmpty());
	}

	/**
	 * Test: Nested else-if inside if branch.
	 */
	@Test
	public void testNestedElseIfInBranch() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task NestedElseIf {\n"
				+ "    in push u8 cmd;\n"
				+ "    in push u8 sub;\n"
				+ "    out push u16 result;\n"
				+ "    void loop() {\n"
				+ "        u8 c = cmd.read();\n"
				+ "        if (c == 1) {\n"
				+ "            u8 s = sub.read();\n"
				+ "            if (s == 0) {\n"
				+ "                result.write(10);\n"
				+ "            } else if (s == 1) {\n"
				+ "                result.write(20);\n"
				+ "            } else {\n"
				+ "                result.write(30);\n"
				+ "            }\n"
				+ "        } else {\n"
				+ "            result.write(0);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		// Port read in if branch → cycle break → FSM
		assertTrue("Nested else-if with port read should create >= 2 actions",
				actor.getActions().size() >= 2);
	}

	// =========================================================================
	// INPUT PATTERN TESTS
	// =========================================================================

	/**
	 * Test: Action with push port read has inputPattern with that port.
	 */
	@Test
	public void testInputPatternForPushRead() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task InputPattern {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        result.write(data.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertEquals("Should have 1 action", 1, actor.getActions().size());
		Action action = actor.getActions().get(0);

		// The action's inputPattern should reference the 'data' port
		boolean hasDataPort = false;
		for (Port port : action.getInputPattern().getPorts()) {
			if ("data".equals(port.getName())) {
				hasDataPort = true;
			}
		}
		assertTrue("Action inputPattern should include 'data' port", hasDataPort);
	}

	/**
	 * A port-gated counted loop
	 * <code>for (j=0; j!=N; j++) { p.read; }</code> lowers to a body edge that
	 * self-loops (gated on <code>p_valid &amp;&amp; j!=N</code>) and an exit edge
	 * (<code>j==N</code>). PatternImplementation must NOT fold the body's port
	 * validity into the exit guard: rewriting the exit to <code>!(p_valid &amp;&amp;
	 * j!=N)</code> makes the loop exit on every cycle the port is not valid,
	 * collapsing the legitimate "wait for the next token" stall and sampling
	 * the timing port far too fast. The exit guard must stay <code>j==N</code>.
	 */
	@Test
	public void testPortGatedLoopExitGuardOmitsPortValid() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task TickLoop {\n"
				+ "    in push bool tick;\n"
				+ "    out push u8 done;\n"
				+ "    u6 j;\n"
				+ "    void loop() {\n"
				+ "        for (j = 0; j != 12; j++) {\n"
				+ "            tick.read;\n"
				+ "        }\n"
				+ "        done.write(1);\n"
				+ "    }\n"
				+ "}\n"
		);
		// Run the pass that folds port-validity signals into schedulers (and,
		// before this fix, over-folded them into loop-exit complements).
		new PatternImplementation().doSwitch(actor);

		// Collect the validity-signal Vars of every input port (tick_valid).
		Set<Var> portValids = new HashSet<>();
		for (Port port : actor.getInputs()) {
			portValids.addAll(port.getAdditionalInputs());
		}
		assertFalse("test setup: 'tick' should have a validity signal",
				portValids.isEmpty());

		// Find the loop state: it has a self-looping body transition (the one that reads `tick`)
		// and an exit transition (one that does not). The exit edge carries the
		// next pass's `j = 0` and loops on the header too, so tell them apart by the read, not by
		// where they go.
		Transition body = null;
		Transition exit = null;
		for (State s : actor.getFsm().getStates()) {
			Transition reader = null;
			Transition other = null;
			for (Edge e : s.getOutgoing()) {
				Transition t = (Transition) e;
				boolean readsTick = false;
				for (Port port : t.getAction().getInputPattern().getPorts()) {
					readsTick |= "tick".equals(port.getName());
				}
				if (readsTick && t.getSource() == t.getTarget()) {
					reader = t;
				} else if (!readsTick) {
					other = t;
				}
			}
			if (reader != null && other != null) {
				body = reader;
				exit = other;
				break;
			}
		}
		assertNotNull("expected a self-looping loop-body transition", body);
		assertNotNull("expected a loop-exit transition that does not read tick", exit);

		// The body must gate on the port validity; the exit must NOT.
		assertTrue("loop-body scheduler should gate on the port-validity signal",
				schedulerReferencesAny(body.getAction().getScheduler(), portValids));
		assertFalse("loop-exit scheduler must not fold in the port-validity "
				+ "signal (it would collapse the wait-for-tick stall)",
				schedulerReferencesAny(exit.getAction().getScheduler(), portValids));
	}

	/** True if the scheduler procedure references any Var in the given set. */
	private boolean schedulerReferencesAny(Procedure scheduler, Set<Var> vars) {
		if (scheduler == null) {
			return false;
		}
		for (java.util.Iterator<EObject> it = scheduler.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof ExprVar) {
				ExprVar ev = (ExprVar) o;
				if (ev.getUse() != null && vars.contains(ev.getUse().getVariable())) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Test: Action with two push port reads has both in inputPattern.
	 */
	@Test
	public void testInputPatternTwoPorts() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task TwoInputs {\n"
				+ "    in push u8 a, push b;\n"
				+ "    out push u16 sum;\n"
				+ "    void loop() {\n"
				+ "        sum.write((u16) a.read() + (u16) b.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertEquals("Should have 1 action", 1, actor.getActions().size());
		Action action = actor.getActions().get(0);

		assertEquals("inputPattern should have 2 ports",
				2, action.getInputPattern().getPorts().size());
	}

	// =========================================================================
	// A loop's init-only entry cycle is folded onto the incoming edges
	// =========================================================================

	/** Transitions that target the FSM's initial state (the loop()-restart edges). */
	private static int edgesIntoInitial(FSM fsm) {
		int n = 0;
		for (Transition t : fsm.getTransitions()) {
			if (t.getTarget() == fsm.getInitialState()) {
				n++;
			}
		}
		return n;
	}

	/**
	 * `loop() { for (i = 0; ...) }`: the exit edge must not go back to the init state (one clock a
	 * pass for `i = 0`). It carries the init and loops on the header; only the entry out of
	 * reset runs the init state.
	 */
	@Test
	public void testLoopInitFoldedOntoReentryEdge() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task T77For {\n"
				+ "    out push u8 o;\n"
				+ "    u8 i;\n"
				+ "    void loop() {\n"
				+ "        for (i = 0; i < 4; i++) {\n"
				+ "            o.write(i);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		FSM fsm = actor.getFsm();
		assertNotNull(fsm);
		assertEquals("states (reset entry + header)", 2, fsm.getStates().size());
		assertEquals("no edge goes back to the init state", 0, edgesIntoInitial(fsm));
	}

	/** `o.write(77); fence; for (...)`: the init moves before the fence; its state disappears. */
	@Test
	public void testLoopInitFoldedAfterFence() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task T77Fence {\n"
				+ "    out push u8 o;\n"
				+ "    u8 i;\n"
				+ "    void loop() {\n"
				+ "        o.write(77);\n"
				+ "        fence;\n"
				+ "        for (i = 0; i < 4; i++) {\n"
				+ "            o.write(i);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertEquals("states (was 3 with the init-only state)", 2, actor.getFsm().getStates().size());
	}

	/** The entry cycle also writes a port: not an init-only cycle, left as it was. */
	@Test
	public void testLoopEntryWithWriteNotFolded() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task T77Write {\n"
				+ "    out push u8 o;\n"
				+ "    u8 i;\n"
				+ "    u8 x;\n"
				+ "    void loop() {\n"
				+ "        x++;\n"
				+ "        o.write(x);\n"
				+ "        for (i = 0; i < 4; i++) {\n"
				+ "            o.write(i);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		FSM fsm = actor.getFsm();
		assertEquals(2, fsm.getStates().size());
		assertEquals("the exit edge still restarts loop()", 1, edgesIntoInitial(fsm));
	}

	/**
	 * The loop is in a function whose parameter feeds the init: not folded, because the call's
	 * parameter store cannot be shared by two actions (it was lost on the second one).
	 */
	@Test
	public void testLoopEntryWithCallParameterNotFolded() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task T77Param {\n"
				+ "    out push u8 o;\n"
				+ "    u8 i;\n"
				+ "    u8 k = 5;\n"
				+ "    void emit(u8 base) {\n"
				+ "        for (i = base; i < (u8) (base + 3); i++) {\n"
				+ "            o.write(i);\n"
				+ "        }\n"
				+ "    }\n"
				+ "    void loop() {\n"
				+ "        emit(k);\n"
				+ "        k = (u8) (k + 7);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertEquals("the exit edge still restarts loop()", 1, edgesIntoInitial(actor.getFsm()));
	}
}
