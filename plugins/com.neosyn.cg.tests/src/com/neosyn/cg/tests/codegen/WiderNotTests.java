/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static org.junit.Assert.assertEquals;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.Test;

/**
 * A variable assigned a {@code ~} (or a value of the other signedness) reads the same value in a print(), an
 * assert, a compare, an expression, a function argument, a port write and a state variable, on Fast Sim,
 * iverilog and GHDL. The fixture is tools/qa/repro/T402/WiderNot.cg. An HDL leg is skipped when its simulator
 * is not installed.
 */
public class WiderNotTests {

	private static final String FIXTURE = "T402/WiderNot";
	/** 2 vectors of 15 output ports, and 10 asserts in each of the 2 passes. */
	private static final int CHECKS = 50;

	private static final List<String> PRINTED = List.of("P 12 65280 -256 -256 -1 65511 65280 -1 255",
			"E 12 65280 -256 -1 3840 65280", "F 12 65280 -256 -1 -1", "C 1 1 1 1 1", "B 12");

	@Test
	public void oneVariableReadsOneValueEverywhereOnFastSim() throws Exception {
		assertPrinted(InlinedMeaningTests.simulator(FIXTURE, CHECKS));
	}

	@Test
	public void oneVariableReadsOneValueEverywhereInVerilog() throws Exception {
		assertPrinted(InlinedMeaningTests.verilog(FIXTURE));
	}

	@Test
	public void oneVariableReadsOneValueEverywhereInVhdl() throws Exception {
		assertPrinted(InlinedMeaningTests.vhdl(FIXTURE));
	}

	/** Each print() line, the same in both passes of the loop; Fast Sim writes a bool as true or false. */
	private static void assertPrinted(String log) {
		// GHDL puts the source position in front of what a design prints
		List<String> printed = log.lines().map(line -> line.replaceFirst("^.*\\(report note\\): ", ""))
				.filter(Pattern.compile("^[PEFCB] ").asPredicate())
				.map(line -> line.strip().replace("true", "1").replace("false", "0")).distinct()
				.collect(Collectors.toList());
		assertEquals(log, PRINTED, printed);
	}
}
