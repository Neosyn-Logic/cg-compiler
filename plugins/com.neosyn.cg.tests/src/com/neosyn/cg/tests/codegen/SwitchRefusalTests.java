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
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/**
 * Redesign #4 (decision 11-10): what `switch` refuses, each a blocking error on its own line. The
 * selector is copied into every case's condition, so a port read or a call there would run once
 * per case; a `break` inside a nested block of a case would, once the switch is an if/else tree,
 * break the enclosing loop instead. The behaviour itself is SwitchTest.cg in the three PassTests.
 *
 * <p>Skipped when the LSP jar isn't built.
 */
public class SwitchRefusalTests {

	private static String task(String body) {
		return "task T {\n"
				+ "    push { in u8 a; out u8 o; }\n"
				+ "    u2 s = 0;\n"
				+ "    void loop() {\n"
				+ "        " + body + "\n"
				+ "    }\n"
				+ "}\n";
	}

	private static String generate(String source) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("switch-refusal-");
		try {
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>switch-refusal</name></projectDescription>\n");
			writeUtf8(projectDir.resolve("T.cg"), source);
			ProcessBuilder pb = new ProcessBuilder("java", "-jar", lspJar.toString(), "generate",
					projectDir.toAbsolutePath().toString(), "--target", "verilog", "--output",
					projectDir.resolve("out").toAbsolutePath().toString());
			pb.environment().put("NEOSYN_CG_DEV", "1");
			pb.redirectErrorStream(true);
			Process p = pb.start();
			if (!p.waitFor(120, TimeUnit.SECONDS)) {
				p.destroyForcibly();
				fail("LSP generate timed out after 120s");
			}
			return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		} finally {
			deleteRecursive(projectDir);
		}
	}

	private static void assertRefused(String body, String expected) throws Exception {
		String log = generate(task(body));
		assertTrue("`" + body + "` must be refused with: " + expected + "\n" + log, log.contains(expected));
		assertTrue("the message must carry the line\n" + log, log.contains("T.cg:5:"));
		assertFalse("refused means nothing generated\n" + log, log.contains("Success!"));
	}

	@Test
	public void aPortReadAsSelector_isRefused() throws Exception {
		assertRefused("switch (a.read()) { case 0: o.write(1); default: o.write(2); }",
				"`switch` takes a variable");
	}

	@Test
	public void aBreakInsideANestedBlockOfACase_isRefused() throws Exception {
		assertRefused("u8 v = a.read(); switch (s) { case 0: if (v == 0) { break; } o.write(v); "
				+ "default: o.write(2); }", "only as the LAST statement of its case");
	}

	@Test
	public void aSwitchWithNoCase_isRefused() throws Exception {
		assertRefused("u8 v = a.read(); switch (s) { default: o.write(v); }", "needs at least one `case`");
	}

	@Test
	public void aSwitchOnALocal_generates() throws Exception {
		String log = generate(task("u8 v = a.read(); switch (s) { case 0, 1: o.write(v); "
				+ "case 2: { o.write(1); break; } default: o.write(2); } s = (u2) (s + 1);"));
		assertTrue("a plain switch must generate\n" + log, log.contains("Success!"));
	}
}
