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
 * Redesign #6 (decision 11-10): what a NAMED connection (`dut.x.reads(src.y)`) refuses, each a
 * blocking error on the connect line. The behaviour itself is NamedWiringTest.cg in the three
 * PassTests. Skipped when the LSP jar isn't built.
 */
public class NamedWiringRefusalTests {

	private static String network(String connects) {
		return "task D {\n"
				+ "    in push u8 a;\n"
				+ "    in push u8 b;\n"
				+ "    out push u8 y;\n"
				+ "    void loop() { y.write((u8) (a.read() + b.read())); }\n"
				+ "}\n"
				+ "task S { out push u8 v; void loop() { v.write(1); } }\n"
				+ "network N {\n"
				+ "    out push u8 o;\n"
				+ "    s1 = new S(); s2 = new S(); dut = new D();\n"
				+ connects
				+ "}\n";
	}

	private static String generate(String source) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("named-wiring-refusal-");
		try {
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>named-wiring-refusal</name></projectDescription>\n");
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

	private static void assertRefused(String connects, int line, String expected) throws Exception {
		String log = generate(network(connects));
		assertTrue("must be refused with: " + expected + "\n" + log, log.contains(expected));
		assertTrue("the message must carry the line of the bad connect\n" + log, log.contains("T.cg:" + line + ":"));
		assertFalse("refused means nothing generated\n" + log, log.contains("Success!"));
	}

	@Test
	public void aPortTheInstanceDoesNotHave_isRefusedWithTheList() throws Exception {
		assertRefused("    dut.c.reads(s1.v);\n    dut.a.reads(s2.v);\n    this.o.reads(dut.y);\n", 11,
				"'dut' has no input port `c`; its input ports: a, b");
	}

	@Test
	public void aPortWiredTwice_isRefused() throws Exception {
		assertRefused("    dut.a.reads(s1.v);\n    dut.a.reads(s2.v);\n    this.o.reads(dut.y);\n", 12,
				"dut.a is already connected");
	}

	@Test
	public void twoSourcesForOneNamedPort_isRefused() throws Exception {
		assertRefused("    dut.a.reads(s1.v, s2.v);\n    this.o.reads(dut.y);\n", 11,
				"a named connection wires ONE port");
	}

	@Test
	public void namedAndPositional_generate() throws Exception {
		String log = generate(network("    dut.b.reads(s1.v);\n    dut.reads(s2.v);\n    this.o.reads(dut.y);\n"));
		assertTrue("named + positional must generate\n" + log, log.contains("Success!"));
	}
}
