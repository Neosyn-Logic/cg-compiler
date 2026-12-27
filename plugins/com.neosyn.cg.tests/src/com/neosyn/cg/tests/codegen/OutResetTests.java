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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * `out bool txd = true;` is the reset value of a bare output. The fixture
 * tools/qa/repro/P266/OutReset.cg is a test NETWORK whose monitor samples `txd` (true) and `x` (0x5A)
 * before the task wrote anything, then after the writes; the same run on Fast Sim, iverilog and GHDL.
 */
public class OutResetTests {

	@Test
	public void aBareOutputStartsAtItsResetValue_simulator() throws Exception {
		Path project = setUp();
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/p266/OutReset.cg").toString()), project);
			assertFalse("#266: the reset value of a bare output differs in Fast Sim\n" + sim,
					sim.contains("Assertion failed"));
			// four values: a run that checked nothing (or did not compile) must not pass
			assertTrue("the simulator must check every vector\n" + sim, sim.contains("Checks executed: 4"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void aBareOutputStartsAtItsResetValue_verilog() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path tb = find(out, "OutReset.tb.v", log);
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-o", "m.vvp", tb.toString()));
			try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
				walk.map(Path::toString).filter(p -> p.endsWith(".v") && !p.endsWith("/OutReset.v")).sorted()
						.forEach(cmd::add);
			}
			String built = run(cmd, out);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			check("Verilog", run(List.of("vvp", "-n", "m.vvp"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void aBareOutputStartsAtItsResetValue_vhdl() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, "OutReset.tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd") && !(p.contains("/vhdl-gen/")
						&& p.endsWith("/OutReset.vhd"))).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", "OutReset_tb"), out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			check("VHDL", run(List.of("ghdl", "-r", "--std=08", "--workdir=w", "OutReset_tb", "--stop-time=10us"),
					out));
		} finally {
			deleteRecursive(project);
		}
	}

	/** Readability: the reset branch writes the value where it used to write 0 -- no extra signal, no `initial`. */
	@Test
	public void theGeneratedResetBranchIsPlain() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(), "--target",
					"verilog", "--output", out.toString()), project);
			run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(), "--target",
					"vhdl", "--output", out.toString()), project);
			String v = Files.readString(find(out, "Tx.v", ""));
			assertTrue(v, v.contains("if (~reset_n) begin\n      txd <= 1'b1;\n      x <= 8'h5a;\n    end else begin"));
			assertFalse("a reset value is not an `initial` block\n" + v, v.contains("initial"));
			String h = Files.readString(find(out, "Tx.vhd", ""));
			assertTrue(h, h.contains("txd <= '1';\n      x <= x\"5a\";"));
		} finally {
			deleteRecursive(project);
		}
	}

	// ---- bool 0/1 reset values, and a never-written output keeps its reset value

	@Test
	public void boolOneZeroReset_simulator() throws Exception {
		simulate("OutResetBool", 4);
	}

	@Test
	public void boolOneZeroReset_verilog() throws Exception {
		verilog("OutResetBool");
	}

	@Test
	public void boolOneZeroReset_vhdl() throws Exception {
		vhdl("OutResetBool");
	}

	@Test
	public void neverWrittenOutputKeepsItsReset_simulator() throws Exception {
		simulate("OutResetNever", 6);
	}

	@Test
	public void neverWrittenOutputKeepsItsReset_verilog() throws Exception {
		verilog("OutResetNever");
	}

	@Test
	public void neverWrittenOutputKeepsItsReset_vhdl() throws Exception {
		vhdl("OutResetNever");
	}

	private static void simulate(String name, int checks) throws Exception {
		Path project = setUp(name);
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/p266/" + name + ".cg").toString()), project);
			assertFalse(name + ": Fast Sim\n" + sim, sim.contains("Assertion failed"));
			assertTrue(name + ": every vector must be checked\n" + sim, sim.contains("Checks executed: " + checks));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void verilog(String name) throws Exception {
		Path project = setUp(name);
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			assertFalse(name + ": Verilog generation failed\n" + log, log.contains("emit error"));
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path tb = find(out, name + ".tb.v", log);
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-o", "m.vvp", tb.toString()));
			try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
				walk.map(Path::toString).filter(p -> p.endsWith(".v") && !p.endsWith("/" + name + ".v")).sorted()
						.forEach(cmd::add);
			}
			String built = run(cmd, out);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			check("Verilog", run(List.of("vvp", "-n", "m.vvp"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void vhdl(String name) throws Exception {
		Path project = setUp(name);
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			assertFalse(name + ": VHDL generation failed\n" + log, log.contains("emit error"));
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, name + ".tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd")
						&& !(p.contains("/vhdl-gen/") && p.endsWith("/" + name
						+ ".vhd"))).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", name + "_tb"), out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			check("VHDL", run(List.of("ghdl", "-r", "--std=08", "--workdir=w", name + "_tb", "--stop-time=10us"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void check(String backend, String sim) {
		assertFalse("#266: the reset value of a bare output is wrong in " + backend + "\n" + sim,
				sim.contains("Assertion failed") || sim.contains("assertion failure"));
		// the network test ends on its monitor's flag; without it the four checks never ran
		assertTrue("the " + backend + " testbench must reach its terminate condition\n" + sim,
				sim.contains("mon.finished asserted"));
	}

	private static Path setUp() throws IOException {
		return setUp("OutReset");
	}

	private static Path setUp(String name) throws IOException {
		requireLspJar();
		Path fixture = findWorkspaceRoot().resolve("tools/qa/repro/P266/" + name + ".cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		Path project = Files.createTempDirectory("p266-");
		Files.createDirectories(project.resolve("src/p266"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>p266</name></projectDescription>\n");
		Files.copy(fixture, project.resolve("src/p266/" + name + ".cg"));
		return project;
	}

	private static Path find(Path dir, String name, String log) throws IOException {
		try (Stream<Path> walk = Files.walk(dir)) {
			return walk.filter(p -> p.getFileName().toString().equals(name)).findFirst()
					.orElseThrow(() -> new AssertionError(name + " not generated\n" + log));
		}
	}

	private static boolean onPath(String tool) {
		for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
			if (Files.isExecutable(Paths.get(dir, tool))) {
				return true;
			}
		}
		return false;
	}

	private static int lastExit;

	private static String run(List<String> command, Path cwd) throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.directory(cwd.toFile());
		pb.redirectErrorStream(true);
		// a failed assert calls $stop, which drops vvp to a prompt that reads stdin
		pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
		Process p = pb.start();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			fail("timed out: " + command);
		}
		lastExit = p.exitValue();
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}
}
