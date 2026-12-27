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
 * An element of a signed array of width 1-8 read back UNSIGNED in the simulator (-101 as 155):
 * the byte-array load masked it with 0xFF whatever its sign. The generated Verilog and VHDL were right.
 * Fixture tools/qa/repro/T213 reads int<8> and int<6> elements of a constant table and of a state array
 * written at run time, with a run-time index, through the compiler's own test vectors in the simulator,
 * Verilog and VHDL. Each HDL leg is skipped when its simulator is not installed.
 */
public class SignedArrayElementTests {

	@Test
	public void signedArrayElementKeepsItsSign_simulator() throws Exception {
		Path project = setUp();
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/t213/SignedArrays.cg").toString()), project);
			assertFalse("TRAPS T213: a signed array element lost its sign in the simulator\n" + sim,
					sim.contains("Assertion failed"));
			// 4 vectors x 4 outputs: a run that checked nothing must not pass
			assertTrue("the simulator must check every vector\n" + sim, sim.contains("Checks executed: 16"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void signedArrayElementKeepsItsSign_verilog() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path gen = find(out, "SignedArrays.v", log).getParent();
			Path tb = find(out, "SignedArrays.tb.v", log);
			String built = run(List.of("iverilog", "-g2012", "-I", gen.toString(), "-o", "m.vvp", tb.toString(),
					gen.resolve("SignedArrays.v").toString()), out);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			check("Verilog", run(List.of("vvp", "-n", "m.vvp"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void signedArrayElementKeepsItsSign_vhdl() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, "SignedArrays.tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd")).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", "SignedArrays_tb"), out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			check("VHDL", run(List.of("ghdl", "-r", "--std=08", "--workdir=w", "SignedArrays_tb", "--stop-time=10us"),
					out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void check(String backend, String sim) {
		assertFalse("TRAPS T213: a signed array element lost its sign in " + backend + "\n" + sim,
				sim.contains("Assertion failed") || sim.contains("assertion failure"));
		// a passing run also prints "port y [vector 0] expected 14 -> e": the testbench's own end marker
		// is what says every vector was checked
		assertTrue("the " + backend + " testbench must check all its vectors\n" + sim,
				sim.contains("[check]") && sim.contains("all_checked asserted"));
	}

	private static Path setUp() throws IOException {
		requireLspJar();
		Path fixture = findWorkspaceRoot().resolve("tools/qa/repro/T213/SignedArrays.cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		Path project = Files.createTempDirectory("t213-");
		Files.createDirectories(project.resolve("src/t213"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t213</name></projectDescription>\n");
		Files.copy(fixture, project.resolve("src/t213/SignedArrays.cg"));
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
