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
import static org.junit.Assert.assertEquals;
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
 * Struct variables: fields that live across a clock step, whole reads in the clock that writes them
 * (tools/qa/repro/T398), the element loop the whole-array error points to (T401), compound
 * assignment to a field (T403), and `const` functions reading a struct state variable (T404). Also the
 * signed values the compiler knows at compile time, which must keep their sign in the HDL.
 * Each fixture is a network whose sink prints what it receives: Fast Sim, iverilog and GHDL must print
 * exactly the expected lines. Each HDL leg is skipped when its simulator is not installed.
 */
public class StructAcrossStepTests {

	private static final String[] KEPT = { "1 2", "3 2", "3 2", "10 2", "10 11", "20 2", "20 3", "20 4", "20 5",
			"33 31", "32 31", "40 41" };
	private static final String[] STATE = { "1 2", "7 2", "7 4", "9 4", "4 4" };
	private static final String[] PORT_READ = { "1 5", "101 5" };
	private static final String[] PORTS = { "1 2", "5 2", "5 6" };
	private static final String[] STRUCT_ARRAY = { "2 2" };

	private static final String[] ELEMENTS = { "1", "4", "6", "7", "10", "12", "14", "16", "18", "19", "20", "21" };

	private static final String[] COMPOUND = { "46", "50", "11", "13", "26", "4", "0", "255", "-128", "127", "-4",
			"10", "3", "12", "8", "9", "5", "3", "7", "8", "9", "165", "168" };

	private static final String[] CONST_READ = { "0", "5", "13", "6", "6", "3", "5", "7", "8", "11", "21", "20",
			"33", "21" };

	private static final String[] SIGNED_WRAP = { "-2", "7", "-128", "-128", "-128", "-32768", "-2147483648",
			"-4611686018427387904", "-128", "-126", "-56", "-56", "-128", "-56", "7", "1", "-64", "-128", "128",
			"-256" };
	private static final String[] SIGNED_SHIFTS = { "-4", "-1", "-25", "-3", "-128", "128", "-127" };

	private static int lastExit;

	@Test
	public void localStructKeepsEveryFieldInFastSim() throws Exception {
		simulator("T398/Kept", KEPT);
	}

	@Test
	public void localStructKeepsEveryFieldInVerilog() throws Exception {
		verilog("T398/Kept", KEPT);
	}

	@Test
	public void localStructKeepsEveryFieldInVhdl() throws Exception {
		vhdl("T398/Kept", KEPT);
	}

	@Test
	public void stateStructReadsAfterWritesInFastSim() throws Exception {
		simulator("T398/State", STATE);
	}

	@Test
	public void stateStructReadsAfterWritesInVerilog() throws Exception {
		verilog("T398/State", STATE);
	}

	@Test
	public void stateStructReadsAfterWritesInVhdl() throws Exception {
		vhdl("T398/State", STATE);
	}

	@Test
	public void portStructStaysInTheLocalInFastSim() throws Exception {
		simulator("T398/PortRead", PORT_READ);
	}

	@Test
	public void portStructStaysInTheLocalInVerilog() throws Exception {
		verilog("T398/PortRead", PORT_READ);
	}

	@Test
	public void portStructStaysInTheLocalInVhdl() throws Exception {
		vhdl("T398/PortRead", PORT_READ);
	}

	@Test
	public void keptStructReachesSyncAndStreamPortsInFastSim() throws Exception {
		simulator("T398/Ports", PORTS);
	}

	@Test
	public void keptStructReachesSyncAndStreamPortsInVerilog() throws Exception {
		verilog("T398/Ports", PORTS);
	}

	@Test
	public void keptStructReachesSyncAndStreamPortsInVhdl() throws Exception {
		vhdl("T398/Ports", PORTS);
	}

	@Test
	public void structArrayReadsAfterStepInFastSim() throws Exception {
		simulator("T398/StructArray", STRUCT_ARRAY);
	}

	@Test
	public void structArrayReadsAfterStepInVerilog() throws Exception {
		verilog("T398/StructArray", STRUCT_ARRAY);
	}

	@Test
	public void structArrayReadsAfterStepInVhdl() throws Exception {
		vhdl("T398/StructArray", STRUCT_ARRAY);
	}

	@Test
	public void arraysAreCopiedElementByElementInFastSim() throws Exception {
		simulator("T401/Elements", ELEMENTS);
	}

	@Test
	public void arraysAreCopiedElementByElementInVerilog() throws Exception {
		verilog("T401/Elements", ELEMENTS);
	}

	@Test
	public void arraysAreCopiedElementByElementInVhdl() throws Exception {
		vhdl("T401/Elements", ELEMENTS);
	}

	@Test
	public void compoundAssignmentToStructFieldsInFastSim() throws Exception {
		simulator("T403/Compound", COMPOUND);
	}

	@Test
	public void compoundAssignmentToStructFieldsInVerilog() throws Exception {
		verilog("T403/Compound", COMPOUND);
	}

	@Test
	public void compoundAssignmentToStructFieldsInVhdl() throws Exception {
		vhdl("T403/Compound", COMPOUND);
	}

	@Test
	public void constFunctionReadsStructStateInFastSim() throws Exception {
		simulator("T404/ConstRead", CONST_READ);
	}

	@Test
	public void constFunctionReadsStructStateInVerilog() throws Exception {
		verilog("T404/ConstRead", CONST_READ);
	}

	@Test
	public void constFunctionReadsStructStateInVhdl() throws Exception {
		vhdl("T404/ConstRead", CONST_READ);
	}

	@Test
	public void knownSignedValueKeepsItsSignInFastSim() throws Exception {
		simulator("T406/Wrap", SIGNED_WRAP);
	}

	@Test
	public void knownSignedValueKeepsItsSignInVerilog() throws Exception {
		verilog("T406/Wrap", SIGNED_WRAP);
	}

	@Test
	public void knownSignedValueKeepsItsSignInVhdl() throws Exception {
		vhdl("T406/Wrap", SIGNED_WRAP);
	}

	@Test
	public void shiftsAndDivisionsOfKnownNegativesBuildInFastSim() throws Exception {
		simulator("T406/Shifts", SIGNED_SHIFTS);
	}

	@Test
	public void shiftsAndDivisionsOfKnownNegativesBuildInVerilog() throws Exception {
		verilog("T406/Shifts", SIGNED_SHIFTS);
	}

	@Test
	public void shiftsAndDivisionsOfKnownNegativesBuildInVhdl() throws Exception {
		vhdl("T406/Shifts", SIGNED_SHIFTS);
	}

	private static void simulator(String fixture, String[] expected) throws Exception {
		Path project = setUp(fixture);
		try {
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					source(fixture), "--max-cycles", "500"), project);
			check("Fast Sim", expected, log);
		} finally {
			deleteRecursive(project);
		}
	}

	private static void verilog(String fixture, String[] expected) throws Exception {
		Path project = setUp(fixture);
		String network = network(fixture);
		try {
			Path out = project.resolve("out");
			final String log = generate(project, out, "verilog");
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));

			// The testbench holds its own copy of the network; a package file of constants has no module.
			List<String> build = new ArrayList<>(List.of("iverilog", "-g2012", "-s", network + "_tb", "-o", "m.vvp"));
			Path dutDirectory = null;
			for (Path file : hdlFiles(out, ".v")) {
				if (Files.readString(file).lines().anyMatch(line -> line.startsWith("module "))
						&& !isGeneratedTop(file, network + ".v")) {
					build.add(file.toString());
					dutDirectory = file.getParent();
				}
			}
			assertTrue("nothing generated\n" + log, dutDirectory != null);
			build.addAll(1, List.of("-I", dutDirectory.toString()));
			String built = run(build, out);
			assertTrue("iverilog failed\n" + built, lastExit == 0);

			check("Verilog", expected, run(List.of("vvp", "-n", "m.vvp"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void vhdl(String fixture, String[] expected) throws Exception {
		Path project = setUp(fixture);
		String network = network(fixture);
		try {
			Path out = project.resolve("out");
			final String log = generate(project, out, "vhdl");
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));

			Files.createDirectories(out.resolve("w"));
			List<String> analyse = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			for (Path file : hdlFiles(out, ".vhd")) {
				if (!isGeneratedTop(file, network + ".vhd")) {
					analyse.add(file.toString());
				}
			}
			final String analysed = run(analyse, out);
			String entity = network.toLowerCase(java.util.Locale.ROOT) + "_tb";
			String built = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", entity), out);
			assertTrue("ghdl build failed\n" + log + analysed + built, lastExit == 0);

			check("VHDL", expected,
					run(List.of("ghdl", "-r", "--std=08", "--workdir=w", entity, "--stop-time=10us"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static String generate(Path project, Path out, String target) throws Exception {
		return run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(), "--target",
				target, "--output", out.toString()), project);
	}

	private static List<Path> hdlFiles(Path out, String extension) throws IOException {
		try (Stream<Path> walk = Files.walk(out)) {
			return walk.filter(p -> p.toString().endsWith(extension)).sorted().collect(Collectors.toList());
		}
	}

	private static boolean isGeneratedTop(Path file, String topFile) {
		return file.getFileName().toString().equals(topFile) && !file.toString().contains("testbench");
	}

	private static void check(String simulator, String[] expected, String log) {
		List<String> printed = log.lines().filter(line -> line.startsWith("got "))
				.map(line -> line.substring("got ".length()).trim()).collect(Collectors.toList());
		assertEquals(simulator + " received\n" + log, List.of(expected), printed);
	}

	/** The network of a fixture named {@code T398/Kept}: {@code Kept}. */
	private static String network(String fixture) {
		return fixture.substring(fixture.indexOf('/') + 1);
	}

	private static String pkg(String fixture) {
		return fixture.substring(0, fixture.indexOf('/')).toLowerCase(java.util.Locale.ROOT);
	}

	private static String source(String fixture) {
		return "src/" + pkg(fixture) + "/" + network(fixture) + ".cg";
	}

	private static Path setUp(String fixture) throws IOException {
		Path file = findWorkspaceRoot().resolve("tools/qa/repro/" + fixture + ".cg");
		org.junit.Assume.assumeTrue("fixture missing: " + file, Files.isRegularFile(file));
		Path project = Files.createTempDirectory(pkg(fixture) + "-");
		Files.createDirectories(project.resolve("src/" + pkg(fixture)));
		writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<projectDescription><name>" + pkg(fixture) + "</name></projectDescription>\n");
		Files.copy(file, project.resolve(source(fixture)));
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
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.directory(cwd.toFile());
		pb.redirectErrorStream(true);
		pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
		// a file, not the pipe: a chatty simulation would fill the pipe and never exit
		Path log = Files.createTempFile(cwd, "run", ".log");
		pb.redirectOutput(log.toFile());
		Process p = pb.start();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			fail("timed out: " + command);
		}
		lastExit = p.exitValue();
		return new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
	}
}
