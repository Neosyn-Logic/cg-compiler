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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.Assume;
import org.junit.Test;

/**
 * TRAPS T256: a network holding a std-library instance was never validated past its connectivity
 * check. The check threw a NullPointerException on the built-in's unmapped port, the validator's
 * dispatcher swallowed it, and the network's type check, its instantiation errors and every entity
 * after it in the file went unchecked -- `u8 + bool` in an inline task beside a FIFO built with
 * "Success!". Driven through the real CLI jar, because the failure lived in how the CLI's
 * validation resolves a built-in, which a parse-only test does not reproduce.
 */
public class BuiltinNetworkValidationTests {

	private static int lastExit;

	@Test
	public void aTypeErrorBesideAFifoIsRefused() throws Exception {
		refused("BoolSum", "The operator + is undefined for the argument types u8 and bool");
	}

	@Test
	public void aStateVariableIdleCountBesideAFifoIsRefused() throws Exception {
		refused("IdleState", "the number of cycles must be a compile-time constant");
	}

	@Test
	public void aStreamIntoBareLinkIsRefused() throws Exception {
		refused("StreamIntoBare", "Port mismatch: incompatible interface type between 'src.v' and 'v'");
	}

	@Test
	public void aCorrectFifoNetworkStaysSilent() throws Exception {
		silent("FifoClean");
	}

	/**
	 * Decision 2026-11-09: a push output read by a bare input is legal -- it reads the last value
	 * pushed, measured identical on the simulator, iverilog and GHDL. UDP's ProtoTop relies on it;
	 * once T256 let the checks run, it was refused and UDP stopped generating.
	 */
	@Test
	public void aPushIntoBareLinkStaysSilent() throws Exception {
		silent("PushIntoBare");
	}

	private static void silent(String fixture) throws Exception {
		Path lspJar = requireLspJar();
		Path project = setUp(fixture);
		try {
			String gen = generate(lspJar, project, "verilog");
			assertTrue(fixture + ": generate must succeed\n" + gen, gen.contains("Success!") && lastExit == 0);
			for (String noise : new String[] { "mismatch", "Internal compiler error", "Exception",
					"warning:" }) {
				assertTrue(fixture + ": a correct network printed '" + noise + "'\n" + gen, !gen.contains(noise));
			}
		} finally {
			deleteRecursive(project);
		}
	}

	private static void refused(String fixture, String message) throws Exception {
		Path lspJar = requireLspJar();
		Path project = setUp(fixture);
		try {
			String gen = generate(lspJar, project, "verilog");
			assertTrue(fixture + ": generate must refuse with the message\n" + gen,
					gen.contains(message) && gen.contains("Cannot generate HDL") && !gen.contains("Success!"));
		} finally {
			deleteRecursive(project);
		}
	}

	private static Path setUp(String fixture) throws IOException {
		requireLspJar();
		Path fixtures = findWorkspaceRoot().resolve("tools/qa/repro/T256");
		Assume.assumeTrue("fixture missing: " + fixtures, Files.isRegularFile(fixtures.resolve(fixture + ".cg")));
		Path project = Files.createTempDirectory("t256-");
		Files.createDirectories(project.resolve("src/t256"));
		writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>t256-"
				+ fixture + "</name></projectDescription>\n");
		Files.copy(fixtures.resolve(fixture + ".cg"), project.resolve("src/t256/" + fixture + ".cg"));
		return project;
	}

	private static String generate(Path lspJar, Path project, String target) throws IOException, InterruptedException {
		return run(List.of("java", "-jar", lspJar.toString(), "generate", project.toString(), "--target", target,
				"--output", project.resolve("out").toString()), project);
	}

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
