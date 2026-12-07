/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static com.neosyn.cg.tests.LspTestSupport.findWorkspaceRoot;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Assume;
import org.junit.Test;

/**
 * TRAPS T226: each output port's test vector lists that port's writes, in order, so each port
 * must be checked on its own writes. The checker used to be ONE FSM reading vector i of every
 * output at once: a task writing `every` on each input and `odd` on odd inputs lost the `every`
 * values written while it waited for `odd` (push has no back-pressure) and failed a correct
 * design. Now two or more checked outputs get one checker each, and the run ends when ALL have
 * seen their last vector -- in the simulator, in Verilog (iverilog) and in VHDL (GHDL).
 * Fixtures in tools/qa/repro/T226: TwoRates (push; the first-declared checker finishes last),
 * TwoRatesStream (stream; the first-declared checker finishes FIRST, so the run must wait for
 * the other), ThreeRates (three rates and an output with no vector), BareBeside (a BARE output
 * checked beside a stream one: it has no write to wait for, so it must stay in lock-step -- split
 * off it was sampled on cycle 0; the 8088's InstructionQueue is this shape), and TwoRatesBad (a
 * wrong vector: must FAIL everywhere).
 */
public class VectorOutputRatesTests {

	/** test top -> number of checks a passing run makes; 0 = the run must FAIL on odd == 6 */
	private static final Object[][] TOPS = {
			{ "TwoRates", 9 },
			{ "TwoRatesStream", 7 },
			{ "ThreeRates", 11 },
			{ "BareBeside", 6 },
			{ "TwoRatesBad", 0 } };

	private static final Pattern CHECK = Pattern.compile("(?m)^port \\w+ \\[vector \\d+\\] expected ");

	@Test
	public void eachOutputIsCheckedOnItsOwnWrites() throws Exception {
		Path lspJar = requireLspJar();
		Assume.assumeTrue("iverilog not available", available("iverilog", "-V"));
		Assume.assumeTrue("ghdl not available", available("ghdl", "--version"));
		Path fixtures = findWorkspaceRoot().resolve("tools/qa/repro/T226");
		Path projectDir = Files.createTempDirectory("vector-rates-");
		try {
			Path pkgDir = projectDir.resolve("src/t226");
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "vector-rates");
			for (Object[] top : TOPS) {
				Files.copy(fixtures.resolve(top[0] + ".cg"), pkgDir.resolve(top[0] + ".cg"));
			}
			Path outV = projectDir.resolve("out-verilog");
			Path outH = projectDir.resolve("out-vhdl");
			assertTrue(runLspGenerate(lspJar, projectDir, outV, "verilog").contains("Success!"));
			assertTrue(runLspGenerate(lspJar, projectDir, outH, "vhdl").contains("Success!"));

			for (Object[] top : TOPS) {
				String name = (String) top[0];
				int checks = (Integer) top[1];

				String sim = runLspSimulate(lspJar, pkgDir.resolve(name + ".cg"));
				String verilog = runVerilog(projectDir, outV, name);
				String vhdl = runVhdl(projectDir, outH, name);
				if (checks > 0) {
					assertTrue(name + ": simulate\n" + sim, sim.contains("Simulation completed successfully.")
							&& sim.contains("Checks executed: " + checks) && count(sim) == checks);
					assertTrue(name + ": verilog\n" + verilog, !verilog.contains("Assertion failed")
							&& verilog.contains("[terminate]") && count(verilog) == checks);
					assertTrue(name + ": vhdl\n" + vhdl, !vhdl.contains("assertion failure")
							&& vhdl.contains("[terminate]") && count(vhdl) == checks);
				} else {
					assertTrue(name + ": simulate must fail on odd\n" + sim, sim.contains("odd == 6"));
					assertTrue(name + ": verilog must fail on odd\n" + verilog,
							verilog.contains("Assertion failed: ") && verilog.contains("odd == 6"));
					assertTrue(name + ": vhdl must fail on odd\n" + vhdl,
							vhdl.contains("assertion failure") && vhdl.contains("odd == 6"));
				}
			}
		} finally {
			deleteRecursive(projectDir);
		}
	}

	private static int count(String log) {
		Matcher m = CHECK.matcher(log);
		int n = 0;
		while (m.find()) {
			n++;
		}
		return n;
	}

	/** A task top: its testbench instantiates the task module, so every generated .v goes in. */
	private static String runVerilog(Path projectDir, Path out, String top) throws Exception {
		List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-s", top + "_tb", "-o",
				projectDir.resolve(top + ".vvp").toString()));
		try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
			cmd.addAll(walk.map(Path::toString).filter(p -> p.endsWith(".v")).sorted()
					.collect(Collectors.toList()));
		}
		cmd.add(out.resolve("testbench/t226/" + top + ".tb.v").toString());
		String build = run(cmd, projectDir);
		assertTrue(top + ": iverilog build\n" + build, lastExit == 0);
		return run(List.of("vvp", "-n", projectDir.resolve(top + ".vvp").toString()), projectDir);
	}

	private static String runVhdl(Path projectDir, Path out, String top) throws Exception {
		Path work = Files.createDirectories(projectDir.resolve("work-" + top));
		List<String> files = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(out.resolve("vhdl-gen"))) {
			files.addAll(walk.map(Path::toString).filter(p -> p.endsWith(".vhd")).sorted()
					.collect(Collectors.toList()));
		}
		files.add(out.resolve("testbench/t226/" + top + ".tb.vhd").toString());
		for (String f : files) {
			String a = run(ghdl(work, "-a", f), projectDir);
			assertTrue(top + ": ghdl -a " + f + "\n" + a, lastExit == 0);
		}
		String e = run(ghdl(work, "-e", top + "_tb"), projectDir);
		assertTrue(top + ": ghdl -e\n" + e, lastExit == 0);
		List<String> r = ghdl(work, "-r", top + "_tb");
		r.add("--stop-time=200us");
		return run(r, projectDir);
	}

	private static List<String> ghdl(Path work, String command, String target) {
		return new ArrayList<>(List.of("ghdl", command, "--std=08", "-fsynopsys", "-frelaxed",
				"--workdir=" + work, target));
	}

	private static boolean available(String tool, String flag) {
		try {
			Process p = new ProcessBuilder(tool, flag).redirectErrorStream(true).start();
			p.getInputStream().readAllBytes();
			return p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0;
		} catch (IOException | InterruptedException e) {
			return false;
		}
	}

	private static String runLspSimulate(Path lspJar, Path entry) throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder("java", "-jar", lspJar.toString(), "simulate",
				entry.toAbsolutePath().toString());
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.redirectErrorStream(true);
		Process p = pb.start();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			fail("LSP simulate timed out after 120s");
		}
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}

	private static int lastExit;

	private static String run(List<String> command, Path cwd) throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.directory(cwd.toFile());
		pb.redirectErrorStream(true);
		Process p = pb.start();
		// a failed assert makes the Verilog testbench call $stop, and vvp then waits for a command
		// on stdin: close it, or FramedVectorsBadLast hangs until the timeout
		p.getOutputStream().close();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			fail("timed out: " + command);
		}
		lastExit = p.exitValue();
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}

	// --- helpers ---

	private static void writeProject(Path projectDir, String name) throws IOException {
		writeUtf8(projectDir.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<projectDescription><name>" + name + "</name></projectDescription>\n");
	}

	private static String runLspGenerate(Path lspJar, Path entry, Path outputDir, String target)
			throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(
				"java", "-jar", lspJar.toString(),
				"generate", entry.toAbsolutePath().toString(),
				"--target", target,
				"--output", outputDir.toAbsolutePath().toString());
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.redirectErrorStream(true);
		Process p = pb.start();
		boolean done = p.waitFor(120, TimeUnit.SECONDS);
		if (!done) {
			p.destroyForcibly();
			fail("LSP generate timed out after 120s");
		}
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}
}
