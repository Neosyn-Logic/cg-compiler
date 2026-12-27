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
 * What a failing or stalled test harness says, the same in Fast Sim, iverilog and GHDL.
 */
public class HarnessDiagnosticsTests {

	/** A task reading one push input and writing one push output, a vector per port. */
	private static String task(String name, String a, String y, String extra) {
		return "package t353;\ntask " + name + " {\n"
				+ "	properties { test: { a: [ " + a + " ], " + y + extra + " } }\n"
				+ "	in push u8 a; in push u8 b; out push u8 y; u8 n = 0;\n"
				+ "	void loop() { u8 v = a.read(); u8 w = b.read(); y.write(v + w); }\n}\n";
	}

	private static final String[][] FIXTURES = {
		// a correct design: silent
		{ "Good", task("Good", "1, 2, 3", "y: [ 11, 22, 33 ]", ", b: [ 10, 20, 30 ]") },
		// the third output is wrong: the line names the inputs of that vector
		{ "WrongOutput", task("WrongOutput", "1, 2, 3", "y: [ 11, 22, 99 ]", ", b: [ 10, 20, 30 ]") },
		// y's vector is one entry longer than the writes: the run stalls, and says how
		{ "LongerOutput", task("LongerOutput", "1, 2, 3", "y: [ 11, 22, 33, 44 ]", ", b: [ 10, 20, 30 ]") },
		// x's vector ends before the outputs do
		{ "ShortInput", task("ShortInput", "1, 2", "y: [ 11, 22, 33 ]", ", b: [ 10, 20, 30 ]") },
		// an input without a vector
		{ "NoInputVector", task("NoInputVector", "1, 2, 3", "y: [ 1, 2, 3 ]", "") } };

	private static final String[][] PUSH_FIXTURES = {
		// A push input read in 1 of the 2 cycles of the loop: entries 2 and 4 are lost
		{ "PushFence", fenced("PushFence", "push", "1, 2, 3, 4", "1, 2, 3, 4") },
		{ "PushFenceStall", fenced("PushFenceStall", "push", "1, 2, 3, 4", "1, 3, 5") },
		// the same task on a stream input: its sender waits, nothing is lost, nothing is said
		{ "StreamFence", fenced("StreamFence", "stream", "1, 2, 3, 4", "1, 2, 3, 4") } };

	/** A task that reads, takes a cycle, then writes. */
	private static String fenced(String name, String kind, String a, String y) {
		return "package t353;\ntask " + name + " {\n"
				+ "	properties { test: { a: [ " + a + " ], y: [ " + y + " ] } }\n"
				+ "	in " + kind + " u8 a; out push u8 y;\n"
				+ "	void loop() { u8 x = a.read(); fence; y.write(x); fence; }\n}\n";
	}

	private static final String NOTE = "input 'a' is a push input the task reads in only 1 of 2 cycles of its loop: "
			+ "entries driven in the other cycles are never read (a push sender never waits), so later outputs are "
			+ "shifted or missing. Use 'in stream' (it has a ready) or give the task a state that reads 'a' every "
			+ "cycle.";

	/** Gives y one more write after its vector: a NEW value, the same value, a new value allowed by cg-allow. */
	private static String extraWrite(String name, String second, String allow) {
		return "package t353;\ntask " + name + " {\n"
				+ "	properties { test: { a: [ 1, 2, 3 ], b: [ 10, 20, 30 ],\n" + allow
				+ "		y: [ 11, 22, 33 ] } }\n"
				+ "	in push u8 a; in push u8 b; out push u8 y; u8 n = 0;\n"
				+ "	void loop() { u8 v = a.read(); u8 w = b.read(); y.write(v + w);"
				+ " if (n == 2) { y.write(" + second + "); } n = n + 1; }\n}\n";
	}

	private static final String WARNING = "warning [tooManyWrites] output 'y' wrote a new value (0) at cycle ";
	private static final String WARNING_TAIL = " after its vector's 3 entries were checked and every input vector "
			+ "was used;"
			+ " if it is free-running, add more expected values or put // cg-allow tooManyWrites: <reason> above "
			+ "its vector entry";

	/** The too-many-writes WARNING, the same line in all three simulators, the verdict unchanged. */
	@Test
	public void tooManyWritesWarningIsTheSameInEverySimulator() throws Exception {
		Path lspJar = requireLspJar();
		Assume.assumeTrue("iverilog not available", available("iverilog", "-V"));
		Assume.assumeTrue("ghdl not available", available("ghdl", "--version"));
		Path projectDir = Files.createTempDirectory("harness-toomany-");
		try {
			Path pkgDir = projectDir.resolve("src/t353");
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "harness-toomany");
			writeUtf8(pkgDir.resolve("Fires.cg"), extraWrite("Fires", "0", ""));
			writeUtf8(pkgDir.resolve("Held.cg"), extraWrite("Held", "33", ""));
			writeUtf8(pkgDir.resolve("Allowed.cg"),
					extraWrite("Allowed", "0", "		// cg-allow tooManyWrites: the extra write is intended\n"));
			Path outV = projectDir.resolve("out-verilog");
			Path outH = projectDir.resolve("out-vhdl");
			assertTrue(runLspGenerate(lspJar, projectDir, outV, "verilog").contains("Success!"));
			assertTrue(runLspGenerate(lspJar, projectDir, outH, "vhdl").contains("Success!"));

			String[] sims = all(lspJar, pkgDir, projectDir, outV, outH, "Fires");
			assertTrue("Fires: simulate\n" + sims[0], sims[0].contains("Simulation completed successfully."));
			for (String s : sims) {
				assertTrue("Fires\n" + s, s.contains(WARNING) && s.contains(WARNING_TAIL));
				assertTrue("Fires has no failure\n" + s, !s.contains("testMismatch") && !s.contains("testStall"));
			}
			assertTrue("Fires: verilog ends\n" + sims[1], sims[1].contains("[terminate]"));
			assertTrue("Fires: vhdl ends\n" + sims[2], sims[2].contains("[terminate]"));
			// the very same line, cycle number included
			String line = sims[0].lines().filter(l -> l.startsWith("warning [tooManyWrites]")).findFirst().get();
			assertTrue("verilog: " + line, sims[1].contains(line));
			assertTrue("vhdl: " + line, sims[2].contains(line));

			for (String name : new String[] { "Held", "Allowed" }) {
				sims = all(lspJar, pkgDir, projectDir, outV, outH, name);
				for (String s : sims) {
					assertTrue(name + "\n" + s, !s.contains("tooManyWrites"));
				}
				assertTrue(name + ": verilog ends\n" + sims[1], sims[1].contains("[terminate]"));
				assertTrue(name + ": vhdl ends\n" + sims[2], sims[2].contains("[terminate]"));
			}
		} finally {
			deleteRecursive(projectDir);
		}
	}

	@Test
	public void harnessMessagesAreTheSameInEverySimulator() throws Exception {
		Path lspJar = requireLspJar();
		Assume.assumeTrue("iverilog not available", available("iverilog", "-V"));
		Assume.assumeTrue("ghdl not available", available("ghdl", "--version"));
		Path projectDir = Files.createTempDirectory("harness-diag-");
		try {
			Path pkgDir = projectDir.resolve("src/t353");
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "harness-diag");
			for (String[] f : FIXTURES) {
				writeUtf8(pkgDir.resolve(f[0] + ".cg"), f[1]);
			}
			Path outV = projectDir.resolve("out-verilog");
			Path outH = projectDir.resolve("out-vhdl");
			assertTrue(runLspGenerate(lspJar, projectDir, outV, "verilog").contains("Success!"));
			assertTrue(runLspGenerate(lspJar, projectDir, outH, "vhdl").contains("Success!"));

			Built built = new Built(lspJar, pkgDir, projectDir, outV, outH);
			assertGoodDesignStaysSilent(built);
			assertMismatchNamesTheInputs(built);
			assertStallSaysHowManyWritesRanOut(built);
			assertInputWithoutVectorIsNamed(built);
		} finally {
			deleteRecursive(projectDir);
		}
	}

	/** The generated project of the fixtures, and how to run one of them in the three simulators. */
	private static final class Built {
		private final Path lspJar;
		private final Path pkgDir;
		private final Path projectDir;
		private final Path outV;
		private final Path outH;

		Built(Path lspJar, Path pkgDir, Path projectDir, Path outV, Path outH) {
			this.lspJar = lspJar;
			this.pkgDir = pkgDir;
			this.projectDir = projectDir;
			this.outV = outV;
			this.outH = outH;
		}

		/** The outputs of Fast Sim, iverilog and GHDL, in that order. */
		String[] simulate(String name) throws Exception {
			return all(lspJar, pkgDir, projectDir, outV, outH, name);
		}
	}

	/** A correct design stays silent in all three. */
	private static void assertGoodDesignStaysSilent(Built built) throws Exception {
		String[] sims = built.simulate("Good");
		assertTrue("Good: simulate\n" + sims[0], sims[0].contains("Simulation completed successfully.")
				&& !sims[0].contains("testStall") && !sims[0].contains("testMismatch")
				&& !sims[0].contains("warning"));
		assertTrue("Good: verilog\n" + sims[1], sims[1].contains("[terminate]") && !sims[1].contains("testStall"));
		assertTrue("Good: vhdl\n" + sims[2], sims[2].contains("[terminate]") && !sims[2].contains("testStall"));
	}

	/** The mismatch names the inputs of its vector. */
	private static void assertMismatchNamesTheInputs(Built built) throws Exception {
		for (String s : built.simulate("WrongOutput")) {
			assertTrue("WrongOutput\n" + s,
					s.contains("[testMismatch] port y [vector 2]: expected 99, got 33; "
							+ "inputs at vector 2: a=3 b=30"));
		}
	}

	/** The stall says how many writes, how many entries, and where the inputs ran out. */
	private static void assertStallSaysHowManyWritesRanOut(Built built) throws Exception {
		for (String name : new String[] { "LongerOutput", "ShortInput" }) {
			boolean longer = "LongerOutput".equals(name);
			String writes = longer ? "written 3 times" : "written 2 times";
			String entries = longer ? "its vector has 4 entries" : "its vector has 3 entries";
			String ran = longer ? "input 'a' had 3 vector entries; they ran out at cycle "
					: "input 'a' had 2 vector entries; they ran out at cycle ";
			for (String s : built.simulate(name)) {
				assertTrue(name + "\n" + s, s.contains("[testStall] output 'y' " + writes)
						&& s.contains(entries) && s.contains(ran) && s.contains("WRITE order"));
			}
		}
	}

	/** The input without a vector is named at check time, and the stall says so too. */
	private static void assertInputWithoutVectorIsNamed(Built built) throws Exception {
		String[] sims = built.simulate("NoInputVector");
		assertTrue("NoInputVector\n" + sims[0],
				sims[0].contains("missing test values for port \"b\": input \"b\" has no vector"));
		for (String s : sims) {
			assertTrue("NoInputVector\n" + s, s.contains("input 'b' has no vector."));
		}
	}

	/** Its own project, so the editor warning of one fixture does not reach the others. */
	@Test
	public void pushInputReadInSomeCyclesIsExplained() throws Exception {
		Path lspJar = requireLspJar();
		Assume.assumeTrue("iverilog not available", available("iverilog", "-V"));
		Assume.assumeTrue("ghdl not available", available("ghdl", "--version"));
		Path projectDir = Files.createTempDirectory("harness-diag-push-");
		try {
			Path pkgDir = projectDir.resolve("src/t353");
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "harness-diag-push");
			for (String[] f : PUSH_FIXTURES) {
				writeUtf8(pkgDir.resolve(f[0] + ".cg"), f[1]);
			}
			Path outV = projectDir.resolve("out-verilog");
			Path outH = projectDir.resolve("out-vhdl");
			assertTrue(runLspGenerate(lspJar, projectDir, outV, "verilog").contains("Success!"));
			assertTrue(runLspGenerate(lspJar, projectDir, outH, "vhdl").contains("Success!"));
			String[] sims;
			// the failing push-input task says why, the same line in all three; the editor warns
			sims = all(lspJar, pkgDir, projectDir, outV, outH, "PushFence");
			assertTrue("PushFence warning\n" + sims[0], sims[0].contains("PushFence.cg:") && sims[0].contains(NOTE));
			for (String s : sims) {
				assertTrue("PushFence\n" + s, s.contains("[testMismatch] port y [vector 1]") && s.contains(NOTE));
			}
			sims = all(lspJar, pkgDir, projectDir, outV, outH, "PushFenceStall");
			for (String s : sims) {
				assertTrue("PushFenceStall\n" + s, s.contains("[testStall] output 'y' written 2 times")
						&& s.contains(NOTE));
			}
			// a stream input, and a task that reads every cycle (Good above): nothing about it
			sims = all(lspJar, pkgDir, projectDir, outV, outH, "StreamFence");
			assertTrue("StreamFence\n" + sims[0], sims[0].contains("Simulation completed successfully.")
					&& !sims[0].contains("StreamFence.cg:5: input 'a' is a push input")
					&& !sims[0].contains("[testMismatch]"));
			assertTrue("StreamFence\n" + sims[1], !sims[1].contains("push input"));
			assertTrue("StreamFence\n" + sims[2], !sims[2].contains("push input"));
		} finally {
			deleteRecursive(projectDir);
		}
	}

	private static String[] all(Path lspJar, Path pkgDir, Path projectDir, Path outV, Path outH, String name)
			throws Exception {
		return new String[] { runLspSimulate(lspJar, pkgDir.resolve(name + ".cg")),
				runVerilog(projectDir, outV, name), runVhdl(projectDir, outH, name) };
	}

	/** A task top: its testbench instantiates the task module, so every generated .v goes in. */
	private static String runVerilog(Path projectDir, Path out, String top) throws Exception {
		List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-s", top + "_tb", "-o",
				projectDir.resolve(top + ".vvp").toString()));
		try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
			cmd.addAll(walk.map(Path::toString).filter(p -> p.endsWith(".v")).sorted()
					.collect(Collectors.toList()));
		}
		cmd.add(out.resolve("testbench/t353/" + top + ".tb.v").toString());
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
		files.add(out.resolve("testbench/t353/" + top + ".tb.vhd").toString());
		for (String f : files) {
			String a = run(ghdl(work, "-a", f), projectDir);
			assertTrue(top + ": ghdl -a " + f + "\n" + a, lastExit == 0);
		}
		String e = run(ghdl(work, "-e", top + "_tb"), projectDir);
		assertTrue(top + ": ghdl -e\n" + e, lastExit == 0);
		List<String> r = ghdl(work, "-r", top + "_tb");
		r.add("--stop-time=20ms");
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
