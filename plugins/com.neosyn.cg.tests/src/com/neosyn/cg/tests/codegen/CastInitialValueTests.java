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
 * A state variable initialised through a cast -- {@code u32 count = (u32) START;} with a generic
 * START -- started at 0 in the simulator AND in the generated reset, because the instantiation evaluator had
 * no case for a cast. Fixture tools/qa/repro/T208 checks a plain cast, an unsigned wrap (300 to 44), a signed
 * narrowing (200 to -56) and a negative to unsigned (-1 to 15) with the compiler's own test vectors, in the
 * simulator, Verilog and VHDL. Each HDL leg is skipped when its simulator is not installed.
 */
public class CastInitialValueTests {

	@Test
	public void castInitialValueIsKept_simulator() throws Exception {
		Path project = setUp();
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/t208/CastInit.cg").toString()), project);
			assertFalse("TRAPS T208: a cast initial value was lost in the simulator\n" + sim,
					sim.contains("Assertion failed"));
			// 3 vectors x 4 outputs: a run that checked nothing must not pass
			assertTrue("the simulator must check every vector\n" + sim, sim.contains("Checks executed: 12"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void castInitialValueIsKept_verilog() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path gen = find(out, "CastInit.v", log).getParent();
			Path tb = find(out, "CastInit.tb.v", log);
			String built = run(List.of("iverilog", "-g2012", "-I", gen.toString(), "-o", "m.vvp", tb.toString(),
					gen.resolve("CastInit.v").toString()), out);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			check("Verilog", run(List.of("vvp", "-n", "m.vvp"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void castInitialValueIsKept_vhdl() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, "CastInit.tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd")).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", "CastInit_tb"), out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			check("VHDL", run(List.of("ghdl", "-r", "--std=08", "--workdir=w", "CastInit_tb", "--stop-time=10us"),
					out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void check(String backend, String sim) {
		assertFalse("TRAPS T208: a cast initial value was lost in " + backend + "\n" + sim,
				sim.contains("Assertion failed") || sim.contains("assertion failure"));
		// a passing run also prints "port y [vector 0] expected 14 -> e": the testbench's own end marker
		// is what says every vector was checked
		assertTrue("the " + backend + " testbench must check all its vectors\n" + sim,
				sim.contains("[check]") && sim.contains("all_checked asserted"));
	}

	private static Path setUp() throws IOException {
		requireLspJar();
		Path fixture = findWorkspaceRoot().resolve("tools/qa/repro/T208/CastInit.cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		Path project = Files.createTempDirectory("t208-");
		Files.createDirectories(project.resolve("src/t208"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t208</name></projectDescription>\n");
		Files.copy(fixture, project.resolve("src/t208/CastInit.cg"));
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
