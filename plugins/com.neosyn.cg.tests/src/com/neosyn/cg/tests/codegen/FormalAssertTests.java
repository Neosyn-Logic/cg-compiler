/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests.codegen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * Plane #253 (decision 11-26, small step): each C⏚ `assert` in the generated Verilog is ALSO an
 * immediate `assert (cond);` inside `` `ifdef FORMAL ``, for SymbiYosys. This class pins the SHAPE
 * that tools/qa/run_formal_gate.sh relies on and that keeps the default output unchanged:
 * <ul>
 * <li>one FORMAL block per assert, right after the simulation check's `// synthesis translate_on`,
 * inside the same clocked block, so it is checked exactly when the simulation check is;</li>
 * <li>its condition is the SAME text as the simulation check's `if ((cond) !== 1'b1)`;</li>
 * <li>the block is exactly `ifdef FORMAL / assert (...); / endif -- remove it and nothing about
 * the file differs for a reader that does not define FORMAL (simulation, synthesis);</li>
 * <li>a task with no assert gets no FORMAL block (control).</li>
 * </ul>
 * Census 2026-12-05 over cg-ip-cores (before/after jars differing in VerilogIrPrinter only): 280
 * .v files differ, every hunk is these three added lines (1376 asserts, each matching its sim check),
 * 0 .vhd files differ. The regress rows `vgen:#253` check the same from the CLI.
 */
public class FormalAssertTests {

	private static final String PROBE = String.join("\n",
			"package probe;",
			"",
			"network Test_Formal {",
			"	properties { test: { terminate: \"checker.finished\" } }",
			"	source = new task {",
			"		out push u8 v; u8 k = 0;",
			"		void loop() { if (k < 10) { v.write(k); k = (u8) (k + 1); } }",
			"	};",
			"	checker = new task {",
			"		in push u8 v; bool finished; u8 n = 0;",
			"		void loop() {",
			"			u8 x = v.read();",
			"			assert(x == n);",
			"			assert(x < 10);",
			"			n = (u8) (n + 1);",
			"			if (n == 10) { finished = true; }",
			"		}",
			"	};",
			"	checker.reads(source.v);",
			"}",
			"");

	/** `ifdef FORMAL, then exactly one immediate assert, then `endif -- each on its own line. */
	private static final Pattern FORMAL_BLOCK = Pattern.compile(
			"\\n([ \\t]*)// synthesis translate_on\\n[ \\t]*`ifdef FORMAL\\n[ \\t]*assert \\((.*)\\);\\n[ \\t]*`endif\\n");
	/** The simulation check the FORMAL block repeats. */
	private static final Pattern SIM_CHECK = Pattern.compile("if \\(\\((.*)\\) !== 1'b1\\) begin\\n");

	@Test
	public void eachAssertIsAlsoAFormalAssertWithTheSameCondition() throws Exception {
		Path jar = requireLspJar();
		Path project = Files.createTempDirectory("f253-");
		try {
			Files.createDirectories(project.resolve("src/probe"));
			writeUtf8(project.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>f253</name></projectDescription>\n");
			writeUtf8(project.resolve("src/probe/Formal.cg"), PROBE);
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", jar.toString(), "generate", project.toString(), "--target",
					"verilog", "--output", out.toString()), project);
			assertTrue("generate did not succeed\n" + log, log.contains("Success!"));
			String checker = read(find(out, "Test_Formal_checker.v", log));
			String source = read(find(out, "Test_Formal_source.v", log));

			// Two C⏚ asserts -> two simulation checks -> two FORMAL blocks, nowhere else.
			assertEquals("simulation checks in the checker\n" + checker, 2, count(SIM_CHECK, checker));
			assertEquals("`ifdef FORMAL lines in the checker\n" + checker, 2, count("`ifdef FORMAL", checker));
			assertEquals("FORMAL blocks of the expected shape in the checker\n" + checker, 2,
					count(FORMAL_BLOCK, checker));

			// Each block repeats the condition of the simulation check just above it, in the same
			// clocked block (after the `always`, before the module ends).
			int always = checker.indexOf("always @(");
			assertTrue("no clocked block in the checker\n" + checker, always >= 0);
			Matcher m = FORMAL_BLOCK.matcher(checker);
			while (m.find()) {
				String before = checker.substring(0, m.start());
				Matcher sim = SIM_CHECK.matcher(before);
				String simCond = null;
				while (sim.find()) {
					simCond = sim.group(1);
				}
				assertEquals("the FORMAL assert's condition differs from its simulation check\n" + checker,
						simCond, m.group(2));
				assertTrue("the FORMAL assert is outside the clocked block\n" + checker, m.start() > always);
				assertTrue("the FORMAL assert is outside the module\n" + checker,
						checker.indexOf("endmodule", m.end()) > 0);
			}
			assertTrue("expected the checker's x == n assert\n" + checker, checker.contains("assert ((v == n));"));

			// Without FORMAL the file reads as before: drop the three lines and no `assert` is left.
			String stripped = checker.replaceAll("[ \\t]*`ifdef FORMAL\\n[ \\t]*assert \\(.*\\);\\n[ \\t]*`endif\\n", "");
			assertFalse("an assert outside an `ifdef FORMAL block\n" + checker,
					Pattern.compile("^\\s*assert\\b", Pattern.MULTILINE).matcher(stripped).find());
			assertFalse("a `endif or `ifdef left over\n" + stripped,
					stripped.contains("`ifdef") || stripped.contains("`endif"));

			// Control: the source task has no assert, so no FORMAL block.
			assertEquals("a task with no assert has a FORMAL block\n" + source, 0, count("`ifdef FORMAL", source));
		} finally {
			deleteRecursive(project);
		}
	}

	private static Path find(Path out, String name, String log) throws IOException {
		try (Stream<Path> walk = Files.walk(out)) {
			return walk.filter(p -> p.getFileName().toString().equals(name)).findFirst()
					.orElseThrow(() -> new AssertionError(name + " not generated\n" + log));
		}
	}

	private static String read(Path p) throws IOException {
		return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
	}

	private static int count(Pattern p, String text) {
		Matcher m = p.matcher(text);
		int n = 0;
		while (m.find()) {
			n++;
		}
		return n;
	}

	private static int count(String needle, String text) {
		int n = 0;
		for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
			n++;
		}
		return n;
	}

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
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}
}
