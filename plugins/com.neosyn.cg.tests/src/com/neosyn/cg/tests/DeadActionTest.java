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
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.name.Named;
import com.neosyn.cg.cg.Module;
import com.neosyn.core.ICodeGenerator;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.xtext.generator.IGenerator;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The if-scheduler develops a cycle into one action per combination of the arms of
 * its port-touching {@code if}s; an if/else that sets a flag in one arm, followed by {@code if (flag)},
 * gives two combinations that cannot happen. Their guards fold to false, and Verilog and VHDL printed
 * their whole bodies behind {@code if (1'b0)} / {@code elsif false} (Rv32iCpu: 11 of 23 actions, 5332
 * of 11330 lines). The checks: neither language prints them, the two live actions are still there,
 * and the network still behaves (Verilog simulation; the bytecode simulation is a regress.sh row).
 */
@InjectWith(CustomCgInjectorProvider.class)
@RunWith(XtextRunner.class)
public class DeadActionTest extends AbstractVerilogCodegenTest {

	private static final String DIR = "verilog-gen/com/neosyn/test/codegen/";

	@Test
	public void verilogPrintsNoActionGuardedByFalse() throws Exception {
		generate();
		String dut = read(DIR + "DeadAction_dut.v");
		assertFalse("no action behind a constant-false guard:\n" + dut, dut.contains("(1'b0)) begin")
				|| dut.contains("if (1'b0) begin"));
		// one guard each: `k >= 128` and `k < 128` (an else on the same source line repeats no `// line 28`)
		assertEquals("the two live actions, and only them:\n" + dut, 2, count(dut, "(src_op_valid && (src_op "));
		assertTrue("each port still written:\n" + dut,
				dut.contains("hi_valid <=") && dut.contains("lo_valid <=") && dut.contains("tag_valid <="));
	}

	@Test
	public void networkStillBehaves() throws Exception {
		Assume.assumeTrue("iverilog not available", available("iverilog", "-V"));
		generate();
		File tb = new File(outputPath, "dead_action_tb.v");
		Files.write(tb.toPath(), String.join("\n",
				"`timescale 1ns/1ps",
				"module tb;",
				"  reg clock = 0, reset_n = 0;",
				"  DeadAction top(.clock(clock), .reset_n(reset_n));",
				"  always #5 clock = ~clock;",
				"  initial begin #22 reset_n = 1; end",
				"  always @(posedge clock) if (top.chk.finished) begin",
				"    $display(\"RESULT finished seen %0d highs %0d\", top.chk.seen, top.chk.highs); $finish;",
				"  end",
				"  initial begin #20000 $display(\"RESULT TIMEOUT\"); $finish; end",
				"endmodule", "").getBytes(StandardCharsets.UTF_8));
		File vvp = new File(outputPath, "dead_action.vvp");
		String dir = new File(outputPath, DIR).getPath();
		String build = run(Arrays.asList("iverilog", "-g2012", "-o", vvp.getPath(), "-s", "tb", "-y", dir, "-I", dir,
				tb.getPath(), new File(dir, "DeadAction.v").getPath()));
		assertTrue("the design must elaborate:\n" + build, vvp.isFile());
		String sim = run(Arrays.asList("vvp", "-n", vvp.getPath()));
		assertFalse("every check passes:\n" + sim, sim.contains("Assertion failed"));
		assertTrue("300 values seen, 128 of them high (with their tag):\n" + sim,
				sim.contains("RESULT finished seen 300 highs 128"));
	}

	private void generate() throws Exception {
		generateNetworks("com/neosyn/test/codegen/DeadAction.cg", "com.neosyn.test.codegen.DeadAction");
	}

	private static int count(String haystack, String needle) {
		int n = 0;
		for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + needle.length())) {
			n++;
		}
		return n;
	}

	private String read(String relative) throws Exception {
		return new String(Files.readAllBytes(Paths.get(outputPath, relative)), StandardCharsets.UTF_8);
	}

	private static boolean available(String... command) {
		try {
			Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
			return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
		} catch (Exception e) {
			return false;
		}
	}

	/** Runs a command with stdin closed (vvp's $stop would otherwise wait on it), 120 s bound. */
	private static String run(List<String> command) throws Exception {
		ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true)
				.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
		Process p = pb.start();
		byte[] out = p.getInputStream().readAllBytes();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
		}
		return new String(out, StandardCharsets.UTF_8);
	}
}
