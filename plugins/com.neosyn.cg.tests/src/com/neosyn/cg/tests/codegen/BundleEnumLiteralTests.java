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
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * `import pkg.Modes.*;` resolved the bundle's constants but not the bare literals of
 * its enum ("SLOW cannot be resolved"), although a task's own enum takes `SLOW` and `Mode.SLOW`
 * alike. Fixture tools/qa/repro/T225: Modes (bundle) and Speed (uses SLOW bare, Mode.FAST
 * qualified, LIMIT).
 */
public class BundleEnumLiteralTests {

	@Test
	public void aBareBundleEnumLiteralResolves_simulate() throws Exception {
		Path project = setUp();
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/t225/Speed.cg").toString()), project);
			assertFalse("TRAPS T225: a bare bundle enum literal did not resolve\n" + sim,
					sim.contains("cannot be resolved"));
			assertTrue("all three vectors must be checked\n" + sim,
					sim.contains("Checks executed: 3") && !sim.contains("Assertion failed"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void aBareBundleEnumLiteralResolves_generate() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			assertTrue("TRAPS T225: generate must succeed\n" + log, lastExit == 0
					&& !log.contains("cannot be resolved"));
			try (Stream<Path> walk = Files.walk(out)) {
				assertTrue("Speed.v must be written\n" + log,
						walk.anyMatch(p -> "Speed.v".equals(p.getFileName().toString())));
			}
		} finally {
			deleteRecursive(project);
		}
	}

	private static Path setUp() throws IOException {
		requireLspJar();
		Path fixtures = findWorkspaceRoot().resolve("tools/qa/repro/T225");
		Assume.assumeTrue("fixture missing: " + fixtures, Files.isRegularFile(fixtures.resolve("Speed.cg")));
		Path project = Files.createTempDirectory("t225-");
		Files.createDirectories(project.resolve("src/t225"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t225</name></projectDescription>\n");
		for (String name : List.of("Modes", "Speed")) {
			Files.copy(fixtures.resolve(name + ".cg"), project.resolve("src/t225/" + name + ".cg"));
		}
		return project;
	}

	private static int lastExit;

	private static String run(List<String> command, Path cwd) throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.directory(cwd.toFile());
		pb.redirectErrorStream(true);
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
