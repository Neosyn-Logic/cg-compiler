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
import static com.neosyn.cg.tests.LspTestSupport.findWorkspaceRoot;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Assume;
import org.junit.Test;

/**
 * TRAPS T136: an `if` AFTER an `if` in which only some branches break the cycle
 * ({@code if (cnt == 4) { idle(3); }} or {@code { fence; }}) vanished from the design, with
 * everything after it and the post-break path's way back to the loop start: the scheduler's
 * single-cycle `if` cleared the open paths it was given. Both back ends delivered 0 for every
 * byte after the first, since 3.1.0 at least. Fixtures: tools/qa/repro/T136. Skipped without the
 * LSP jar; the Verilog leg without iverilog.
 */
public class ConditionalBreakThenIfTests {

	@Test
	public void ifElseAfterAConditionalIdle_isKept() throws Exception {
		check("T136", "t136", "Test_T136Idle", "T136 OK");
	}

	@Test
	public void ifAfterAConditionalFence_isKept() throws Exception {
		check("T136", "t136", "Test_T136Fence", "T136 OK");
	}

	/**
	 * TRAPS T137: a reader that pauses inside `if (a.available() && frames < 3) { ... if (last) {
	 * frames++; } if (n == 8) { idle(4); } }`. The read's guard tested `frames < 3` AFTER the body
	 * had counted the frame, so the read completing the third frame was refused while the
	 * not-available action saw the old value: no action could fire and both back ends hung.
	 */
	@Test
	public void outerGuardIsTestedBeforeTheBody() throws Exception {
		check("T137", "t137", "Test_T137ConsumerPause", "T137 OK");
	}

	/**
	 * TRAPS T203: `if (flag) { run++; } else { if (flag) { v.write(run); } run = 100; flag = true; }`
	 * then `if (x == 5) { v.write(run); flag = false; }`. The second `if` is multi-cycle, so the
	 * statements before it (the whole outer if/else) went into its scheduler, and the IfDeveloper
	 * appended the developed outer `if` after them: its condition read `flag` after the else had
	 * set it, and the then-arm ran every iteration on both back ends.
	 */
	@Test
	public void developedIfBeforeAMultiCycleIf_testsItsConditionFirst() throws Exception {
		check("T203", "t203", "Test_T203Branch", "T203 OK");
	}

	private static void check(String trap, String pkg, String top, String done) throws Exception {
		Path lspJar = requireLspJar();
		Path fixture = findWorkspaceRoot().resolve("tools/qa/repro/" + trap + "/" + top + ".cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		Path projectDir = Files.createTempDirectory("break-then-if-");
		try {
			Path pkgDir = projectDir.resolve("src/" + pkg);
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "break-then-if");
			Path cg = pkgDir.resolve(top + ".cg");
			Files.copy(fixture, cg);

			String sim = run(List.of("java", "-jar", lspJar.toString(), "simulate", cg.toString()), projectDir);
			assertFalse("TRAPS " + trap + ": simulator\n" + sim, sim.contains("Assertion failed"));
			assertTrue("TRAPS " + trap + ": simulator\n" + sim, sim.contains(done));

			if (!iverilogAvailable()) {
				return;
			}
			Path out = projectDir.resolve("out");
			String log = runLspGenerate(lspJar, projectDir, out, "verilog");
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-s", top + "_tb",
					"-o", projectDir.resolve("sim.vvp").toString()));
			try (Stream<Path> walk = Files.walk(out)) {
				// the top's .tb.v redeclares the top module, so its verilog-gen copy is left out, and
				// only the top's own testbench is built
				cmd.addAll(walk.map(Path::toString).filter(p -> p.endsWith(".v"))
						.filter(p -> !p.endsWith("/verilog-gen/" + pkg + "/" + top + ".v"))
						.filter(p -> !p.contains("/testbench/") || p.endsWith("/" + top + ".tb.v"))
						.sorted().collect(Collectors.toList()));
			}
			String build = run(cmd, projectDir);
			assertTrue("iverilog build\n" + log + build, lastExit == 0);
			String v = run(List.of("vvp", "-n", projectDir.resolve("sim.vvp").toString()), projectDir);
			assertFalse("TRAPS " + trap + ": Verilog\n" + v, v.contains("Assertion failed"));
			assertTrue("TRAPS " + trap + ": Verilog\n" + v, v.contains(done));
		} finally {
			deleteRecursive(projectDir);
		}
	}

	private static boolean iverilogAvailable() {
		try {
			Process p = new ProcessBuilder("iverilog", "-V").redirectErrorStream(true).start();
			p.getInputStream().readAllBytes();
			return p.waitFor(20, TimeUnit.SECONDS);
		} catch (IOException | InterruptedException e) {
			return false;
		}
	}

	private static int lastExit;

	private static String run(List<String> command, Path cwd) throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.directory(cwd.toFile());
		pb.redirectErrorStream(true);
		Process p = pb.start();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			fail("timed out: " + command);
		}
		lastExit = p.exitValue();
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}

	// --- helpers ---

	private static void writeProject(Path projectDir, String name) throws IOException {
		writeUtf8(projectDir.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<projectDescription><name>" + name + "</name></projectDescription>\n");
	}

	private static String runLspGenerate(Path lspJar, Path entry, Path outputDir, String target)
			throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(
				"java", "-jar", lspJar.toString(),
				"generate", entry.toAbsolutePath().toString(),
				"--target", target,
				"--output", outputDir.toAbsolutePath().toString());
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.redirectErrorStream(true);
		Process p = pb.start();
		boolean done = p.waitFor(120, TimeUnit.SECONDS);
		if (!done) {
			p.destroyForcibly();
			fail("LSP generate timed out after 120s");
		}
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}
}
