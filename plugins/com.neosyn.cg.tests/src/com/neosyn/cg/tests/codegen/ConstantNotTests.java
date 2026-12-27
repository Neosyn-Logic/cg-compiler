/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import org.junit.Test;

/**
 * A constant holds what the same expression gives at run time when it has a {@code ~} of a literal next to a
 * wider operand ({@code M == ~0} was false for a u8 M of 255, and true for a u8 variable). The fixtures are
 * in tools/qa/repro/T399; each runs on Fast Sim, iverilog and GHDL. An HDL leg is skipped when its
 * simulator is not installed.
 */
public class ConstantNotTests {

	private static final String VALUES = "T399/ConstNot";
	private static final String GENERIC_ARGUMENT = "T399/GenericArg";

	@Test
	public void constantsHoldTheRunTimeValue_simulator() throws Exception {
		InlinedMeaningTests.simulator(VALUES, 42);
	}

	@Test
	public void constantsHoldTheRunTimeValue_verilog() throws Exception {
		InlinedMeaningTests.verilog(VALUES);
	}

	@Test
	public void constantsHoldTheRunTimeValue_vhdl() throws Exception {
		InlinedMeaningTests.vhdl(VALUES);
	}

	@Test
	public void genericArgumentHoldsTheRunTimeValue_simulator() throws Exception {
		InlinedMeaningTests.simulator(GENERIC_ARGUMENT, 3);
	}

	@Test
	public void genericArgumentHoldsTheRunTimeValue_verilog() throws Exception {
		InlinedMeaningTests.verilog(GENERIC_ARGUMENT);
	}

	@Test
	public void genericArgumentHoldsTheRunTimeValue_vhdl() throws Exception {
		InlinedMeaningTests.vhdl(GENERIC_ARGUMENT);
	}
}
