/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;
import static com.neosyn.cg.tests.LspTestSupport.findWorkspaceRoot;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;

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
 * TRAPS T223 (and the VHDL half of T9): `while (i < N) { k = arr[i]; if (k == ...) ... }`. The
 * scheduler evaluates the array read before the `i < N` around it; the VHDL function then read
 * past the end (GHDL: "index (6) out of bounds (0 to 5)") and the simulator died on a 2-D array's
 * outer index. Fixture tools/qa/repro/T223 is a test NETWORK (`terminate: "t.finished"`): its
 * testbench declares the network's own name, so the HDL legs leave the generated network module
 * out and build the testbench with the task modules it instantiates.
 */
public class IndexPastEndTests {

	@Test
	public void aLoopGuardedArrayReadStaysInRange_simulator() throws Exception {
		Path project = setUp();
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/t223/IndexPastEnd.cg").toString()), project);
			assertFalse("TRAPS T223: a loop-guarded array read broke the simulator\n" + sim,
					sim.contains("Assertion failed"));
			// two checks: a run that stopped early (index out of bounds) must not pass
			assertTrue("the simulator must check every vector\n" + sim, sim.contains("Checks executed: 2"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void aLoopGuardedArrayReadStaysInRange_verilog() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path tb = find(out, "IndexPastEnd.tb.v", log);
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-o", "m.vvp", tb.toString()));
			try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
				walk.map(Path::toString).filter(p -> p.endsWith(".v") && !p.endsWith("/IndexPastEnd.v")).sorted()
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
	public void aLoopGuardedArrayReadStaysInRange_vhdl() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, "IndexPastEnd.tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd") && !(p.contains("/vhdl-gen/") && p.endsWith("/IndexPastEnd.vhd"))).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", "IndexPastEnd_tb"), out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			check("VHDL", run(List.of("ghdl", "-r", "--std=08", "--workdir=w", "IndexPastEnd_tb", "--stop-time=10us"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void check(String backend, String sim) {
		assertFalse("TRAPS T223: a loop-guarded array read failed in " + backend + "\n" + sim,
				sim.contains("Assertion failed") || sim.contains("assertion failure"));
		// the network test ends on its monitor's flag; without it the two checks never ran
		assertTrue("the " + backend + " testbench must reach its terminate condition\n" + sim,
				sim.contains("t.finished asserted"));
	}

	private static Path setUp() throws IOException {
		requireLspJar();
		Path fixture = findWorkspaceRoot().resolve("tools/qa/repro/T223/IndexPastEnd.cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		Path project = Files.createTempDirectory("t223-");
		Files.createDirectories(project.resolve("src/t223"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>t223</name></projectDescription>\n");
		Files.copy(fixture, project.resolve("src/t223/IndexPastEnd.cg"));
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
