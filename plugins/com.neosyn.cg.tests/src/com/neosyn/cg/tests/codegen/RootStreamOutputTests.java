/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Assume;
import org.junit.Test;

/**
 * TRAPS T206: a design's own stream output -- generated with nothing in the project consuming it -- must
 * hold its value until a standard valid/ready consumer takes it. It kept the registered stall path and a
 * one-line relay lost 77 of 79 values against tools/qa/repro/T206/tb_relay.v, a consumer whose ready is
 * 1,1,0,0,0,... Two shapes: a task generated alone, and a root network whose output an inner task drives.
 * Skipped without the LSP jar or iverilog.
 */
public class RootStreamOutputTests {

	@Test
	public void taskGeneratedAlone_holdsItsOutputUnderBackPressure() throws Exception {
		check("Relay");
	}

	@Test
	public void rootNetworkOutput_holdsUnderBackPressure() throws Exception {
		check("RelayNet");
	}

	private static void check(String top) throws Exception {
		Path lspJar = requireLspJar();
		Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
		Path fixtures = findWorkspaceRoot().resolve("tools/qa/repro/T206");
		Assume.assumeTrue("fixture missing: " + fixtures, Files.isRegularFile(fixtures.resolve(top + ".cg")));
		Path project = Files.createTempDirectory("t206-");
		try {
			Files.createDirectories(project.resolve("src/t206"));
			writeUtf8(project.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>t206</name></projectDescription>\n");
			// ALONE in its project: nothing else may consume the output
			Files.copy(fixtures.resolve(top + ".cg"), project.resolve("src/t206/" + top + ".cg"));
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", lspJar.toString(), "generate", project.toString(), "--target",
					"verilog", "--output", out.toString()), project);
			String tb = new String(Files.readAllBytes(fixtures.resolve("tb_relay.v")), StandardCharsets.UTF_8)
					.replace("  Relay dut(", "  " + top + " dut(");
			writeUtf8(project.resolve("tb.v"), tb);
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-o", "r.vvp", "tb.v"));
			try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
				List<Path> all = walk.collect(Collectors.toList());
				all.stream().filter(Files::isDirectory).forEach(d -> cmd.add(2, "-I" + d));
				all.stream().filter(p -> p.toString().endsWith(".v")).map(Path::toString).sorted().forEach(cmd::add);
			}
			String built = run(cmd, project);
			assertTrue("iverilog failed\n" + log + built, lastExit == 0);
			String sim = run(List.of("vvp", "-n", "r.vvp"), project);
			Matcher m = Pattern.compile("received=(\\d+) wrong=(\\d+)").matcher(sim);
			assertTrue("the testbench must report its count\n" + sim, m.find());
			int received = Integer.parseInt(m.group(1));
			int wrong = Integer.parseInt(m.group(2));
			assertTrue("TRAPS T206: " + top + " generated alone lost values under back-pressure\n" + sim, wrong == 0);
			// 200 cycles with ready 2 of every 5: a dead or stuck module must not pass on wrong=0
			assertTrue("the relay must move data: received " + received + "\n" + sim, received >= 70);
		} finally {
			deleteRecursive(project);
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
