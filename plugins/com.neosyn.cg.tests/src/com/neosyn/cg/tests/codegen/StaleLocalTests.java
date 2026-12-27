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
 * A local read before a `fence`, used after a later `if` whose branch holds another
 * `fence`. Each branch got its own copy of the local and only one became a register, so after an
 * odd word the client reported the previous one, in the simulator, the Verilog and the VHDL.
 * Fixture tools/qa/repro/T220 is a test NETWORK (`terminate: "mon.finished"`): its testbench
 * declares the network's own name, so the HDL legs leave the generated network module out and
 * build the testbench with the task modules it instantiates.
 */
public class StaleLocalTests {

	@Test
	public void aLocalSurvivesAConditionalFence_simulator() throws Exception {
		Path project = setUp();
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/t220/StaleLocal.cg").toString()), project);
			assertFalse("TRAPS T220: a local was lost across a conditional fence in the simulator\n" + sim,
					sim.contains("Assertion failed"));
			// five words: a run that checked nothing must not pass
			assertTrue("the simulator must check every vector\n" + sim, sim.contains("Checks executed: 5"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void aLocalSurvivesAConditionalFence_verilog() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path tb = find(out, "StaleLocal.tb.v", log);
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-o", "m.vvp", tb.toString()));
			try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
				walk.map(Path::toString).filter(p -> p.endsWith(".v") && !p.endsWith("/StaleLocal.v")).sorted()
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
	public void aLocalSurvivesAConditionalFence_vhdl() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, "StaleLocal.tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd") && !(p.contains("/vhdl-gen/")
						&& p.endsWith("/StaleLocal.vhd"))).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", "StaleLocal_tb"), out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			check("VHDL", run(List.of("ghdl", "-r", "--std=08", "--workdir=w", "StaleLocal_tb", "--stop-time=10us"),
					out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void check(String backend, String sim) {
		assertFalse("TRAPS T220: a local was lost across a conditional fence in " + backend + "\n" + sim,
				sim.contains("Assertion failed") || sim.contains("assertion failure"));
		// the network test ends on its monitor's flag; without it the five checks never all ran
		assertTrue("the " + backend + " testbench must reach its terminate condition\n" + sim,
				sim.contains("mon.finished asserted"));
	}

	private static Path setUp() throws IOException {
		requireLspJar();
		Path fixture = findWorkspaceRoot().resolve("tools/qa/repro/T220/StaleLocal.cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		Path project = Files.createTempDirectory("t220-");
		Files.createDirectories(project.resolve("src/t220"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t220</name></projectDescription>\n");
		Files.copy(fixture, project.resolve("src/t220/StaleLocal.cg"));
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
