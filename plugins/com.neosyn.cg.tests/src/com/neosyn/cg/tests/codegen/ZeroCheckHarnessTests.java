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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.neosyn.cg.tests.LspClient;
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
import org.junit.Test;

/**
 * A {@code test:} block that lists expected values for NO output checks nothing. A design with NO output
 * port ran Fast Sim to its 10M-cycle limit ("timed out", ~50 s), its generated HDL testbench had no end
 * (iverilog and GHDL ran forever), and the compiler said nothing. Now: (1) a warning at the test block;
 * (2) the Verilog and VHDL testbenches fail with "[verified nothing]" once the stimulus is spent plus a
 * drain, and Fast Sim ends there too, failing with "executed ZERO checks" as it already did for an unchecked output.
 *
 * <p>A test that checks one output must not change: {@code OneCheck} is generated beside them.
 */
public class ZeroCheckHarnessTests {

	private static final String SOURCE = "package t330;\n"
			// line 2: an output, but the block checks none of it
			+ "task NoCheck {\n"
			+ "  properties { test: { a: [ 5, 6, 7 ] } }\n"
			+ "  in push u8 a; out push u8 o;\n"
			+ "  void loop() { if (a.available()) { o.write(a.read()); } }\n"
			+ "}\n"
			// line 7: no output port at all
			+ "task Sink {\n"
			+ "  properties { test: { a: [ 5, 6, 7 ] } }\n"
			+ "  in push u8 a;\n"
			+ "  u8 sum;\n"
			+ "  void loop() { if (a.available()) { sum += a.read(); } }\n"
			+ "}\n"
			// line 13: one check -- no warning, no change
			+ "task OneCheck {\n"
			+ "  properties { test: { a: [ 5, 6, 7 ], o: [ 5 ] } }\n"
			+ "  in push u8 a; out push u8 o;\n"
			+ "  void loop() { if (a.available()) { o.write(a.read()); } }\n"
			+ "}\n";

	private static final String WARNING = "this test checks nothing: ";

	@Test
	public void aTestThatChecksNoOutputIsWarned() throws Exception {
		Path lspJar = requireLspJar();
		Path project = setUp();
		try {
			String gen = generate(lspJar, project, project.resolve("out"), "verilog");
			assertTrue("generate still builds\n" + gen, gen.contains("Success!"));
			assertTrue("T330: an unchecked output is named, with the fix\n" + gen,
					gen.contains("warning: T330.cg:3: " + WARNING + "no expected values for any output (o)")
							&& gen.contains("e.g. `o: [...]`"));
			assertTrue("T330: a design with no output port is warned too\n" + gen,
					gen.contains("warning: T330.cg:8: " + WARNING + "\"Sink\" has no output port"));
			assertFalse("a test that checks an output is not warned\n" + gen, gen.contains("T330.cg:14: " + WARNING));
		} finally {
			deleteRecursive(project);
		}
	}

	/**
	 * The same warning on the editor's path: {@code neosyn/generateIR}, which the extension runs on save,
	 * returns it in {@code warnings} beside "missing test values for port" (measured 12-07: neither
	 * reaches publishDiagnostics; both are in the IR output's warnings).
	 */
	@Test
	public void theEditorsGenerateIrReturnsTheWarning() throws Exception {
		Path lspJar = requireLspJar();
		Path project = setUp();
		LspClient lsp = null;
		try {
			lsp = new LspClient(lspJar, project);
			JsonObject init = new JsonObject();
			init.add("processId", JsonNull.INSTANCE);
			init.addProperty("rootUri", project.toUri().toString());
			init.add("capabilities", new JsonObject());
			lsp.request("initialize", init, 180);
			lsp.notify("initialized", new JsonObject());
			JsonObject p = new JsonObject();
			p.addProperty("uri", project.resolve("src/t330/T330.cg").toUri().toString());
			JsonObject result = lsp.request("neosyn/generateIR", p, 300);
			JsonArray warnings = result.has("warnings") ? result.getAsJsonArray("warnings") : new JsonArray();
			List<String> ours = new ArrayList<>();
			for (JsonElement w : warnings) {
				if (w.getAsString().contains(WARNING)) {
					ours.add(w.getAsString().substring(0, w.getAsString().indexOf(WARNING)));
				}
			}
			ours.sort(null);
			assertEquals("T330: on NoCheck's and Sink's test blocks, not OneCheck's\n" + result,
					List.of("T330.cg:3: ", "T330.cg:8: "), ours);
		} finally {
			if (lsp != null) {
				lsp.close();
			}
			deleteRecursive(project);
		}
	}

	@Test
	public void theHdlTestbenchOfATestThatChecksNothingEnds() throws Exception {
		Path lspJar = requireLspJar();
		Path project = setUp();
		try {
			Path v = project.resolve("out-verilog");
			assertTrue(generate(lspJar, project, v, "verilog").contains("Success!"));
			for (String name : new String[] { "NoCheck", "Sink" }) {
				String tb = Files.readString(v.resolve("testbench/t330/" + name + ".tb.v"));
				// 3 stimulus values + the 100-cycle drain
				assertTrue("T330: " + name + "'s testbench fails once the stimulus is spent\n" + tb,
						tb.contains("if (zero_check_cycles == 103) begin")
								&& tb.contains("$display(\"[verified nothing] the test checks no output")
								&& tb.contains("$fatal(1);"));
			}
			String checked = Files.readString(v.resolve("testbench/t330/OneCheck.tb.v"));
			assertFalse("a test that checks an output keeps its testbench\n" + checked,
					checked.contains("zero_check") || checked.contains("verified nothing"));

			Path h = project.resolve("out-vhdl");
			assertTrue(generate(lspJar, project, h, "vhdl").contains("Success!"));
			String vhd = Files.readString(h.resolve("testbench/t330/Sink.tb.vhd"));
			assertTrue("T330: the VHDL testbench fails the same way\n" + vhd,
					vhd.contains("if cycles = 103 then")
							&& vhd.contains("report \"[verified nothing] the test checks no output")
							&& vhd.contains("severity failure;"));
			assertFalse(Files.readString(h.resolve("testbench/t330/OneCheck.tb.vhd")).contains("zero_check"));

			// The generated testbenches must also behave that way when built and run.
			if (available("iverilog", "-V")) {
				assertIverilogTestbenchesEndFailing(project, v);
			}
			if (available("ghdl", "--version")) {
				assertGhdlTestbenchEndsFailing(project, h);
			}
		} finally {
			deleteRecursive(project);
		}
	}

	private static void assertIverilogTestbenchesEndFailing(Path project, Path v)
			throws IOException, InterruptedException {
		for (String name : new String[] { "NoCheck", "Sink" }) {
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-s", name + "_tb", "-o",
					project.resolve(name + ".vvp").toString()));
			cmd.addAll(files(v.resolve("verilog-gen"), ".v"));
			cmd.add(v.resolve("testbench/t330/" + name + ".tb.v").toString());
			String build = run(cmd, project);
			assertEquals("iverilog build\n" + build, 0, lastExit);
			String sim = run(List.of("vvp", "-n", project.resolve(name + ".vvp").toString()), project);
			assertTrue("iverilog: " + name + " ends, failing\n" + sim,
					sim.contains("[verified nothing] the test checks no output: stopped after 103 cycles")
							&& lastExit != 0);
		}
	}

	private static void assertGhdlTestbenchEndsFailing(Path project, Path h)
			throws IOException, InterruptedException {
		Path work = Files.createDirectories(project.resolve("work"));
		List<String> imp = ghdl(work, "-i");
		imp.addAll(files(h.resolve("vhdl-gen"), ".vhd"));
		imp.add(h.resolve("testbench/t330/Sink.tb.vhd").toString());
		String i = run(imp, project);
		assertEquals("ghdl -i\n" + i, 0, lastExit);
		List<String> m = ghdl(work, "-m");
		m.add("Sink_tb");
		String e = run(m, project);
		assertEquals("ghdl -m\n" + e, 0, lastExit);
		List<String> r = ghdl(work, "-r");
		r.add("Sink_tb");
		r.add("--stop-time=200us");
		String sim = run(r, project);
		assertTrue("GHDL: Sink ends, failing, before the stop time\n" + sim,
				sim.contains("[verified nothing] the test checks no output") && !sim.contains("stop-time")
						&& lastExit != 0);
	}

	@Test
	public void fastSimEndsADesignWithNoOutputInsteadOfTimingOut() throws Exception {
		Path lspJar = requireLspJar();
		Path project = setUp();
		try {
			long start = System.nanoTime();
			String sim = run(List.of("java", "-jar", lspJar.toString(), "simulate",
					project.resolve("src/t330/T330.cg").toString(), "--entity", "Sink"), project);
			long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
			assertTrue("T330: Fast Sim fails it as verified nothing, like an unchecked output\n" + sim,
					sim.contains("executed ZERO checks") && !sim.contains("timed out"));
			assertTrue("...without running to the cycle limit (" + seconds + " s)", seconds < 30);
		} finally {
			deleteRecursive(project);
		}
	}

	private static Path setUp() throws IOException {
		Path project = Files.createTempDirectory("t330-");
		Files.createDirectories(project.resolve("src/t330"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t330</name></projectDescription>\n");
		writeUtf8(project.resolve("src/t330/T330.cg"), SOURCE);
		return project;
	}

	private static List<String> files(Path dir, String extension) throws IOException {
		try (Stream<Path> walk = Files.walk(dir)) {
			return walk.map(Path::toString).filter(p -> p.endsWith(extension)).sorted()
					.collect(Collectors.toList());
		}
	}

	private static String generate(Path lspJar, Path project, Path out, String target)
			throws IOException, InterruptedException {
		return run(List.of("java", "-jar", lspJar.toString(), "generate", project.toString(), "--target", target,
				"--output", out.toString()), project);
	}

	private static List<String> ghdl(Path work, String command) {
		return new ArrayList<>(List.of("ghdl", command, "--std=08", "-fsynopsys", "-frelaxed",
				"--workdir=" + work));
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
		pb.redirectOutput(cwd.resolve("run.out").toFile());
		Process p = pb.start();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			fail("timed out: " + command);
		}
		lastExit = p.exitValue();
		return Files.readString(cwd.resolve("run.out"), StandardCharsets.UTF_8);
	}
}
