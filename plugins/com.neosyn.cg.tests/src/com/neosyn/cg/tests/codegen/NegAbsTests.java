/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;
import static com.neosyn.cg.tests.LspTestSupport.findWorkspaceRoot;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * {@code if (diff < 0) { diff = -diff; }} in a test monitor passed {@code check} and
 * failed {@code simulate} with "code generation failed for actor ... -1". {@code -x} is typed one
 * bit wider than x (an i32 gives an i33, held in a long); Fast Sim negated it in the operand's int
 * slot and ASM failed building the stack frames. The fixture (tools/qa/repro/T364/NegAbs.cg) takes
 * |v - 5| of five values and asserts each: Fast Sim, Verilog (iverilog) and VHDL (GHDL) must all
 * pass it.
 */
public class NegAbsTests {

	private static final String TOP = "NegAbs";

	@Test
	public void negatedValueRunsInAllThreeSimulators() throws Exception {
		Path lspJar = requireLspJar();
		Assume.assumeTrue("iverilog not available", available("iverilog", "-V"));
		Assume.assumeTrue("ghdl not available", available("ghdl", "--version"));
		Path fixtures = findWorkspaceRoot().resolve("tools/qa/repro/T364");
		Assume.assumeTrue("fixture missing: " + fixtures, Files.isDirectory(fixtures));
		Path projectDir = Files.createTempDirectory("neg-abs-");
		try {
			Path pkgDir = projectDir.resolve("src/t364");
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "neg-abs");
			Files.copy(fixtures.resolve(TOP + ".cg"), pkgDir.resolve(TOP + ".cg"));
			Path outV = projectDir.resolve("out-verilog");
			Path outH = projectDir.resolve("out-vhdl");
			assertTrue(runLspGenerate(lspJar, projectDir, outV, "verilog").contains("Success!"));
			assertTrue(runLspGenerate(lspJar, projectDir, outH, "vhdl").contains("Success!"));

			String sim = runLspSimulate(lspJar, pkgDir.resolve(TOP + ".cg"));
			assertTrue("simulate\n" + sim,
					sim.contains("Simulation completed successfully.") && sim.contains("Checks executed: 5"));
			String verilog = runVerilog(projectDir, outV, TOP);
			assertTrue("verilog\n" + verilog, !verilog.contains("Assertion failed")
					&& verilog.contains("[terminate]") && count(verilog) == 5);
			String vhdl = runVhdl(projectDir, outH, TOP);
			assertTrue("vhdl\n" + vhdl, !vhdl.contains("assertion failure")
					&& vhdl.contains("[terminate]") && count(vhdl) == 5);
		} finally {
			deleteRecursive(projectDir);
		}
	}

	private static int count(String log) {
		Matcher m = Pattern.compile("\\[check\\] ").matcher(log);
		int n = 0;
		while (m.find()) {
			n++;
		}
		return n;
	}

	/** A test network: its testbench file holds the network module too, so the network's own .v stays out. */
	private static String runVerilog(Path projectDir, Path out, String top) throws Exception {
		List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-s", top + "_tb", "-o",
				projectDir.resolve(top + ".vvp").toString()));
		try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
			cmd.addAll(walk.map(Path::toString).filter(p -> p.endsWith(".v") && !p.endsWith("/" + top + ".v")).sorted()
					.collect(Collectors.toList()));
		}
		cmd.add(out.resolve("testbench/t364/" + top + ".tb.v").toString());
		String build = run(cmd, projectDir);
		assertTrue(top + ": iverilog build\n" + build, lastExit == 0);
		return run(List.of("vvp", "-n", projectDir.resolve(top + ".vvp").toString()), projectDir);
	}

	private static String runVhdl(Path projectDir, Path out, String top) throws Exception {
		Path work = Files.createDirectories(projectDir.resolve("work-" + top));
		List<String> files = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(out.resolve("vhdl-gen"))) {
			files.addAll(walk.map(Path::toString).filter(p -> p.endsWith(".vhd") && !p.endsWith("/" + top
					+ ".vhd")).sorted()
					.collect(Collectors.toList()));
		}
		files.add(out.resolve("testbench/t364/" + top + ".tb.vhd").toString());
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
