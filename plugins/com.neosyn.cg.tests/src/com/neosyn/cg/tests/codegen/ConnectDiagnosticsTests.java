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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/**
 * Pins the text and the line of the connect diagnostics that no other test reads: a framed input fed by an
 * unframed output, and a struct port wired with a single port, by position or by name, or with another struct.
 * The wording is read by customers' tools and LLMs, so a refactor of the connectors must not change it. Skipped
 * when the LSP jar isn't built.
 */
public class ConnectDiagnosticsTests {

	private static final String STRUCTS = "struct Pair { u8 lo; u8 hi; }\n" + "struct Trio { u8 a; u8 b; u8 c; }\n";

	private static String generate(String source) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("connect-diagnostics-");
		try {
			writeUtf8(projectDir.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>connect-diagnostics</name></projectDescription>\n");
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

	private static void assertRefused(String source, int line, String expected) throws Exception {
		String log = generate(source);
		assertTrue("must be refused with: " + expected + "\n" + log, log.contains(expected));
		assertTrue("the message must carry the line of the bad connect\n" + log, log.contains("T.cg:" + line + ":"));
		assertFalse("refused means nothing generated\n" + log, log.contains("Success!"));
	}

	@Test
	public void framedInputFedByAnUnframedOutput_isRefused() throws Exception {
		String source = "task P { out push u8 v; void loop() { v.write(1); } }\n"
				+ "task C { in framed u8 a; out push u8 y; void loop() { y.write(a.read()); } }\n"
				+ "network N {\n"
				+ "    out push u8 o;\n"
				+ "    p = new P(); c = new C();\n"
				+ "    c.reads(p.v);\n"
				+ "    this.o.reads(c.y);\n"
				+ "}\n";
		assertRefused(source, 6, "Port mismatch: 'a' is framed but 'p.v' is not: a framed input needs"
				+ " a framed output, which writes the frame boundary (`write(v, last)`)");
	}

	@Test
	public void singlePortAtStructPortPosition_isRefused() throws Exception {
		String source = STRUCTS
				+ "task S { out push u8 v; void loop() { v.write(1); } }\n"
				+ "task D { in Pair d; out push u8 y; void loop() { Pair p = d.read(); y.write(p.lo); } }\n"
				+ "network N {\n"
				+ "    out push u8 o;\n"
				+ "    s = new S(); dut = new D();\n"
				+ "    dut.reads(s.v);\n"
				+ "    this.o.reads(dut.y);\n"
				+ "}\n";
		assertRefused(source, 8, "Connectivity: argument 1 of 'dut.reads' is a single port, but at that position"
				+ " 'dut' has the struct port `d`: pass a struct port of the same type, or connect by name");
	}

	@Test
	public void singlePortGivenToNamedStructPort_isRefused() throws Exception {
		String source = STRUCTS
				+ "task S { out push u8 v; void loop() { v.write(1); } }\n"
				+ "task D { in Pair d; out push u8 y; void loop() { Pair p = d.read(); y.write(p.lo); } }\n"
				+ "network N {\n"
				+ "    out push u8 o;\n"
				+ "    s = new S(); dut = new D();\n"
				+ "    dut.d.reads(s.v);\n"
				+ "    this.o.reads(dut.y);\n"
				+ "}\n";
		assertRefused(source, 8, "Connectivity: `dut.d` is a struct or array port, but `v` is a single port:"
				+ " pass a port of the same struct/array type");
	}

	@Test
	public void structOfOtherShapeGivenToStructPort_isRefused() throws Exception {
		String source = STRUCTS
				+ "task S { out Pair v; void loop() { Pair p; p.lo = 1; p.hi = 2; v.write(p); } }\n"
				+ "task D { in Trio d; out push u8 y; void loop() { Trio p = d.read(); y.write(p.a); } }\n"
				+ "network N {\n"
				+ "    out push u8 o;\n"
				+ "    s = new S(); dut = new D();\n"
				+ "    dut.d.reads(s.v);\n"
				+ "    this.o.reads(dut.y);\n"
				+ "}\n";
		assertRefused(source, 8, "Connectivity: argument 1 of 'dut.reads' is `v`, a port of 2 fields, but the port of"
				+ " 'dut' at that position (`d$a`) is not its field `lo`: pass a port of the same struct/array"
				+ " type there, or connect by name");
	}
}
