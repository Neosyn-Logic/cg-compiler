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
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * A signed value narrowed by the Verilog back end must stay signed where signedness matters.
 *
 * <p>The back end narrows a wider signed temporary with a part-select, {@code v[4 : 0]}, and a Verilog
 * part-select is ALWAYS unsigned. Compared with a signed literal, the whole comparison became unsigned:
 * {@code b[4 : 0] < 5'sh0} was never true, and {@code running >= -10} on an {@code int<8>} compared with
 * 246. The simulator was right, so such a design passed simulation and was wrong in hardware. Found by
 * porting projf's TMDS encoder (48,292 mismatching cycles against the original).
 *
 * <p>Skipped when the LSP jar isn't built or iverilog is not installed.
 */
public class SignedTruncCompareTests {

	private static final String SIGNED_CMP = "package p;\n"
			+ "task SignedCmp {\n"
			+ "    in push u4 a;\n"
			+ "    out push bool neg; out push bool pos; out push bool far; out push bool same;\n"
			+ "    void loop() {\n"
			+ "        u4 x = a.read();\n"
			+ "        int<5> b = (int<5>) ((int<6>) x + (int<6>) x - 8);\n"            // 2x - 8
			+ "        neg.write(b < 0);\n"
			+ "        pos.write(b > 0);\n"
			+ "        int<8> r = (int<8>) ((int<10>) x - 20);\n"                     // x - 20
			+ "        far.write(r >= -10);\n"
			+ "        same.write(b == -6);\n"
			+ "    }\n"
			+ "}\n"
			+ "network SignedCmpTop {\n"
			+ "    properties { test: { terminate: \"mon.finished\" } }\n"
			+ "    dut = new SignedCmp();\n"
			+ "    drv = new task { out push u4 a; u2 i; void loop() { if (i < 3) { a.write(i == 0 ? 1 : i == 1 ? 4 "
			+ ": 12); i = (u2) (i + 1); } } };\n"
			+ "    mon = new task {\n"
			+ "        in push bool neg; in push bool pos; in push bool far; in push bool same;\n"
			+ "        bool finished; bool bad; u2 i;\n"
			+ "        void loop() {\n"
			+ "            bool n = neg.read(); bool p = pos.read(); bool f = far.read(); bool s = same.read();\n"
			+ "            if (!finished) {\n"
			+ "                // x = 1: b = -6, r = -19 | x = 4: b = 0, r = -16 | x = 12: b = 16 -> -16 in int<5>, "
			+ "r = -8\n"
			+ "                bool en = i != 1; bool ep = false; bool ef = i == 2; bool es = i == 0;\n"
			+ "                if (n != en || p != ep || f != ef || s != es) { bad = true; print(\"T209 wrong at "
			+ "\", i, \"\\n\"); }\n"
			+ "                if (i == 2) { print(\"T209 done bad=\", bad, \"\\n\"); assert(!bad); finished = "
			+ "true; }\n"
			+ "                i = (u2) (i + 1);\n"
			+ "            }\n"
			+ "        }\n"
			+ "    };\n"
			+ "    dut.reads(drv.a);\n"
			+ "    mon.reads(dut.neg, dut.pos, dut.far, dut.same);\n"
			+ "}\n";

	@Test
	public void narrowedSignedCompare_isSignedInVerilog() throws Exception {
		Path lspJar = requireLspJar();
		Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
		Path projectDir = Files.createTempDirectory("signed-trunc-");
		try {
			Path pkgDir = projectDir.resolve("src/p");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
							+ "<projectDescription><name>signed-trunc</name></projectDescription>\n");
			writeUtf8(pkgDir.resolve("SignedCmp.cg"), SIGNED_CMP);

			Path outputDir = projectDir.resolve("out");
			String log = runLsp(lspJar, projectDir, "generate", projectDir, outputDir);
			Path gen = outputDir.resolve("verilog-gen");
			Path tb;
			List<String> files;
			try (Stream<Path> walk = Files.walk(outputDir)) {
				tb = walk.filter(f -> "SignedCmpTop.tb.v".equals(f.getFileName().toString())).findFirst()
						.orElseThrow(() -> new AssertionError("no testbench: " + log));
			}
			try (Stream<Path> walk = Files.walk(gen)) {
				files = walk.filter(f -> f.toString().endsWith(".v")
						&& !"SignedCmpTop.v".equals(f.getFileName().toString()))
						.map(Path::toString).collect(Collectors.toList());
			}
			List<String> compile = new ArrayList<>(List.of("iverilog", "-g2012", "-s", "SignedCmpTop_tb", "-o",
					"t.vvp", tb.toString()));
			compile.addAll(files);
			try (Stream<Path> walk = Files.walk(gen)) {
				walk.filter(Files::isDirectory).forEach(d -> compile.add(2, "-I" + d));
			}
			String built = run(compile, outputDir);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			String sim = run(List.of("vvp", "-n", "t.vvp"), outputDir);
			assertFalse("TRAPS T209: a narrowed signed compare is unsigned in Verilog\n" + sim,
					sim.contains("T209 wrong"));
			assertTrue("the run must reach its end and check it\n" + sim, sim.contains("T209 done bad=0")
					&& sim.contains("[check]"));

			// and the readable form: re-signed only where signedness changes the result
			String dut = readGenerated(outputDir, "SignedCmp.v", log);
			assertTrue("an ordering compare of a narrowed signed value is re-signed\n" + dut, dut.contains("$signed("));
			assertFalse("a same-width == needs no $signed (T45 readability)\n" + dut,
					dut.matches("(?s).*\\$signed\\([A-Za-z_0-9]+\\[4 : 0\\]\\) == .*"));
		} finally {
			deleteRecursive(projectDir);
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

	private static String readGenerated(Path outputDir, String name, String log) throws IOException {
		try (Stream<Path> walk = Files.walk(outputDir)) {
			Path f = walk.filter(p -> p.getFileName().toString().equals(name)).findFirst()
					.orElseThrow(() -> new AssertionError(name + " not generated: " + log));
			return new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
		}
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

	private static String runLsp(Path lspJar, Path cwd, String command, Path entry, Path outputDir)
			throws IOException, InterruptedException {
		List<String> cmd = new ArrayList<>(List.of("java", "-jar", lspJar.toString(), command,
				entry.toAbsolutePath().toString()));
		if (outputDir != null) {
			cmd.addAll(List.of("--target", "verilog", "--output", outputDir.toAbsolutePath().toString()));
		}
		return run(cmd, cwd);
	}
}
