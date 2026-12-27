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
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * Names in the generated HDL that clashed with a name of the design, or that the design's names
 * meant something else than the reader thought. The simulator was right each time; the HDL did not
 * build behind a clean generate, or nothing said a name had been taken.
 * <ul>
 * <li>Fixture tools/qa/repro/T338/PortS3.cg: the testbench's stimulus and checker FSMs named
 * their states {@code s0, s1, ...} beside ports named after the design's, so a port {@code s3}
 * was declared twice in the Verilog testbench, and a port {@code s_s1} twice in the VHDL one
 * (states print {@code s_<name>} there).</li>
 * <li>Fixture tools/qa/repro/T338/PortFsm.cg: the same in a design: a port {@code FSM} beside
 * the state register (Verilog and VHDL), a port {@code FSM_PortFsm_1} beside the task's second
 * state (Verilog).</li>
 * <li>Fixture tools/qa/repro/T341/Vhdl2008Names.cg: VHDL-2008 reserved words ({@code release},
 * {@code sequence}, {@code property}, {@code vunit}) were printed as names; GHDL --std=08 refused
 * the VHDL.</li>
 * <li>Fixture tools/qa/repro/T342/CaseShadow.cg: a declaration named like an enum literal the
 * task sees bare shadows it ({@code case GO:} took {@code const int GO}); now warned.</li>
 * </ul>
 * Each HDL leg is skipped when its simulator is not installed.
 */
public class GeneratedNameTests {

	private static final String T338_TB = "T338/PortS3";
	private static final String T338_FSM = "T338/PortFsm";
	private static final String T341 = "T341/Vhdl2008Names";
	private static final String T342 = "T342/CaseShadow";

	@Test
	public void testbenchStatesDoNotClashWithPorts_simulator() throws Exception {
		simulator(T338_TB, 4);
	}

	@Test
	public void testbenchStatesDoNotClashWithPorts_verilog() throws Exception {
		verilog(T338_TB);
	}

	@Test
	public void testbenchStatesDoNotClashWithPorts_vhdl() throws Exception {
		vhdl(T338_TB);
	}

	@Test
	public void fsmRegisterAndStatesDoNotClashWithPorts_simulator() throws Exception {
		simulator(T338_FSM, 2);
	}

	@Test
	public void fsmRegisterAndStatesDoNotClashWithPorts_verilog() throws Exception {
		verilog(T338_FSM);
	}

	@Test
	public void fsmRegisterAndStatesDoNotClashWithPorts_vhdl() throws Exception {
		vhdl(T338_FSM);
	}

	@Test
	public void vhdl2008ReservedWordsAreRenamed_simulator() throws Exception {
		simulator(T341, 4);
	}

	@Test
	public void vhdl2008ReservedWordsAreRenamed_verilog() throws Exception {
		verilog(T341);
	}

	@Test
	public void vhdl2008ReservedWordsAreRenamed_vhdl() throws Exception {
		vhdl(T341);
	}

	/** The port warning knows `release` is reserved in both languages, as the rename does. */
	@Test
	public void vhdl2008ReservedPortIsWarnedForBothLanguages() throws Exception {
		Path project = setUp(T341);
		try {
			String gen = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", project.resolve("out").toString()), project);
			assertTrue("generate builds\n" + gen, gen.contains("Success!"));
			assertTrue("TRAPS T341: `release` is a VHDL-2008 keyword too\n" + gen,
					gen.contains("warning: Vhdl2008Names.cg:11: `release` is a keyword in Verilog and VHDL"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void declarationShadowingAnEnumLiteralIsWarned() throws Exception {
		Path project = setUp(T342);
		try {
			String gen = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", project.resolve("out").toString()), project);
			assertTrue("generate still builds (a warning)\n" + gen, gen.contains("Success!"));
			List<String> warnings = new ArrayList<>();
			for (String line : gen.split("\n")) {
				if (line.contains("shadows the enum literal")) {
					warnings.add(line.substring(line.indexOf("warning: ")).trim());
				}
			}
			assertEquals("TRAPS T342: one warning per shadowing declaration, none for IDLE\n" + gen, List.of(
					"warning: CaseShadow.cg:15: The const 'GO' shadows the enum literal Mode.GO: a bare 'GO' in this"
							+ " task is the const, so `case GO:` on a Mode does not match Mode.GO. Rename the const.",
					"warning: CaseShadow.cg:16: The state variable 'LOW' shadows the enum literal Level.LOW: a bare"
							+ " 'LOW' in this task is the state variable, so `case LOW:` on a Level does not match"
							+ " Level.LOW. Rename the state variable.",
					"warning: CaseShadow.cg:21: The local variable 'HALT' shadows the enum literal Mode.HALT: a bare"
							+ " 'HALT' in this task is the local variable, so `case HALT:` on a Mode does not match"
							+ " Mode.HALT. Rename the local variable."),
					warnings);
		} finally {
			deleteRecursive(project);
		}
	}

	private static void simulator(String fixture, int checks) throws Exception {
		Path project = setUp(fixture);
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					source(project, fixture).toString()), project);
			assertFalse(trap(fixture) + ": the simulator disagreed with the expected vectors\n" + sim,
					sim.contains("Assertion failed") || sim.contains("mismatch"));
			// a run that checked nothing must not pass
			assertTrue("the simulator must check every vector\n" + sim, sim.contains("Checks executed: " + checks));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void verilog(String fixture) throws Exception {
		Path project = setUp(fixture);
		String entity = entity(fixture);
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path dut = find(out, entity + ".v", log);
			Path tb = find(out, entity + ".tb.v", log);
			String built = run(List.of("iverilog", "-g2012", "-I", dut.getParent().toString(), "-o", "m.vvp",
					tb.toString(), dut.toString()), out);
			assertTrue(trap(fixture) + ": iverilog failed\n" + built, lastExit == 0);
			check(fixture, "Verilog", run(List.of("vvp", "-n", "m.vvp"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void vhdl(String fixture) throws Exception {
		Path project = setUp(fixture);
		String entity = entity(fixture);
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, entity + ".tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd")).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", entity + "_tb"), out);
			assertTrue(trap(fixture) + ": ghdl build failed\n" + i + m, lastExit == 0);
			check(fixture, "VHDL",
					run(List.of("ghdl", "-r", "--std=08", "--workdir=w", entity + "_tb", "--stop-time=10us"), out));
		} finally {
			deleteRecursive(project);
		}
	}

	private static void check(String fixture, String backend, String sim) {
		assertFalse(trap(fixture) + ": " + backend + " disagreed with the simulator\n" + sim,
				sim.contains("Assertion failed") || sim.contains("assertion failure"));
		// the testbench's own end marker is what says every vector was checked
		assertTrue("the " + backend + " testbench must check all its vectors\n" + sim,
				sim.contains("[check]") && sim.contains("all_checked asserted"));
	}

	private static String trap(String fixture) {
		return "TRAPS " + fixture.substring(0, fixture.indexOf('/'));
	}

	private static String entity(String fixture) {
		return fixture.substring(fixture.indexOf('/') + 1);
	}

	private static String pkg(String fixture) {
		return trap(fixture).substring("TRAPS ".length()).toLowerCase(Locale.ROOT);
	}

	private static Path source(Path project, String fixture) {
		return project.resolve("src/" + pkg(fixture) + "/" + entity(fixture) + ".cg");
	}

	private static Path setUp(String fixture) throws IOException {
		requireLspJar();
		Path file = findWorkspaceRoot().resolve("tools/qa/repro/" + fixture + ".cg");
		Assume.assumeTrue("fixture missing: " + file, Files.isRegularFile(file));
		Path project = Files.createTempDirectory(pkg(fixture) + "-");
		Files.createDirectories(project.resolve("src/" + pkg(fixture)));
		writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>"
				+ pkg(fixture) + "</name></projectDescription>\n");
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
