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
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.Test;

/**
 * Bools in the message of an assert and in print(): the message is the same on Fast Sim, iverilog and GHDL
 * (GHDL did not compile it), and both HDLs print a bool as 1 or 0. Fast Sim's print() writes true or false,
 * which this class does not fix in place. The fixtures are in tools/qa/repro/T400. An HDL leg is skipped when
 * its simulator is not installed.
 */
public class BoolTextTests {

	private static final String PASSING = "T400/BoolText";
	private static final String FAILING = "T400/BoolFail";

	private static final List<String> PRINTED = List.of("P0 1 1 1 0 1", "P1 1 0 0 0 1 1", "P2 1 1 1 1 1 1",
			"P3 1 1 0 1 1");

	@Test
	public void assertsOnBoolsPass_simulator() throws Exception {
		InlinedMeaningTests.simulator(PASSING, 13);
	}

	@Test
	public void boolsPrintAsOneAndZero_verilog() throws Exception {
		assertPrinted(InlinedMeaningTests.verilog(PASSING));
	}

	@Test
	public void boolsPrintAsOneAndZero_vhdl() throws Exception {
		assertPrinted(InlinedMeaningTests.vhdl(PASSING));
	}

	@Test
	public void failedBoolComparisonPrintsNoValues_simulator() throws Exception {
		assertMessage("BoolFail.cg:10 in BoolFail: (v < 2) == (v < 1) [cycle 0]",
				InlinedMeaningTests.simulate(FAILING));
	}

	@Test
	public void failedBoolComparisonPrintsNoValues_verilog() throws Exception {
		assertMessage("BoolFail.cg:10 in BoolFail: (x < 2) == (x < 1)", InlinedMeaningTests.runVerilog(FAILING));
	}

	@Test
	public void failedBoolComparisonPrintsNoValues_vhdl() throws Exception {
		assertMessage("BoolFail.cg:10 in BoolFail: (x < 2) == (x < 1)", InlinedMeaningTests.runVhdl(FAILING));
	}

	private static void assertPrinted(String log) {
		// GHDL puts the source position in front of what a design prints
		List<String> printed = log.lines().map(line -> line.replaceFirst("^.*\\(report note\\): ", ""))
				.filter(Pattern.compile("^P[0-9] ").asPredicate()).map(String::strip).collect(Collectors.toList());
		assertEquals(log, PRINTED, printed);
	}

	/** The failure message ends where {@code message} does: no operand values after it. */
	private static void assertMessage(String message, String log) {
		assertTrue(log, log.lines().anyMatch(line -> line.strip().endsWith(message)));
	}
}
