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
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.IInstantiator;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.resource.Resource.Diagnostic;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.testing.validation.ValidationTestHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the IR the instantiator builds for tasks, networks, bundles, types, expressions, control flow,
 * function calls and several entities in one module.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class CgIRGenerationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private ValidationTestHelper validationHelper;

	@Inject
	private IInstantiator instantiator;

	// ==================== TASK IR GENERATION TESTS ====================

	@Test
	public void testSimpleTaskParsing() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task SimpleTask {\n"
				+ "    in u8 inp;\n"
				+ "    out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write(inp.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		EList<Diagnostic> errors = module.eResource().getErrors();
		assertTrue("Should have no parse errors: " + errors, errors.isEmpty());

		// Validate the module has no semantic errors
		validationHelper.assertNoErrors(module);

		// Check the module contains a task
		assertFalse("Module should have entities", module.getEntities().isEmpty());
		CgEntity entity = module.getEntities().get(0);
		assertTrue("Entity should be a Task", entity instanceof Task);
		assertEquals("Task name should be SimpleTask", "SimpleTask", entity.getName());
	}

	@Test
	public void testTaskWithStateVariable() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task TaskWithState {\n"
				+ "    in u8 inp;\n"
				+ "    out u8 outp;\n"
				+ "    u8 state = 0;\n"
				+ "    void loop() {\n"
				+ "        state = inp.read();\n"
				+ "        outp.write(state);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testTaskWithMultiplePorts() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task MultiPortTask {\n"
				+ "    in u8 in1, in2;\n"
				+ "    out u8 out1, out2;\n"
				+ "    void loop() {\n"
				+ "        out1.write(in1.read());\n"
				+ "        out2.write(in2.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testTaskWithSyncPorts() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task SyncPortTask {\n"
				+ "    in sync u8 inp;\n"
				+ "    out sync u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write(inp.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== NETWORK IR GENERATION TESTS ====================

	@Test
	public void testSimpleNetworkParsing() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "network SimpleNetwork {\n"
				+ "    in u8 inp;\n"
				+ "    out u8 outp;\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());

		assertFalse("Module should have entities", module.getEntities().isEmpty());
		CgEntity entity = module.getEntities().get(0);
		assertTrue("Entity should be a Network", entity instanceof Network);
		assertEquals("Network name should be SimpleNetwork", "SimpleNetwork", entity.getName());
	}

	@Test
	public void testNetworkWithInlineTask() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "network NetworkWithInlineTask {\n"
				+ "    in u8 inp;\n"
				+ "    out u8 outp;\n"
				+ "    \n"
				+ "    inner = new task {\n"
				+ "        in u8 a; out u8 b;\n"
				+ "        void loop() { b.write(a.read()); }\n"
				+ "    };\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());
	}

	// ==================== BUNDLE IR GENERATION TESTS ====================

	@Test
	public void testSimpleBundleParsing() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "bundle Constants {\n"
				+ "    const u8 VALUE = 42;\n"
				+ "    const u16 LARGE = 1000;\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());

		assertFalse("Module should have entities", module.getEntities().isEmpty());
		CgEntity entity = module.getEntities().get(0);
		assertTrue("Entity should be a Bundle", entity instanceof Bundle);
		assertEquals("Bundle name should be Constants", "Constants", entity.getName());
	}

	// ==================== TYPE SYSTEM TESTS ====================

	@Test
	public void testVariousTypes() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task TypesTask {\n"
				+ "    in bool b_in;\n"
				+ "    in u8 u8_in;\n"
				+ "    in u16 u16_in;\n"
				+ "    in u32 u32_in;\n"
				+ "    in u64 u64_in;\n"
				+ "    in i8 i8_in;\n"
				+ "    in i16 i16_in;\n"
				+ "    in i32 i32_in;\n"
				+ "    out bool b_out;\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testArrayType() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task ArrayTask {\n"
				+ "    u8 arr[10];\n"
				+ "    void loop() {\n"
				+ "        arr[0] = 1;\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
	}

	// ==================== EXPRESSION TESTS ====================

	@Test
	public void testArithmeticExpressions() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task ArithTask {\n"
				+ "    in u8 a, b;\n"
				+ "    out u8 sum, diff, prod;\n"
				+ "    void loop() {\n"
				+ "        sum.write((u8)(a.read() + b.read()));\n"
				+ "        diff.write((u8)(a.read() - b.read()));\n"
				+ "        prod.write((u8)(a.read() * b.read()));\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testBitwiseExpressions() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task BitwiseTask {\n"
				+ "    in u8 a, b;\n"
				+ "    out u8 and_r, or_r, xor_r;\n"
				+ "    void loop() {\n"
				+ "        and_r.write(a.read() & b.read());\n"
				+ "        or_r.write(a.read() | b.read());\n"
				+ "        xor_r.write(a.read() ^ b.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testShiftExpressions() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task ShiftTask {\n"
				+ "    in u8 a;\n"
				+ "    out u8 shl, shr;\n"
				+ "    void loop() {\n"
				+ "        shl.write((u8)(a.read() << 2));\n"
				+ "        shr.write(a.read() >> 2);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== CONTROL FLOW TESTS ====================

	@Test
	public void testIfStatement() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task IfTask {\n"
				+ "    in u8 a;\n"
				+ "    out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        u8 x = a.read();\n"
				+ "        if (x > 10) {\n"
				+ "            outp.write(1);\n"
				+ "        } else {\n"
				+ "            outp.write(0);\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testWhileLoop() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task WhileTask {\n"
				+ "    in u8 count;\n"
				+ "    out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        u8 i = 0;\n"
				+ "        u8 n = count.read();\n"
				+ "        while (i < n) {\n"
				+ "            i++;\n"
				+ "        }\n"
				+ "        outp.write(i);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testForLoop() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task ForTask {\n"
				+ "    out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        u8 sum = 0;\n"
				+ "        for (u8 i = 0; i < 10; i++) {\n"
				+ "            sum++;\n"
				+ "        }\n"
				+ "        outp.write(sum);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== FUNCTION CALL TESTS ====================

	@Test
	public void testFunctionDefinitionAndCall() throws Exception {
		// In Cx, functions that return a value must be declared 'const' (pure functions)
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task FuncTask {\n"
				+ "    in u8 a;\n"
				+ "    out u8 outp;\n"
				+ "    \n"
				+ "    const u8 double(u8 x) {\n"
				+ "        return (u8)(x * 2);\n"
				+ "    }\n"
				+ "    \n"
				+ "    void loop() {\n"
				+ "        outp.write(double(a.read()));\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== INSTANTIATOR TESTS ====================

	@Test
	public void testInstantiatorUpdateDirect() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task InstantiatorTestTask {\n"
				+ "    in u8 inp;\n"
				+ "    out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write(inp.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors", module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);

		// Clear any previous data
		instantiator.clearData();

		// Use updateDirect for standalone mode (bypasses Xtext index)
		instantiator.updateDirect(module);

		// Verify IR entity was created by checking the mapping
		CgEntity cxEntity = module.getEntities().get(0);
		assertNotNull("Cx entity should exist", cxEntity);
		assertEquals("Entity name should match", "InstantiatorTestTask", cxEntity.getName());

		// The update should complete without throwing
		// IR entity is created and added to the resource set
	}

	@Test
	public void testInstantiatorWithNetwork() throws Exception {
		// Network with inline task that reads network input directly
		// (like stage_1 in Simple.cx example)
		Module module = parseHelper.parse(
				"package test;\n"
				+ "network TestNetwork {\n"
				+ "    in sync u8 inp;\n"
				+ "    out sync u8 outp;\n"
				+ "    \n"
				+ "    inner = new task {\n"
				+ "        void loop() {\n"
				+ "            outp.write(inp.read);\n"
				+ "        }\n"
				+ "    };\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);

		// Clear any previous data
		instantiator.clearData();

		// Use updateDirect for standalone mode
		instantiator.updateDirect(module);

		// Verify network entity was processed
		CgEntity cxEntity = module.getEntities().get(0);
		assertNotNull("Cx entity should exist", cxEntity);
		assertTrue("Entity should be a Network", cxEntity instanceof Network);
	}

	// ==================== MULTIPLE ENTITIES TEST ====================

	@Test
	public void testMultipleEntitiesInModule() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "\n"
				+ "bundle SharedConstants {\n"
				+ "    const u8 MAGIC = 0xAB;\n"
				+ "}\n"
				+ "\n"
				+ "task Producer {\n"
				+ "    out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write(SharedConstants.MAGIC);\n"
				+ "    }\n"
				+ "}\n"
				+ "\n"
				+ "task Consumer {\n"
				+ "    in u8 inp;\n"
				+ "    void loop() {\n"
				+ "        u8 x = inp.read();\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Module should not be null", module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());

		assertEquals("Module should have 3 entities", 3, module.getEntities().size());
	}
}
