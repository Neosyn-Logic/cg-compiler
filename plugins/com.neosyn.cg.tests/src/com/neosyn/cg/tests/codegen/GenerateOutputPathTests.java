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
import static org.junit.Assert.assertEquals;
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
import org.junit.Test;

/**
 * {@code generate <project> --output <relative dir>} must write under the CURRENT
 * directory, like every other command-line tool, not under the project. The project and the cwd
 * are siblings here, so a run that resolved against the project leaves the cwd empty. Absolute
 * paths and "no --output" (= inside the project) are the controls.
 */
public class GenerateOutputPathTests {

	private static final String SRC = "package probe;\n"
			+ "task P { in u8 x; out u8 y; void loop() { y.write(x.read()); } }\n";

	@Test
	public void aRelativeOutputLandsUnderTheCurrentDirectory() throws Exception {
		Path root = setUp();
		try {
			String log = generate(root, "--output", "vh/Sobel");
			assertTrue("TRAPS T324: a relative --output must land under the cwd\n" + log,
					Files.isRegularFile(root.resolve("cwd/vh/Sobel/verilog-gen/probe/P.v")));
			assertFalse("TRAPS T324: a relative --output wrote inside the project\n" + log,
					Files.exists(root.resolve("project/vh")));
		} finally {
			deleteRecursive(root);
		}
	}

	@Test
	public void dotAndDotDotResolveAgainstTheCurrentDirectory() throws Exception {
		Path root = setUp();
		try {
			// "a" does not exist: the path must be normalized, not walked
			String log = generate(root, "--output", "./a/../b");
			assertTrue("./a/../b must land in <cwd>/b\n" + log,
					Files.isRegularFile(root.resolve("cwd/b/verilog-gen/probe/P.v")));
			assertFalse("./a/../b wrote inside the project\n" + log, Files.exists(root.resolve("project/b")));
		} finally {
			deleteRecursive(root);
		}
	}

	@Test
	public void anAbsoluteOutputIsUnchanged() throws Exception {
		Path root = setUp();
		try {
			Path abs = root.resolve("elsewhere/gen");
			String log = generate(root, "--output", abs.toString());
			assertTrue("an absolute --output must land where asked\n" + log,
					Files.isRegularFile(abs.resolve("verilog-gen/probe/P.v")));
		} finally {
			deleteRecursive(root);
		}
	}

	@Test
	public void noOutputStillWritesInsideTheProject() throws Exception {
		Path root = setUp();
		try {
			String log = generate(root);
			assertTrue("no --output must still write inside the project\n" + log,
					Files.isRegularFile(root.resolve("project/verilog-gen/probe/P.v")));
		} finally {
			deleteRecursive(root);
		}
	}

	/** Makes root/project (the C⏚ project) and root/cwd (where the CLI runs), side by side. */
	private static Path setUp() throws IOException {
		requireLspJar();
		Path root = Files.createTempDirectory("t324-");
		Path project = root.resolve("project");
		Files.createDirectories(project.resolve("src/probe"));
		Files.createDirectories(root.resolve("cwd"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t324</name></projectDescription>\n");
		writeUtf8(project.resolve("src/probe/P.cg"), SRC);
		return root;
	}

	private static String generate(Path root, String... extra) throws IOException, InterruptedException {
		List<String> command = new java.util.ArrayList<>(List.of("java", "-jar", requireLspJar().toString(),
				"generate", root.resolve("project").toString(), "--target", "verilog"));
		command.addAll(List.of(extra));
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.directory(root.resolve("cwd").toFile());
		pb.redirectErrorStream(true);
		pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
		Process p = pb.start();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			fail("timed out: " + command);
		}
		String log = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		assertEquals("generate failed\n" + log, 0, p.exitValue());
		return log;
	}
}
