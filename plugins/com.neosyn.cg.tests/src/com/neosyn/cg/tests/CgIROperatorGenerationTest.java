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
import com.neosyn.cg.cg.Module;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.testing.validation.ValidationTestHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the IR the instantiator builds for arithmetic, bit operations, function calls and combinational
 * tasks.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class CgIROperatorGenerationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private ValidationTestHelper validationHelper;

	// ==================== ARITHMETIC TESTS (from Arith.cx) ====================

	@Test
	public void testAddTask() throws Exception {
		// Based on Add task from Arith.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task Add {\n"
				+ "    properties {\n"
				+ "        test: {in1: [ 0, 65535, 112 ], in2: [ 255, 1, 112 ], outp: [ 255, 0, 224 ] }\n"
				+ "    }\n"
				+ "    in u16 in1, in2; out u16 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write((in1.read() + in2.read()) & 0xFFFF);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue("Should have no parse errors: " + module.eResource().getErrors(),
				   module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testSubTask() throws Exception {
		// Based on Sub task from Arith.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task Sub {\n"
				+ "    in u16 in1, in2; out u16 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write((u16) (in1.read() - in2.read()));\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testMultTask() throws Exception {
		// Based on Mult task from Arith.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task Mult {\n"
				+ "    in u16 in1, in2; out u16 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write((in1.read() * in2.read()) & 65535);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testDivModTask() throws Exception {
		// Based on DivTwo and Modulo tasks from Arith.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task DivMod {\n"
				+ "    in u8 inp; out u8 div_out, mod_out;\n"
				+ "    void loop() {\n"
				+ "        u8 val = inp.read();\n"
				+ "        div_out.write(val / 2);\n"
				+ "        mod_out.write(val % 16);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testUnaryMinusTask() throws Exception {
		// Based on UnaryMinus task from Arith.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task UnaryMinus {\n"
				+ "    in i32 in1; out i33 out1;\n"
				+ "    void loop() {\n"
				+ "        out1.write(-in1.read);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testOperatorsTask() throws Exception {
		// Based on Operators task from Arith.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task Operators {\n"
				+ "    in u16 in1, in2; out u16 outp;\n"
				+ "    void loop() {\n"
				+ "        u16 inp;\n"
				+ "        inp = in1.read();\n"
				+ "        inp += 15;\n"
				+ "        inp = (u16) (inp << 3);\n"
				+ "        inp -= in2.read();\n"
				+ "        inp = inp >> 2;\n"
				+ "        inp = inp & 4095;\n"
				+ "        outp.write(inp);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testLargeBitWidths() throws Exception {
		// Based on Arith_64 and Arith_128 from Arith.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task LargeBits {\n"
				+ "    sync {\n"
				+ "        in u64 in1, in2; out u64 outp;\n"
				+ "    }\n"
				+ "    u64 a, b;\n"
				+ "    void loop() {\n"
				+ "        a = in1.read;\n"
				+ "        b = in2.read;\n"
				+ "        outp.write((u64) (a + b));\n"
				+ "        outp.write((u64) (a - b));\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== BIT OPERATION TESTS (from Bits.cx) ====================

	@Test
	public void testBitSelect() throws Exception {
		// Based on BitSelect1 task from Bits.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task BitSelect {\n"
				+ "    sync {\n"
				+ "        in u16 inp; out bool outp;\n"
				+ "    }\n"
				+ "    ushort w;\n"
				+ "    void loop() {\n"
				+ "        ushort v = inp.read();\n"
				+ "        outp.write(v[15]);\n"
				+ "        w = inp.read();\n"
				+ "        outp.write(w[8]);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testBitAssignment() throws Exception {
		// Based on BitSelect2 task from Bits.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task BitAssign {\n"
				+ "    sync {\n"
				+ "        in u8 inp; out u8 outp;\n"
				+ "    }\n"
				+ "    void loop() {\n"
				+ "        ushort v = inp.read();\n"
				+ "        v[0] = false;\n"
				+ "        v[7] = true;\n"
				+ "        outp.write(v & 0xFF);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testBitwiseNegation() throws Exception {
		// Based on BitwiseNeg task from Bits.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task BitwiseNeg {\n"
				+ "    in u16 din; out u16 dout;\n"
				+ "    void loop() {\n"
				+ "        u31 a = 0x4000_0000;\n"
				+ "        u31 b = ~a;\n"
				+ "        assert(b == 0x3FFF_FFFF);\n"
				+ "        dout.write(~din.read);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testCounterIncrement() throws Exception {
		// Based on CounterIncrement task from Bits.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task CounterIncrement {\n"
				+ "    out sync u2 count;\n"
				+ "    u2 cnt;\n"
				+ "    void loop() {\n"
				+ "        count.write(cnt);\n"
				+ "        cnt++;\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testMaskAndResize() throws Exception {
		// Based on Mask and Resize tasks from Bits.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task MaskResize {\n"
				+ "    in u16 inp; out u9 outp1, outp2;\n"
				+ "    void loop() {\n"
				+ "        outp1.write(inp.read() & 511);\n"
				+ "        outp2.write((u9) inp.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== FUNCTION CALL TESTS (from Calls.cx) ====================

	@Test
	public void testConstFunctionCall() throws Exception {
		// Based on Call1 task from Calls.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task ConstFuncs {\n"
				+ "    in sync u4 i; out sync u4 o;\n"
				+ "    void loop() {\n"
				+ "        u4 a = i.read();\n"
				+ "        u4 b = i.read();\n"
				+ "        o.write((u4) (g() * f(a, b)));\n"
				+ "    }\n"
				+ "    const u4 f(u4 x, u4 y) {\n"
				+ "        return (u4) (x + y);\n"
				+ "    }\n"
				+ "    const u4 g() {\n"
				+ "        return 1;\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testVoidProcedureCall() throws Exception {
		// Based on Invoke1 task from Calls.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task VoidProc {\n"
				+ "    in sync u16 i; out sync u16 o;\n"
				+ "    void loop() {\n"
				+ "        f();\n"
				+ "    }\n"
				+ "    void f() {\n"
				+ "        o.write(i.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testMultipleProcedureCalls() throws Exception {
		// Based on Invoke2 task from Calls.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task MultiProc {\n"
				+ "    sync {\n"
				+ "        in u16 i; out u16 o, o2;\n"
				+ "    }\n"
				+ "    void loop() {\n"
				+ "        f();\n"
				+ "        g();\n"
				+ "    }\n"
				+ "    void f() {\n"
				+ "        o.write(i.read());\n"
				+ "    }\n"
				+ "    void g() {\n"
				+ "        o2.write((i.read() << 1) & 0xFFFF);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testAssertStatement() throws Exception {
		// Based on AssertTest task from Calls.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task AssertTest {\n"
				+ "    in sync u32 in1, sync in2; out sync bool outp;\n"
				+ "    void loop() {\n"
				+ "        assert(in1.read + in2.read - 1 == 0xFFFF_FFFF);\n"
				+ "        outp.write(true);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testPrintStatement() throws Exception {
		// Based on PrintStmt task from Calls.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task PrintTest {\n"
				+ "    in sync u32 in1, sync in2; out sync bool outp;\n"
				+ "    void loop() {\n"
				+ "        bool justAbool = false;\n"
				+ "        print(\"sum = \", (in1.read + in2.read) & 0xFFFF_FFFF, \" done\");\n"
				+ "        outp.write(true);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	// ==================== COMBINATIONAL TASK TESTS (from Comb.cx) ====================

	@Test
	public void testCombinationalTask() throws Exception {
		// Based on Combinational1 task from Comb.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task Combinational {\n"
				+ "    properties {\n"
				+ "        type: \"combinational\"\n"
				+ "    }\n"
				+ "    in u32 op1, op2, bool doAdd;\n"
				+ "    out u32 res, bool overflow;\n"
				+ "    void loop() {\n"
				+ "        u32 oper1 = op1.read;\n"
				+ "        u32 oper2 = op2.read;\n"
				+ "        u32 result = 0;\n"
				+ "        if (doAdd.read) {\n"
				+ "            result = (u32) (oper1 + oper2);\n"
				+ "        } else {\n"
				+ "            result = (u32) (oper1 - oper2);\n"
				+ "        }\n"
				+ "        overflow.write(oper1[31] && oper2[31] && !result[31]);\n"
				+ "        res.write(result);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}

	@Test
	public void testBarrelShifter() throws Exception {
		// Based on BarrelShifter task from Comb.cx
		Module module = parseHelper.parse(
				"package test;\n"
				+ "task BarrelShifter {\n"
				+ "    in sync u32 inn, sync u8 inp; out sync u32 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write(barrelShifter(inn.read(), inp.read()));\n"
				+ "    }\n"
				+ "    const u32 barrelShifter(u32 a, u8 b) {\n"
				+ "        u32 toto[8];\n"
				+ "        toto[0] = a;\n"
				+ "        for (u8 i = 1; i < 8; i++) {\n"
				+ "            toto[i] = (u32) (toto[i - 1] << 1);\n"
				+ "        }\n"
				+ "        return toto[b];\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull(module);
		assertTrue(module.eResource().getErrors().isEmpty());
		validationHelper.assertNoErrors(module);
	}
}
