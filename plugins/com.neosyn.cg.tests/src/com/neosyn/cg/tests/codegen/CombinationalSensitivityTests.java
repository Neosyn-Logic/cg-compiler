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
 * Verilog's {@code always @(*)} is sensitive to the ARGUMENTS of a function it calls, not
 * to the module state the function's body reads (IEEE 1364 9.7.5). The scalars a
 * scheduler function reads itself were already passed; a state ARRAY, and the state read by a user function the
 * process calls, were still invisible, so the process did not re-run when they changed and
 * iverilog kept a stale value. Fast Sim and GHDL were right.
 * <ul>
 * <li>tools/qa/repro/T334/StaleReady.cg (a vector task): a stream input's {@code ready} from a
 * guard reading an array (an unrolled count, a 2-D element), or calling a function that reads a
 * scalar or an array -- a word was taken twice.</li>
 * <li>tools/qa/repro/T334/CombCall.cg (a network with a monitor): a {@code combinational} output
 * computed by a function that reads a scalar, or an array -- the output kept its first value.</li>
 * </ul>
 * Each HDL leg is skipped when its simulator is not installed.
 */
public class CombinationalSensitivityTests {

	@Test
	public void readyFollowsAnArrayOrAFunctionInTheReadGuard_simulator() throws Exception {
		simulator("StaleReady", null, 24);
	}

	@Test
	public void readyFollowsAnArrayOrAFunctionInTheReadGuard_verilog() throws Exception {
		verilog("StaleReady", "StaleReady", false);
	}

	@Test
	public void readyFollowsAnArrayOrAFunctionInTheReadGuard_vhdl() throws Exception {
		vhdl("StaleReady", "StaleReady", false);
	}

	@Test
	public void combinationalOutputFollowsTheStateAFunctionReads_simulator() throws Exception {
		simulator("CombCall", "CombCallTest", 32);
	}

	@Test
	public void combinationalOutputFollowsTheStateAFunctionReads_verilog() throws Exception {
		String dut = verilog("CombCall", "CombCallTest", true);
		// and why: the calls pass the state the functions read
		assertTrue("the function call must pass the scalar it reads\n" + dut, dut.contains("getC(1'b1, c)"));
		assertTrue("the function call must pass the array's _sense_ wire\n" + dut,
				dut.contains("getR(1'b1, _sense_r)"));
	}

	@Test
	public void combinationalOutputFollowsTheStateAFunctionReads_vhdl() throws Exception {
		vhdl("CombCall", "CombCallTest", true);
	}

	private static void simulator(String fixture, String entity, int checks) throws Exception {
		Path project = setUp(fixture);
		try {
			List<String> cmd = new ArrayList<>(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					source(project, fixture).toString()));
			if (entity != null) {
				cmd.addAll(List.of("--entity", entity));
			}
			String sim = run(cmd, project);
			assertFalse("TRAPS T334: the simulator disagreed\n" + sim,
					sim.contains("Assertion failed") || sim.contains("mismatch"));
			assertTrue("the simulator must run every check\n" + sim, sim.contains("Checks executed: " + checks));
		} finally {
			deleteRecursive(project);
		}
	}

	/** Runs the top's testbench under iverilog; returns the generated module of the fixture's task. */
	private static String verilog(String fixture, String top, boolean network) throws Exception {
		Path project = setUp(fixture);
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path tb = find(out, top + ".tb.v", log);
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-s", top + "_tb", "-o", "m.vvp"));
			List<Path> files;
			try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
				// a network's testbench declares the top module itself
				files = walk.filter(p -> p.toString().endsWith(".v"))
						.filter(p -> !(network && p.getFileName().toString().equals(top + ".v")))
						.sorted().collect(Collectors.toList());
			}
			for (Path f : files) {
				cmd.add("-I" + f.getParent());
			}
			cmd.add(tb.toString());
			files.forEach(f -> cmd.add(f.toString()));
			String built = run(cmd, out);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			String sim = run(List.of("vvp", "-n", "m.vvp"), out);
			assertFalse("TRAPS T334: Verilog disagreed with the simulator\n" + sim, sim.contains("Assertion failed"));
			assertTrue("the Verilog testbench must check and reach its end\n" + sim, sim.contains("[check]")
					&& (network ? sim.contains("[terminate]") : sim.contains("all_checked asserted")));
			return new String(Files.readAllBytes(find(out, fixture + ".v", log)), StandardCharsets.UTF_8);
		} finally {
			deleteRecursive(project);
		}
	}

	private static void vhdl(String fixture, String top, boolean network) throws Exception {
		Path project = setUp(fixture);
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, top + ".tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				// a network's testbench re-declares the top entity: its vhdl-gen copy is left out
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd"))
						.filter(p -> !(network && p.endsWith(File.separator + top + ".vhd") && p.contains("vhdl-gen")))
						.sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "-fsynopsys", "-frelaxed",
					"--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "-fsynopsys", "-frelaxed", "--workdir=w", top + "_tb"),
					out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			String sim = run(List.of("ghdl", "-r", "--std=08", "-fsynopsys", "-frelaxed", "--workdir=w", top + "_tb",
					"--stop-time=50us"), out);
			assertFalse("TRAPS T334: VHDL disagreed with the simulator\n" + sim,
					sim.contains("assertion failure") || sim.contains("assertion error"));
			assertTrue("the VHDL testbench must check something\n" + sim, sim.contains("[check]"));
			assertFalse("the VHDL testbench must end before its stop time\n" + sim,
					sim.contains("stopped by --stop-time"));
		} finally {
			deleteRecursive(project);
		}
	}

	private static Path source(Path project, String fixture) {
		return project.resolve("src/t334/" + fixture + ".cg");
	}

	private static Path setUp(String fixture) throws IOException {
		requireLspJar();
		Path file = findWorkspaceRoot().resolve("tools/qa/repro/T334/" + fixture + ".cg");
		Assume.assumeTrue("fixture missing: " + file, Files.isRegularFile(file));
		Path project = Files.createTempDirectory("t334-");
		Files.createDirectories(project.resolve("src/t334"));
		writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<projectDescription><name>t334</name></projectDescription>\n");
		Files.copy(file, source(project, fixture));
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
