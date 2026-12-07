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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Assume;
import org.junit.Test;

/**
 * TRAPS T219: `terminate: "a.finished && b.finished"` was accepted silently and split at the first
 * '.', so simulate died with a ClassFormatError (field "finished && b.finished") and the generated
 * testbench did not elaborate. Decision 2026-11-08: `terminate:` takes one or more `instance.flag`
 * joined by `&&`; any other form is a blocking error that shows the accepted one. Fixtures in
 * tools/qa/repro/T219: TwoDone (b finishes three cycles after a, so ending on a alone would skip
 * b's check), TermOr, TermNoInstance, TermNotBool.
 */
public class TerminateFormTests {

	/** fixture -> the message simulate AND generate must print */
	private static final String[][] REFUSED = {
			{ "TermOr", "\"a.finished || b.finished\" is not of that form" },
			{ "TermNoInstance", "\"c\" is not an instance of network TermNoInstance (its instances: a, b)" },
			{ "TermNotBool", "\"a.count\" must name a bool state variable of instance a (it has: finished)" } };

	@Test
	public void twoFlagsEndTheRunWhenBothAreSet() throws Exception {
		Path lspJar = requireLspJar();
		Path project = setUp("TwoDone");
		try {
			String sim = run(List.of("java", "-jar", lspJar.toString(), "simulate",
					project.resolve("src/t219/TwoDone.cg").toString()), project);
			assertTrue("TRAPS T219: both checks must run, then the run ends\n" + sim,
					sim.contains("Simulation completed successfully.") && sim.contains("Checks executed: 2"));

			if (available("iverilog", "-V")) {
				Path out = project.resolve("out-verilog");
				assertTrue(generate(lspJar, project, out, "verilog").contains("Success!"));
				List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-s", "TwoDone_tb", "-o",
						project.resolve("td.vvp").toString(), "-Y", ".v"));
				try (Stream<Path> walk = Files.walk(out.resolve("verilog-gen"))) {
					for (Path dir : walk.filter(Files::isDirectory).collect(Collectors.toList())) {
						cmd.add("-y");
						cmd.add(dir.toString());
					}
				}
				cmd.add(out.resolve("testbench/t219/TwoDone.tb.v").toString());
				String build = run(cmd, project);
				assertTrue("iverilog build\n" + build, lastExit == 0);
				String verilog = run(List.of("vvp", "-n", project.resolve("td.vvp").toString()), project);
				assertTrue("verilog: b's check, then the end on both flags\n" + verilog,
						verilog.contains("in TwoDone_b: (2 + 2) == 4 first passed")
								&& verilog.contains("[terminate] a.finished && b.finished asserted")
								&& !verilog.contains("Assertion failed"));
			}

			if (available("ghdl", "--version")) {
				Path out = project.resolve("out-vhdl");
				assertTrue(generate(lspJar, project, out, "vhdl").contains("Success!"));
				Path work = Files.createDirectories(project.resolve("work"));
				List<String> files = new ArrayList<>();
				try (Stream<Path> walk = Files.walk(out.resolve("vhdl-gen"))) {
					files.addAll(walk.map(Path::toString).filter(p -> p.endsWith(".vhd")).sorted()
							.collect(Collectors.toList()));
				}
				files.add(out.resolve("testbench/t219/TwoDone.tb.vhd").toString());
				// -i then -m: ghdl orders the units itself (a sorted list puts TwoDone.vhd before
				// TwoDone_a.vhd, so -a in that order fails with "unit twodone_a not found")
				List<String> imp = ghdl(work, "-i", files.get(0));
				imp.addAll(files.subList(1, files.size()));
				String i = run(imp, project);
				assertTrue("ghdl -i\n" + i, lastExit == 0);
				String e = run(ghdl(work, "-m", "TwoDone_tb"), project);
				assertTrue("ghdl -m\n" + e, lastExit == 0);
				List<String> r = ghdl(work, "-r", "TwoDone_tb");
				r.add("--stop-time=200us");
				String vhdl = run(r, project);
				assertTrue("vhdl: b's check, then the end on both flags\n" + vhdl,
						vhdl.contains("in TwoDone_b: (2 + 2) == 4 first passed")
								&& vhdl.contains("[terminate] a.finished && b.finished asserted")
								&& !vhdl.contains("assertion failure"));
			}
		} finally {
			deleteRecursive(project);
		}
	}

	/**
	 * TRAPS T278: GHDL reads a VHDL-2008 external name only in its mcode build; the LLVM and GCC builds
	 * (oss-cad-suite's) die "NULL access dereferenced" at the first read. So the VHDL test bench must
	 * not use one: each flag leaves its task through a port, crosses the test network through another,
	 * and the test bench tests that.
	 */
	@Test
	public void vhdlTestbenchReadsTheFlagsThroughPorts() throws Exception {
		Path lspJar = requireLspJar();
		Path project = setUp("TwoDone");
		try {
			Path out = project.resolve("out-vhdl");
			assertTrue(generate(lspJar, project, out, "vhdl").contains("Success!"));
			String tb = Files.readString(out.resolve("testbench/t219/TwoDone.tb.vhd"));
			assertTrue("TRAPS T278: no external name in the test bench\n" + tb, !tb.contains("<< signal"));
			assertTrue("the test bench maps both flag ports\n" + tb,
					tb.contains("terminate_a_finished => terminate_a_finished")
							&& tb.contains("terminate_b_finished => terminate_b_finished"));
			assertTrue("and ends on both\n" + tb,
					tb.contains("if terminate_a_finished = '1' and terminate_b_finished = '1' then"));
			String network = Files.readString(out.resolve("vhdl-gen/t219/TwoDone.vhd"));
			assertTrue("the test network passes each flag up\n" + network,
					network.contains("terminate_a_finished : out std_logic")
							&& network.contains("terminate_finished => terminate_a_finished")
							&& network.contains("terminate_finished => terminate_b_finished"));
			String a = Files.readString(out.resolve("vhdl-gen/t219/TwoDone_a.vhd"));
			assertTrue("the task copies its flag to its port\n" + a,
					a.contains("terminate_finished : out std_logic") && a.contains("terminate_finished <= finished;"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void anyOtherFormIsABlockingError() throws Exception {
		Path lspJar = requireLspJar();
		for (String[] refused : REFUSED) {
			Path project = setUp(refused[0]);
			try {
				String sim = run(List.of("java", "-jar", lspJar.toString(), "simulate",
						project.resolve("src/t219/" + refused[0] + ".cg").toString()), project);
				assertTrue(refused[0] + ": simulate must refuse with the message\n" + sim,
						sim.contains(refused[1]) && sim.contains("Cannot simulate") && !sim.contains("Error: LinkageError")
								&& !sim.contains("Exception"));
				String gen = generate(lspJar, project, project.resolve("out"), "verilog");
				assertTrue(refused[0] + ": generate must refuse with the message\n" + gen,
						gen.contains(refused[1]) && gen.contains("Cannot generate HDL") && !gen.contains("Success!"));
			} finally {
				deleteRecursive(project);
			}
		}
	}

	private static Path setUp(String fixture) throws IOException {
		requireLspJar();
		Path fixtures = findWorkspaceRoot().resolve("tools/qa/repro/T219");
		Assume.assumeTrue("fixture missing: " + fixtures, Files.isRegularFile(fixtures.resolve(fixture + ".cg")));
		Path project = Files.createTempDirectory("t219-");
		Files.createDirectories(project.resolve("src/t219"));
		writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>t219-"
				+ fixture + "</name></projectDescription>\n");
		Files.copy(fixtures.resolve(fixture + ".cg"), project.resolve("src/t219/" + fixture + ".cg"));
		return project;
	}

	private static String generate(Path lspJar, Path project, Path out, String target)
			throws IOException, InterruptedException {
		return run(List.of("java", "-jar", lspJar.toString(), "generate", project.toString(), "--target", target,
				"--output", out.toString()), project);
	}

	private static List<String> ghdl(Path work, String command, String target) {
		return new ArrayList<>(List.of("ghdl", command, "--std=08", "-fsynopsys", "-frelaxed",
				"--workdir=" + work, target));
	}

	private static boolean available(String tool, String flag) {
		try {
			Process p = new ProcessBuilder(tool, flag).redirectErrorStream(true).start();
			p.getInputStream().readAllBytes();
			return p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0;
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
