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
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * Which pairs of stream links between tasks close a loop between their {@code ready} signals. A task's
 * {@code ready} follows its output's only when its combinational process reads it, so a request and
 * its answer handled in separate states generate, and must run in iverilog and GHDL; the forms that
 * read it are refused. Fixtures tools/qa/repro/T395, one network per file.
 */
public class StreamReadyDependencyTests {

	private static int lastExit;

	@Test
	public void requestAndAnswerInSeparateStatesRun() throws Exception {
		assertRunsInBothSimulators("Split");
	}

	@Test
	public void structPortsInSeparateStatesRun() throws Exception {
		assertRunsInBothSimulators("StructSplit");
	}

	@Test
	public void threeTaskRingInSeparateStatesRuns() throws Exception {
		assertRunsInBothSimulators("ThreeSplit");
	}

	@Test
	public void pushWrittenInItsOwnStateRuns() throws Exception {
		assertRunsInBothSimulators("PushApart");
	}

	@Test
	public void guardedReadThatWritesNothingRuns() throws Exception {
		assertRunsInBothSimulators("GuardedApart");
	}

	@Test
	public void oneActionThatReadsAndWritesIsRefused() throws Exception {
		assertRefused("OneAction");
	}

	@Test
	public void threeTaskRingInOneActionIsRefused() throws Exception {
		assertRefused("ThreeOne");
	}

	@Test
	public void pushWrittenByTheReadingActionIsRefused() throws Exception {
		assertRefused("PushInRead");
	}

	@Test
	public void guardedReadThatWritesIsRefused() throws Exception {
		assertRefused("GuardedWrite");
	}

	@Test
	public void guardTestingReadyIsRefused() throws Exception {
		assertRefused("ReadyTest");
	}

	private static void assertRefused(String network) throws Exception {
		Path project = setUp(network);
		try {
			String log = generate(project, "verilog");

			assertTrue("generate must refuse the loop in " + network + "\n" + log, lastExit != 0);
			assertTrue("the message must name the loop\n" + log,
					log.contains("Combinational loop between stream links in " + network));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void assertRunsInBothSimulators(String network) throws Exception {
		Path project = setUp(network);
		try {
			runInIverilog(project, network);
			runInGhdl(project, network);
		} finally {
			deleteRecursive(project);
		}
	}

	/** Generates Verilog and runs the testbench to its terminate condition. */
	private static void runInIverilog(Path project, String network) throws Exception {
		String log = generate(project, "verilog");
		assertTrue(network + " must generate\n" + log, lastExit == 0);
		Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));

		// The testbench file holds the test network's module too, so its design file is left out.
		Path out = project.resolve("verilog");
		List<String> compile = new ArrayList<>(List.of("iverilog", "-g2012", "-o", "m.vvp"));
		compile.addAll(files(out, path -> path.endsWith(".v") && !path.endsWith("/" + network + ".v")));
		String built = run(compile, out);
		assertTrue("iverilog failed\n" + built, lastExit == 0);

		assertFinished(run(List.of("vvp", "-n", "m.vvp"), out));
	}

	/** Generates VHDL and runs the testbench to its terminate condition. */
	private static void runInGhdl(Path project, String network) throws Exception {
		String log = generate(project, "vhdl");
		assertTrue(network + " must generate VHDL\n" + log, lastExit == 0);
		Assume.assumeTrue("ghdl not installed", onPath("ghdl"));

		// Import every file and let GHDL order them.
		Path out = project.resolve("vhdl");
		List<String> imported = new ArrayList<>(List.of("ghdl", "-i", "--std=08"));
		imported.addAll(files(out, path -> path.endsWith(".vhd") && !path.endsWith("/" + network + ".vhd")));
		String read = run(imported, out);
		assertTrue("ghdl -i failed\n" + read, lastExit == 0);
		String made = run(List.of("ghdl", "-m", "--std=08", network + "_tb"), out);
		assertTrue("ghdl -m failed\n" + made, lastExit == 0);

		assertFinished(run(List.of("ghdl", "-r", "--std=08", network + "_tb", "--stop-time=20us"), out));
	}

	private static void assertFinished(String simulation) {
		assertFalse("the generated HDL failed an assertion\n" + simulation, simulation.contains("Assertion failed"));
		assertTrue("the testbench must reach its terminate condition\n" + simulation,
				simulation.contains("driver.finished asserted"));
	}

	private static String generate(Path project, String target) throws Exception {
		return run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
				"--target", target, "--output", project.resolve(target).toString()), project);
	}

	private static List<String> files(Path dir, Predicate<String> wanted) throws IOException {
		try (Stream<Path> walk = Files.walk(dir)) {
			return walk.map(Path::toString).filter(wanted).sorted().toList();
		}
	}

	private static Path setUp(String network) throws IOException {
		requireLspJar();
		Path fixture = findWorkspaceRoot().resolve("tools/qa/repro/T395").resolve(network + ".cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		Path project = Files.createTempDirectory("ready-dependency-");
		Files.createDirectories(project.resolve("src/t395"));
		writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<projectDescription><name>ready</name></projectDescription>\n");
		Files.copy(fixture, project.resolve("src/t395/" + network + ".cg"));
		return project;
	}

	private static boolean onPath(String tool) {
		for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
			if (Files.isExecutable(Paths.get(dir, tool))) {
				return true;
			}
		}
		return false;
	}

	private static String run(List<String> command, Path cwd) throws IOException, InterruptedException {
		ProcessBuilder builder = new ProcessBuilder(command);
		builder.environment().put("NEOSYN_CG_DEV", "1");
		builder.directory(cwd.toFile());
		builder.redirectErrorStream(true);
		// A failed assert calls $stop, which drops vvp to a prompt that reads stdin.
		builder.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
		// The output goes to a file, so a design that prints for ever cannot fill a pipe and hang the test.
		Path output = Files.createTempFile("ready-dependency-", ".log");
		builder.redirectOutput(output.toFile());
		try {
			Process process = builder.start();
			if (!process.waitFor(120, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				fail("timed out: " + command);
			}
			lastExit = process.exitValue();
			return new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
		} finally {
			Files.delete(output);
		}
	}
}
