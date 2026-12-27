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
 * A compare that mixes signed and unsigned operands compares the two numbers ({@code i4 w < 8} was emitted
 * as a compare with -8, and {@code u8 x == -1} matched 255), and a negative literal directly in a compare
 * does not take the unsigned operand's width. The fixtures are in tools/qa/repro/T394; each runs on Fast
 * Sim, iverilog and GHDL. An HDL leg is skipped when its simulator is not installed.
 */
public class SignedUnsignedCompareTests {

	private static final String PAIRS = "T394/Pairs";
	private static final String CONSTANTS = "T394/Constants";
	private static final String EDGES = "T394/Edges";
	private static final String LOOP = "T394/Loop";

	@Test
	public void signedAndUnsignedCompareAsNumbers_simulator() throws Exception {
		InlinedMeaningTests.simulator(PAIRS, 87040);
	}

	@Test
	public void signedAndUnsignedCompareAsNumbers_verilog() throws Exception {
		InlinedMeaningTests.verilog(PAIRS);
	}

	@Test
	public void signedAndUnsignedCompareAsNumbers_vhdl() throws Exception {
		InlinedMeaningTests.vhdl(PAIRS);
	}

	@Test
	public void comparesWithConstantsAreBetweenNumbers_simulator() throws Exception {
		InlinedMeaningTests.simulator(CONSTANTS, 34592);
	}

	@Test
	public void comparesWithConstantsAreBetweenNumbers_verilog() throws Exception {
		InlinedMeaningTests.verilog(CONSTANTS);
	}

	@Test
	public void comparesWithConstantsAreBetweenNumbers_vhdl() throws Exception {
		InlinedMeaningTests.vhdl(CONSTANTS);
	}

	@Test
	public void wideAndComputedOperandsCompareAsNumbers_simulator() throws Exception {
		InlinedMeaningTests.simulator(EDGES, 1390);
	}

	@Test
	public void wideAndComputedOperandsCompareAsNumbers_verilog() throws Exception {
		InlinedMeaningTests.verilog(EDGES);
	}

	@Test
	public void wideAndComputedOperandsCompareAsNumbers_vhdl() throws Exception {
		InlinedMeaningTests.vhdl(EDGES);
	}

	@Test
	public void fencedLoopCountsInItsDeclaredType_simulator() throws Exception {
		InlinedMeaningTests.simulator(LOOP, 18);
	}

	@Test
	public void fencedLoopCountsInItsDeclaredType_verilog() throws Exception {
		InlinedMeaningTests.verilog(LOOP);
	}

	@Test
	public void fencedLoopCountsInItsDeclaredType_vhdl() throws Exception {
		InlinedMeaningTests.vhdl(LOOP);
	}
}
