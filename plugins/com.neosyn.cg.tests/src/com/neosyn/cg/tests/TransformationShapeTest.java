/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the generated Verilog of two HDL transformations whose decisions no other test reads back:
 * the folding of an {@code if} that the action's guard decides (GuardFactFolder), and the bypass of
 * a RAM write port that is kept only where a write can be pending (ArrayWritePort). The expected
 * text was taken from the compiler before these classes were restructured.
 */
@InjectWith(CustomCgInjectorProvider.class)
@RunWith(XtextRunner.class)
public class TransformationShapeTest extends AbstractVerilogCodegenTest {

	private static final String GUARDS = "com/neosyn/test/codegen/GuardFactFolding.cg";

	private static final String RAM = "com/neosyn/test/codegen/RamPortBypass.cg";

	private static final String PACKAGE = "com.neosyn.test.codegen.";

	@Test
	public void guardDecidesGreaterThanComparisons() throws Exception {
		String v = codeOf(GUARDS, PACKAGE + "GuardFactsGreater");
		assertTrue("n > 4 is open under the guard n > 3:\n" + v, v.contains("if (n > 4'h4) begin"));
		assertTrue("n > 6 is open under the guard n > 3:\n" + v, v.contains("if (n > 4'h6) begin"));
		assertFalse("n > 3 holds under the guard n > 3, so its if is gone:\n" + v, v.contains("if (n > 4'h3) begin"));
		assertTrue("the write it guarded is unconditional:\n" + v, v.contains("q1 <= 8'h5;"));
	}

	@Test
	public void guardDecidesLessThanAndEqualityComparisons() throws Exception {
		String v = codeOf(GUARDS, PACKAGE + "GuardFactsLess");
		assertTrue("n <= 3 is open under the guard n < 5:\n" + v, v.contains("if (n <= 4'h3) begin"));
		assertTrue("n < 4 is open under the guard n < 5:\n" + v, v.contains("if (n < 4'h4) begin"));
		assertFalse("n <= 4 always holds, so its if is gone:\n" + v, v.contains("if (n <= 4'h4) begin"));
		assertTrue("the write it guarded is unconditional:\n" + v, v.contains("q1 <= 8'h1;"));
		assertFalse("n >= 5 never holds, so its write is gone:\n" + v, v.contains("q3 <= 8'h3;"));
		assertFalse("n == 9 never holds, so its write is gone:\n" + v, v.contains("q5 <= 8'h5;"));
	}

	@Test
	public void ramPortReadKeepsItsBypassWithoutAnFsm() throws Exception {
		String v = codeOf(RAM, PACKAGE + "RamBypassNoFsm");
		assertTrue("one clock-only write port:\n" + v, v.contains("regs[regs_waddr] <= regs_wdata;"));
		assertTrue("the read sees the value just written:\n" + v, v.contains("if (regs_we && (regs_waddr =="));
	}

	@Test
	public void ramPortReadDropsItsBypassWhenNoWriteCanBePending() throws Exception {
		String v = codeOf(RAM, PACKAGE + "RamBypassDropped");
		assertTrue("one clock-only write port:\n" + v, v.contains("regs[regs_waddr] <= regs_wdata;"));
		assertFalse("no write is pending two states after the write:\n" + v, v.contains("regs_we &&"));
	}
}
