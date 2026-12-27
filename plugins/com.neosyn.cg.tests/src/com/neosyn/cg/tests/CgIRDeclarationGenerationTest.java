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
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.IInstantiator;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.testing.validation.ValidationTestHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the IR the instantiator builds for setup functions, ready ports, typedefs, array initialisers,
 * networks with external tasks and connections, properties, ternaries, fences, idle statements and the
 * char, signed and hexadecimal literal types.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class CgIRDeclarationGenerationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private ValidationTestHelper validationHelper;

	@Inject
	private IInstantiator instantiator;

	// ==================== SETUP FUNCTION TESTS ====================

	@Test
	public void testSetupFunction() throws Exception {
		// Based on Fib task from FIFOs.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task WithSetup {\n"
				+ "    out sync u8 dout;\n"
				+ "    u8 n_1 = 1;\n"
				+ "    u8 n = 1;\n"
				+ "    u8 count;\n"
				+ "    void setup() {\n"
				+ "        for (count = 0; count != 11; count++) {\n"
				+ "            u8 old_n = n;\n"
				+ "            n += n_1;\n"
				+ "            dout.write(n);\n"
				+ "            n_1 = old_n;\n"
				+ "        }\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== READY PORT TESTS ====================

	@Test
	public void testReadyPorts() throws Exception {
		// Based on Fib task from FIFOs.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task ReadyPorts {\n"
				+ "    out sync ready u8 dout;\n"
				+ "    in sync ready u8 din;\n"
				+ "    void loop() {\n"
				+ "        dout.write(din.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== TYPEDEF TESTS ====================

	@Test
	public void testTypedef() throws Exception {
		// Based on Definitions bundle from Simple.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "bundle Definitions {\n"
				+ "    typedef u9 count_t;\n"
				+ "    typedef u6 clipped;\n"
				+ "}\n"
				+ "task UseTypedefs {\n"
				+ "    import test.Definitions.*;\n"
				+ "    in count_t inp;\n"
				+ "    out clipped outp;\n"
				+ "    void loop() {\n"
				+ "        count_t local = inp.read();\n"
				+ "        outp.write(local > 63 ? 63 : (clipped) local);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== ARRAY INITIALIZATION TESTS ====================

	@Test
	public void testArrayInitialization() throws Exception {
		// Based on Call2 task from Calls.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task ArrayInit {\n"
				+ "    in sync bool bitt;\n"
				+ "    out sync bool outp;\n"
				+ "    u4 TAB[4] = { 0, 3, 2, 1 };\n"
				+ "    u5 count = 1;\n"
				+ "    void loop() {\n"
				+ "        bool b = bitt.read;\n"
				+ "        if (!b) {\n"
				+ "            TAB[1] = 2;\n"
				+ "        }\n"
				+ "        count++;\n"
				+ "        outp.write(count == TAB[1]);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== NETWORK WITH EXTERNAL TASK TESTS ====================

	@Test
	public void testNetworkWithExternalTask() throws Exception {
		// Based on TopCounter network from Simple.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task Counter {\n"
				+ "    out sync u8 count;\n"
				+ "    u8 count_i;\n"
				+ "    void loop() {\n"
				+ "        count.write(count_i);\n"
				+ "        count_i++;\n"
				+ "    }\n"
				+ "}\n"
				+ "network TopNetwork {\n"
				+ "    out sync u8 outp;\n"
				+ "    counter = new Counter();\n"
				+ "    process = new task {\n"
				+ "        void loop() {\n"
				+ "            outp.write(counter.count.read);\n"
				+ "        }\n"
				+ "    };\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== NETWORK WITH READS/WRITES CONNECTIONS ====================

	@Test
	public void testNetworkReadsWrites() throws Exception {
		// Based on TopCounter network from Simple.cx with explicit connections
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task Processor {\n"
				+ "    in sync u8 a, b; out sync u8 result;\n"
				+ "    void loop() {\n"
				+ "        result.write((u8)(a.read + b.read));\n"
				+ "    }\n"
				+ "}\n"
				+ "network TopNet {\n"
				+ "    in sync u8 x, y;\n"
				+ "    out sync u8 z;\n"
				+ "    proc = new Processor();\n"
				+ "    proc.reads(x, y);\n"
				+ "    proc.writes(z);\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== PROPERTIES BLOCK TESTS ====================

	@Test
	public void testPropertiesWithTestVectors() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task WithTestVectors {\n"
				+ "    properties {\n"
				+ "        num_states: 0,\n"
				+ "        num_transitions: 1,\n"
				+ "        test: {\n"
				+ "            inp: [ 1, 2, 3, 4 ],\n"
				+ "            outp: [ 2, 4, 6, 8 ]\n"
				+ "        }\n"
				+ "    }\n"
				+ "    in u8 inp; out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write((u8)(inp.read() * 2));\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== TERNARY EXPRESSION TESTS ====================

	@Test
	public void testTernaryExpression() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task TernaryTest {\n"
				+ "    in u8 cond, a, b; out u8 result;\n"
				+ "    void loop() {\n"
				+ "        u8 c = cond.read();\n"
				+ "        result.write(c > 0 ? a.read() : b.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== FENCE STATEMENT TESTS ====================

	@Test
	public void testFenceStatement() throws Exception {
		// Fence must be placed between two statements
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task FenceTest {\n"
				+ "    in sync u8 inp; out sync u8 outp;\n"
				+ "    u8 temp;\n"
				+ "    void setup() {\n"
				+ "        temp = inp.read();\n"
				+ "        fence;\n"
				+ "        outp.write(temp);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== IDLE STATEMENT TESTS ====================

	@Test
	public void testIdleStatement() throws Exception {
		// Based on Compare task from Simple.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task IdleTest {\n"
				+ "    in sync u8 inp; out sync u8 outp;\n"
				+ "    u8 temp;\n"
				+ "    void setup() {\n"
				+ "        idle(1);\n"
				+ "        temp = inp.read();\n"
				+ "    }\n"
				+ "    void loop() {\n"
				+ "        outp.write(temp);\n"
				+ "        temp = inp.read();\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== CHAR TYPE TESTS ====================

	@Test
	public void testCharType() throws Exception {
		// Based on SubWord task from Calls.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task CharTest {\n"
				+ "    in sync char inw; out sync ushort outw;\n"
				+ "    void loop() {\n"
				+ "        char first = inw.read;\n"
				+ "        outw.write(f(first, inw.read));\n"
				+ "    }\n"
				+ "    const ushort f(char c1, char c2) {\n"
				+ "        return ((c1 << 16) >> 8) | c2;\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== SIGNED TYPE TESTS ====================

	@Test
	public void testSignedTypes() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task SignedTest {\n"
				+ "    in i16 a, i16 b;\n"
				+ "    out i16 sum, i16 diff;\n"
				+ "    void loop() {\n"
				+ "        i16 x = a.read();\n"
				+ "        i16 y = b.read();\n"
				+ "        sum.write((i16)(x + y));\n"
				+ "        diff.write((i16)(x - y));\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== HEXADECIMAL LITERAL TESTS ====================

	@Test
	public void testHexLiterals() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task HexTest {\n"
				+ "    out u32 outp;\n"
				+ "    void loop() {\n"
				+ "        u32 a = 0xFFFF_FFFF;\n"
				+ "        u32 b = 0x1234_5678;\n"
				+ "        u64 c = 0xDEAD_BEEF_CAFE_BABE;\n"
				+ "        outp.write(a ^ b);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== IR GENERATION WITH INSTANTIATOR ====================

	@Test
	public void testIRGenerationMultipleTasks() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task Task1 {\n"
				+ "    in u8 inp; out u8 outp;\n"
				+ "    void loop() { outp.write(inp.read()); }\n"
				+ "}\n"
				+ "task Task2 {\n"
				+ "    in u16 inp; out u16 outp;\n"
				+ "    void loop() { outp.write((u16)(inp.read() * 2)); }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);

		instantiator.clearData();
		instantiator.updateDirect(module);

		assertEquals("Should have 2 tasks", 2, module.getEntities().size());
		assertTrue(module.getEntities().get(0) instanceof Task);
		assertTrue(module.getEntities().get(1) instanceof Task);
	}

	@Test
	public void testIRGenerationBundleAndTask() throws Exception {
		Module module = parseHelper.parse(
				"package test;\n"
				+ "bundle Config {\n"
				+ "    const u8 SIZE = 16;\n"
				+ "    typedef u4 index_t;\n"
				+ "}\n"
				+ "task UseConfig {\n"
				+ "    import test.Config.*;\n"
				+ "    in index_t idx; out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write(idx.read() < SIZE ? 1 : 0);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);

		instantiator.clearData();
		instantiator.updateDirect(module);

		assertEquals("Should have 2 entities", 2, module.getEntities().size());
		assertTrue(module.getEntities().get(0) instanceof Bundle);
		assertTrue(module.getEntities().get(1) instanceof Task);
	}
}
