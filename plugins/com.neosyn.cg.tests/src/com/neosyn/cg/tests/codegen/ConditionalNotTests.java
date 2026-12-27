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
 * A {@code ~} in an arm of {@code ?:} is computed at the width of what receives the {@code ?:}, on Fast Sim,
 * iverilog and GHDL. The fixture is tools/qa/repro/ternary/ArmNot.cg. An HDL leg is skipped when its
 * simulator is not installed.
 */
public class ConditionalNotTests {

	private static final String FIXTURE = "ternary/ArmNot";
	/** 2 vectors of 32 output ports, and 28 asserts in each of the 2 passes. */
	private static final int CHECKS = 120;

	private static final List<String> PRINTED = List.of(
			"var16 65280",
			"other 1",
			"both 65280",
			"nested 65280",
			"wide -256",
			"int32 -256",
			"narrow 12",
			"same 0",
			"named 65280",
			"lit -1",
			"lit16 65535",
			"signed16 0",
			"state 65280",
			"element 65280",
			"field 65280",
			"arg 65280",
			"result 65280",
			"cast 65280",
			"andw 4096",
			"orw 65535",
			"xorw 61439",
			"addw 4095",
			"addone 65281",
			"subw 4607",
			"andv 4096",
			"sum 256",
			"diff 55",
			"product 65025");

	@Test
	public void armIsInvertedAtTheWidthItGoesIntoOnFastSim() throws Exception {
		assertPrinted(InlinedMeaningTests.simulator(FIXTURE, CHECKS));
	}

	@Test
	public void armIsInvertedAtTheWidthItGoesIntoInVerilog() throws Exception {
		assertPrinted(InlinedMeaningTests.verilog(FIXTURE));
	}

	@Test
	public void armIsInvertedAtTheWidthItGoesIntoInVhdl() throws Exception {
		assertPrinted(InlinedMeaningTests.vhdl(FIXTURE));
	}

	/** Each print() line, the same in both passes of the loop. */
	private static void assertPrinted(String log) {
		// GHDL puts the source position in front of what a design prints
		List<String> printed = log.lines().map(line -> line.replaceFirst("^.*\\(report note\\): ", ""))
				.filter(Pattern.compile("^[a-z0-9]+ -?[0-9]+ *$").asPredicate()).map(String::strip).distinct()
				.collect(Collectors.toList());
		assertEquals(log, PRINTED, printed);
	}
}
