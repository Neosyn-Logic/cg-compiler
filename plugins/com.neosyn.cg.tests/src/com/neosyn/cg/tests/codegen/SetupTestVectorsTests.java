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
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * Test vectors on a task that has a setup(); see {@link #vectorsStartWhenSetupIsDone}.
 */
public class SetupTestVectorsTests {

	private static final String[][] FIXTURES = {
		// {name, source}
		{ "SetupOneCycle", "package t351;\n"
					+ "task SetupOneCycle {\n"
					+ "	properties { test: { a: [ 5, 6, 7 ], y: [ 5, 6, 7 ] } }\n"
					+ "	in push u8 a; out push u8 y; u8 n;\n"
					+ "	void setup() { n = 0; }\n"
					+ "	void loop() { u8 v = a.read(); y.write(v); }\n}\n" },
		{ "SetupFence", "package t351;\n"
					+ "task SetupFence {\n"
					+ "	properties { test: { a: [ 5, 6, 7 ], y: [ 5, 6, 7 ] } }\n"
					+ "	in push u8 a; out push u8 y; u8 n; u8 m;\n"
					+ "	void setup() { n = 0; fence; m = 1; fence; n = m; }\n"
					+ "	void loop() { u8 v = a.read(); y.write(v); }\n}\n" },
		{ "SetupThreeInputs", "package t351;\n"
					+ "task SetupThreeInputs {\n"
					+ "	properties { test: { a: [ 1, 2, 3, 4 ], b: [ 10, 20, 30, 40 ], c: [ 100, 200, 300, 400 ],"
					+ " y: [ 111, 222, 333, 444 ] } }\n"
					+ "	in push int<32> a; in push int<32> b; in push int<32> c; out push int<32> y;\n"
					+ "	u8 i; u8 j;\n"
					+ "	void setup() { i = 0; j = 0; }\n"
					+ "	void loop() { y.write(a.read() + b.read() + c.read()); }\n}\n" },
		{ "NoSetup", "package t351;\n"
					+ "task NoSetup {\n"
					+ "	properties { test: { a: [ 5, 6, 7 ], y: [ 5, 6, 7 ] } }\n"
					+ "	in push u8 a; out push u8 y; u8 n = 0;\n"
					+ "	void loop() { u8 v = a.read(); y.write(v); }\n}\n" } };

	/**
	 * A task with a setup() spends its first cycle(s) there and a push input has no
	 * buffer, so a harness that drove vector 0 meanwhile lost it and every read was one entry late.
	 * The harness now starts presenting once the task's loop() runs: Fast Sim, Verilog and VHDL.
	 */
	@Test
	public void vectorsStartWhenSetupIsDone() throws Exception {
		Path lspJar = requireLspJar();
		Assume.assumeTrue("iverilog not available", available("iverilog", "-V"));
		Assume.assumeTrue("ghdl not available", available("ghdl", "--version"));
		Path projectDir = Files.createTempDirectory("setup-vectors-");
		try {
			Path pkgDir = projectDir.resolve("src/t351");
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "setup-vectors");
			for (String[] f : FIXTURES) {
				writeUtf8(pkgDir.resolve(f[0] + ".cg"), f[1]);
			}
			Path outV = projectDir.resolve("out-verilog");
			Path outH = projectDir.resolve("out-vhdl");
			assertTrue(runLspGenerate(lspJar, projectDir, outV, "verilog").contains("Success!"));
			assertTrue(runLspGenerate(lspJar, projectDir, outH, "vhdl").contains("Success!"));
			for (String[] f : FIXTURES) {
				String name = f[0];
				String sim = runLspSimulate(lspJar, pkgDir.resolve(name + ".cg"));
				String verilog = runVerilog(projectDir, outV, name);
				String vhdl = runVhdl(projectDir, outH, name);
				assertTrue(name + ": simulate\n" + sim, sim.contains("Simulation completed successfully.")
						&& sim.contains("[vector 0]") && !sim.contains("Assertion failed"));
				assertTrue(name + ": verilog\n" + verilog, !verilog.contains("Assertion failed")
						&& verilog.contains("[terminate]") && verilog.contains("[vector 0]"));
				assertTrue(name + ": vhdl\n" + vhdl, !vhdl.contains("assertion failure")
						&& vhdl.contains("[terminate]") && vhdl.contains("[vector 0]"));
			}
		} finally {
			deleteRecursive(projectDir);
		}
	}

	/** A task top: its testbench instantiates the task module, so every generated .v goes in. */
	private static String runVerilog(Path projectDir, Path out, String top) throws Exception {
		List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-s", top + "_tb", "-o",
				projectDir.resolve(top + ".vvp").toString()));
		try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
			cmd.addAll(walk.map(Path::toString).filter(p -> p.endsWith(".v")).sorted()
					.collect(Collectors.toList()));
		}
		cmd.add(out.resolve("testbench/t351/" + top + ".tb.v").toString());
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
		files.add(out.resolve("testbench/t351/" + top + ".tb.vhd").toString());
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
