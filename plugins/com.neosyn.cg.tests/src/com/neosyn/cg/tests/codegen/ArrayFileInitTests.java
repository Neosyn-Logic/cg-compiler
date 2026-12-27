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
 * A bundle whose constant array is read from a file, <code>i32 W[5] = file("w1.hex");</code>,
 * does the same thing in Fast Sim, iverilog and GHDL as the same bundle written with literals. The
 * Verilog reads it back with <code>$readmemh</code> from a copy of the file next to the module; the
 * VHDL is a constant aggregate. Negative values are two's complement at the element width
 * (<code>FFFFFFFF</code> is -1), comments are skipped.
 */
public class ArrayFileInitTests {

	private static final String HEX = "// five weights\n00000010 FFFFFFFF // 16 and -1\n00000003\n7FFFFFFF 80000000\n";

	private static final String CG = "package t;\n"
			+ "bundle Weights { i32 W[5] = file(\"w1.hex\"); }\n"
			+ "network Fw {\n"
			+ "    properties { test: { x: [ 0, 1, 2, 3, 4 ], y: [ 16, -1, 3, 2147483647, -2147483648 ] } }\n"
			+ "    in push i32 x;\n"
			+ "    out push i32 y;\n"
			+ "    t = new task { void loop() { y.write(Weights.W[x.read()]); } };\n"
			+ "}\n";

	@Test
	public void fastSimReadsTheFile() throws Exception {
		Path project = setUp();
		try {
			String sim = run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					project.resolve("src/t/Fw.cg").toString()), project);
			assertFalse(sim, sim.contains("Assertion failed"));
			assertTrue("all five values checked\n" + sim, sim.contains("Checks executed: 5"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void verilogReadsTheCopiedFile_iverilogAndYosys() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(), "--target",
					"verilog", "--output", out.toString()), project);
			Path dir = out.resolve("verilog-gen/t");
			String bundle = Files.readString(dir.resolve("Weights.v"));
			assertTrue("one $readmemh instead of the elements:\n" + bundle,
					bundle.contains("initial $readmemh(\"Weights_W.hex\", Weights_W);"));
			assertFalse("no element is printed:\n" + bundle, bundle.contains("32'h00000010"));
			assertTrue("the file is copied next to the module, as written",
					HEX.equals(Files.readString(dir.resolve("Weights_W.hex"))));
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			List<String> cmd = new ArrayList<>(List.of("iverilog", "-g2012", "-I", ".", "-o", "m.vvp",
					out.resolve("testbench/t/Fw.tb.v").toString(), "Fw.v", "Fw_t.v"));
			String built = run(cmd, dir);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			String sim = run(List.of("vvp", "-n", "m.vvp"), dir);
			assertFalse(sim, sim.contains("Assertion failed"));
			assertTrue("the testbench reaches its end\n" + sim, sim.contains("expected.all_checked asserted"));
			if (onPath("yosys")) {
				String y = run(List.of("yosys", "-q", "-p",
						"read_verilog -sv -I . Fw_t.v; hierarchy -top Fw_t; proc; memory"), dir);
				assertTrue("yosys reads the file\n" + y, lastExit == 0 && !y.contains("ERROR"));
			}
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void aDecimalFileIsConvertedToHexForVerilog() throws Exception {
		Path project = setUp();
		try {
			writeUtf8(project.resolve("src/t/w1.hex"), "16 -1 3\n2147483647 -2147483648\n");
			writeUtf8(project.resolve("src/t/Fw.cg"), CG.replace("file(\"w1.hex\")", "file(\"w1.hex\", dec)"));
			Path out = project.resolve("out");
			run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(), "--target",
					"verilog", "--output", out.toString()), project);
			Path dir = out.resolve("verilog-gen/t");
			assertTrue(Files.readString(dir.resolve("Weights.v")).contains("$readmemh(\"Weights_W.hex\", Weights_W)"));
			String hex = Files.readString(dir.resolve("Weights_W.hex")).toLowerCase(Locale.ROOT);
			assertTrue("the words are hex, two's complement:\n" + hex,
					hex.contains("ffffffff") && hex.contains("80000000") && hex.contains("7fffffff"));
		} finally {
			deleteRecursive(project);
		}
	}

	/** Two bundles in one package read a.hex-style files with the same basename: each gets its own copy. */
	@Test
	public void twoSourcesWithTheSameBasenameDoNotCollide() throws Exception {
		Path project = setUp();
		try {
			Files.createDirectories(project.resolve("src/a"));
			Files.createDirectories(project.resolve("src/b"));
			writeUtf8(project.resolve("src/a/w.hex"), "11 22\n");
			writeUtf8(project.resolve("src/b/w.hex"), "33 44\n");
			writeUtf8(project.resolve("src/t/Two.cg"), "package t;\n"
					+ "bundle A { u8 W[2] = file(\"../a/w.hex\"); }\n"
					+ "bundle B { u8 W[2] = file(\"../b/w.hex\"); }\n");
			Path out = project.resolve("out");
			run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(), "--target",
					"verilog", "--output", out.toString()), project);
			Path dir = out.resolve("verilog-gen/t");
			assertTrue(Files.readString(dir.resolve("A.v")).contains("$readmemh(\"A_W.hex\", A_W)"));
			assertTrue(Files.readString(dir.resolve("B.v")).contains("$readmemh(\"B_W.hex\", B_W)"));
			assertTrue("A keeps its own words", Files.readString(dir.resolve("A_W.hex")).contains("11"));
			assertTrue("B keeps its own words", Files.readString(dir.resolve("B_W.hex")).contains("33"));
			assertFalse(Files.readString(dir.resolve("B_W.hex")).contains("11"));
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void vhdlIsAConstantAggregate_ghdl() throws Exception {
		Path project = setUp();
		try {
			Path out = project.resolve("out");
			run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(), "--target",
					"vhdl", "--output", out.toString()), project);
			String pkg = Files.readString(out.resolve("vhdl-gen/t/Weights.vhd"));
			assertTrue("a constant aggregate, no file access:\n" + pkg,
					pkg.contains("constant Weights_W : Weights_W_type := (x\"00000010\", x\"ffffffff\"")
							&& !pkg.contains("file_open"));
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd")).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", "Fw_tb"), out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			String sim = run(List.of("ghdl", "-r", "--std=08", "--workdir=w", "Fw_tb", "--stop-time=10us"), out);
			assertFalse(sim, sim.contains("assertion failure") || sim.contains("Assertion failed"));
			assertTrue("the testbench reaches its end\n" + sim, sim.contains("expected.all_checked asserted"));
		} finally {
			deleteRecursive(project);
		}
	}

	private static Path setUp() throws IOException {
		requireLspJar();
		Path project = Files.createTempDirectory("t369-");
		Files.createDirectories(project.resolve("src/t"));
		writeUtf8(project.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
						+ "<projectDescription><name>t369</name></projectDescription>\n");
		writeUtf8(project.resolve("src/t/w1.hex"), HEX);
		writeUtf8(project.resolve("src/t/Fw.cg"), CG);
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
