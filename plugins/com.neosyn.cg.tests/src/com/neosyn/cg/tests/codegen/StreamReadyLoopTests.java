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
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * A request/answer pair between two tasks over `stream` ports in both directions.
 * Each task's input ready follows its own output's ready, so the two ready signals form a
 * combinational loop: the simulator passed, the generated Verilog never advanced time in iverilog,
 * and synthesis would reject it. `generate` now refuses the ring and names the fix; the same pair
 * with a FIFO on one link generates and passes. Fixture tools/qa/repro/T224: Core, Rom and one of
 * the two networks per project (a ring anywhere stops the whole project's generation).
 */
public class StreamReadyLoopTests {

	@Test
	public void aRingOfStreamLinksIsRefused_verilog() throws Exception {
		refused("verilog");
	}

	@Test
	public void aRingOfStreamLinksIsRefused_vhdl() throws Exception {
		refused("vhdl");
	}

	@Test
	public void theSimulatorStillRunsTheRing() throws Exception {
		Path project = setUp("Ring_test");
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/t224/Ring_test.cg").toString()), project);
			assertTrue("the check is a generate check; simulate must be unchanged\n" + sim,
					sim.contains("Checks executed: 5") && !sim.contains("Assertion failed"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void aFifoOnOneLinkBreaksTheRing_verilog() throws Exception {
		Path project = setUp("Fifo_test");
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			assertTrue("the FIFO version must generate\n" + log, lastExit == 0);
			assertFalse("no loop is reported once a FIFO breaks the ring\n" + log, log.contains("Combinational loop"));
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path tb = find(out, "Fifo_test.tb.v", log);
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-o", "m.vvp", tb.toString()));
			try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
				walk.map(Path::toString).filter(p -> p.endsWith(".v") && !p.endsWith("/Fifo_test.v")).sorted()
						.forEach(cmd::add);
			}
			String built = run(cmd, out);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			String sim = run(List.of("vvp", "-n", "m.vvp"), out);
			assertFalse("the FIFO version failed in Verilog\n" + sim, sim.contains("Assertion failed"));
			assertTrue("the testbench must reach its terminate condition\n" + sim,
					sim.contains("mon.finished asserted"));
		} finally {
			deleteRecursive(project);
		}
	}

	/**
	 * Two rings through ONE driver task (driver -> tile A -> driver and driver -> tile B -> driver):
	 * the driver's ready logic is one combinational block, so the two rings close a loop together.
	 * iverilog never advances time on it; generate must refuse it and name the links.
	 */
	@Test
	public void twoRingsThroughOneTaskAreRefused() throws Exception {
		Path project = setUpTiles("TileChain_rings");
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			assertTrue("generate must fail on the two rings\n" + log, lastExit != 0);
			assertTrue("the message must name the links of the rings\n" + log,
					log.contains("Combinational loop between stream links") && log.contains("driver.toB -> tileB.h")
							&& log.contains("tileB.y -> driver.fromB"));
			assertTrue("the message must give the fix\n" + log, log.contains("std.fifo.SynchronousFIFO"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void twoRingsWithOneFifoOnEachWayBackGenerate() throws Exception {
		Path project = setUpTiles("TileChain_fifo");
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			assertTrue("the FIFO version must generate\n" + log, lastExit == 0);
			assertFalse("no loop is reported once a FIFO breaks each ring\n" + log,
					log.contains("Combinational loop"));
		} finally {
			deleteRecursive(project);
		}
	}

	private static Path setUpTiles(String file) throws IOException {
		requireLspJar();
		Path fixtures = findWorkspaceRoot().resolve("tools/qa/repro/T385");
		Assume.assumeTrue("fixture missing: " + fixtures, Files.isRegularFile(fixtures.resolve(file + ".cg")));
		Path project = Files.createTempDirectory("t385-");
		Files.createDirectories(project.resolve("src/com/example"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t385</name></projectDescription>\n");
		Files.copy(fixtures.resolve(file + ".cg"), project.resolve("src/com/example/" + file + ".cg"));
		return project;
	}

	private static void refused(String target) throws Exception {
		Path project = setUp("Ring_test");
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", target, "--output", out.toString()), project);
			assertTrue("TRAPS T224: generate must fail on the ring (" + target + ")\n" + log, lastExit != 0);
			boolean namesBothLinks = log.contains("Combinational loop between stream links")
					&& log.contains("core.addr -> rom.addr") && log.contains("rom.data -> core.data");
			assertTrue("the message must name both links\n" + log, namesBothLinks);
			assertTrue("the message must give the fix\n" + log, log.contains("std.fifo.SynchronousFIFO"));
			try (Stream<Path> walk = Files.exists(out) ? Files.walk(out) : Stream.empty()) {
				assertFalse("nothing may be written for a refused design",
						walk.anyMatch(p -> p.toString().endsWith(".v") || p.toString().endsWith(".vhd")));
			}
		} finally {
			deleteRecursive(project);
		}
	}

	private static Path setUp(String network) throws IOException {
		requireLspJar();
		Path fixtures = findWorkspaceRoot().resolve("tools/qa/repro/T224");
		Assume.assumeTrue("fixture missing: " + fixtures, Files.isRegularFile(fixtures.resolve(network + ".cg")));
		Path project = Files.createTempDirectory("t224-");
		Files.createDirectories(project.resolve("src/t224"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t224</name></projectDescription>\n");
		for (String name : List.of("Core", "Rom", network)) {
			Files.copy(fixtures.resolve(name + ".cg"), project.resolve("src/t224/" + name + ".cg"));
		}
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
