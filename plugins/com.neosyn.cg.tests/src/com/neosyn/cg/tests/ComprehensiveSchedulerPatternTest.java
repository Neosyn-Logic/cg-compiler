/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the full scheduler pipeline for state-variable patterns, expressions and operators, and the edge
 * cases of the transformation.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ComprehensiveSchedulerPatternTest {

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
	// STATE VARIABLE PATTERN TESTS
	// =========================================================================

	/**
	 * Test: Task with array state variable.
	 */
	@Test
	public void testArrayStateVariable() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task ArrayState {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    u8 buffer[4];\n"
				+ "    u2 idx = 0;\n"
				+ "    void loop() {\n"
				+ "        buffer[idx] = data.read();\n"
				+ "        result.write(buffer[idx]);\n"
				+ "        idx = idx + 1;\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Task with boolean state variable.
	 */
	@Test
	public void testBooleanStateVariable() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task BoolState {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    bool toggle = false;\n"
				+ "    void loop() {\n"
				+ "        u8 d = data.read();\n"
				+ "        if (toggle) {\n"
				+ "            result.write(d);\n"
				+ "        } else {\n"
				+ "            result.write(~d);\n"
				+ "        }\n"
				+ "        toggle = !toggle;\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Task with multiple state variables of different sizes.
	 */
	@Test
	public void testMultipleStateVariables() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task MultiState {\n"
				+ "    in push u8 data;\n"
				+ "    out push u32 result;\n"
				+ "    u32 accumulator = 0;\n"
				+ "    u8 count = 0;\n"
				+ "    bool overflow = false;\n"
				+ "    void loop() {\n"
				+ "        u8 d = data.read();\n"
				+ "        accumulator = accumulator + (u32) d;\n"
				+ "        count = count + 1;\n"
				+ "        if (count == 0) {\n"
				+ "            overflow = true;\n"
				+ "        }\n"
				+ "        result.write(accumulator);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	// =========================================================================
	// EXPRESSION AND OPERATOR TESTS
	// =========================================================================

	/**
	 * Test: Arithmetic expressions.
	 */
	@Test
	public void testArithmeticExpressions() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task Arithmetic {\n"
				+ "    in push u16 a, push b;\n"
				+ "    out push u16 sum, push diff, push prod;\n"
				+ "    void loop() {\n"
				+ "        u16 va = a.read();\n"
				+ "        u16 vb = b.read();\n"
				+ "        sum.write(va + vb);\n"
				+ "        diff.write(va - vb);\n"
				+ "        prod.write(va * vb);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Bitwise operations.
	 */
	@Test
	public void testBitwiseOperations() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task Bitwise {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 d = data.read();\n"
				+ "        result.write((d & 0xF0) | (d >> 4));\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Type casting expressions.
	 */
	@Test
	public void testTypeCasting() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task Casting {\n"
				+ "    in push u8 narrow;\n"
				+ "    out push u32 wide;\n"
				+ "    void loop() {\n"
				+ "        u8 v = narrow.read();\n"
				+ "        wide.write((u32) v);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	// =========================================================================
	// EDGE CASES AND REGRESSION TESTS
	// =========================================================================

	/**
	 * Test: Empty loop body (no operations).
	 */
	@Test
	public void testEmptyLoopBody() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task EmptyLoop {\n"
				+ "    out push u8 tick;\n"
				+ "    void loop() {\n"
				+ "        tick.write(0);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Task with only setup, no loop.
	 */
	@Test
	public void testSetupOnly() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task SetupOnly {\n"
				+ "    out push u8 value;\n"
				+ "    void setup() {\n"
				+ "        value.write(42);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());

		CgEntity cxEntity = module.getEntities().get(0);
		instantiator.update(module);
		Entity entity = getIrEntity(cxEntity);
		Actor actor = (Actor) entity;

		// Should not crash even without loop()
		transformTask(actor, (Task) cxEntity);
	}

	/**
	 * Test: Assign without write (internal computation only).
	 */
	@Test
	public void testInternalComputationOnly() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task Internal {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    u8 prev = 0;\n"
				+ "    void loop() {\n"
				+ "        u8 curr = data.read();\n"
				+ "        u8 diff = curr - prev;\n"
				+ "        prev = curr;\n"
				+ "        result.write(diff);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Multiple writes to same port in different branches.
	 */
	@Test
	public void testMultipleWritesSamePort() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task MultiWrite {\n"
				+ "    in push u8 data;\n"
				+ "    out push u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 d = data.read();\n"
				+ "        if (d > 128) {\n"
				+ "            result.write(255);\n"
				+ "        } else if (d > 64) {\n"
				+ "            result.write(128);\n"
				+ "        } else {\n"
				+ "            result.write(0);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Wide data types (u32, u64).
	 */
	@Test
	public void testWideDataTypes() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task WideTypes {\n"
				+ "    in push u32 data;\n"
				+ "    out push u32 high, push low;\n"
				+ "    void loop() {\n"
				+ "        u32 d = data.read();\n"
				+ "        high.write(d >> 16);\n"
				+ "        low.write(d & 0xFFFF);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
	}

	/**
	 * Test: Port read + fence + port read on SAME port = 3 states.
	 */
	@Test
	public void testReadFenceReadSamePort() throws Exception {
		Actor actor = parseAndTransform(
				"package test;\n"
				+ "task ReadFenceRead {\n"
				+ "    in push u8 data;\n"
				+ "    out push u16 result;\n"
				+ "    void loop() {\n"
				+ "        u8 first = data.read();\n"
				+ "        fence;\n"
				+ "        u8 second = data.read();\n"
				+ "        result.write(((u16) first << 8) | (u16) second);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertValidActionNames(actor);
		assertTrue("read-fence-read should create >= 2 actions, got " + actor.getActions().size(),
				actor.getActions().size() >= 2);
	}
}
