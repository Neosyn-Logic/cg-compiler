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
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;

/**
 * A positional `.reads(...)` with a struct- or array-typed port shifted every
 * later argument by one field. `q.reads(s.d, s.y)` with `in push Ty.D d; in push u8 y;` gave
 * `.d$chk(s_y), .d$len(8'b0), .y(8'b0)` in the generated HDL -- with "Success!" and no message on
 * 3.5.2. One argument now fills its whole port, leaf to leaf, and an argument that does not line
 * up with the port at its position is refused. Skipped when the LSP jar isn't built.
 */
public class StructPortPositionalWiringTests {

	private static final String TASKS = "bundle Ty { struct D { u8 len; u8 chk; } }\n"
			+ "task Src { out push Ty.D d; out push u8 w[2]; out push u8 y;\n"
			+ "  void loop() { Ty.D a; a.len = 3; a.chk = 1; d.write(a); w[0].write(2); w[1].write(4); y.write(5); "
			+ "} }\n"
			+ "task Q { in push Ty.D d; in push u8 y; out push u8 z;\n"
			+ "  void loop() { Ty.D v = d.read(); z.write((u8) (v.len + v.chk + y.read())); } }\n"
			+ "task R { in push u8 w[2]; in push u8 y; out push u8 z;\n"
			+ "  void loop() { u8 a = w[0].read(); u8 b = w[1].read(); z.write((u8) (a + b + y.read())); } }\n";

	private static String network(String body) {
		return TASKS + "network N {\n  out push u8 o;\n  s = new Src();\n" + body + "}\n";
	}

	/** Generates Verilog; returns the CLI log followed by the text of N.v (empty when none). */
	private static String[] generate(String source) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("struct-port-positional-");
		try {
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>struct-port-positional</name></projectDescription>\n");
			writeUtf8(projectDir.resolve("T.cg"), source);
			Path out = projectDir.resolve("out");
			ProcessBuilder pb = new ProcessBuilder("java", "-jar", lspJar.toString(), "generate",
					projectDir.toAbsolutePath().toString(), "--target", "verilog", "--output",
					out.toAbsolutePath().toString());
			pb.environment().put("NEOSYN_CG_DEV", "1");
			pb.redirectErrorStream(true);
			Process p = pb.start();
			if (!p.waitFor(120, TimeUnit.SECONDS)) {
				p.destroyForcibly();
				fail("LSP generate timed out after 120s");
			}
			String log = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			String v = "";
			if (Files.isDirectory(out)) {
				try (Stream<Path> files = Files.walk(out)) {
					List<Path> netFiles = files.filter(f -> "N.v".equals(f.getFileName().toString()))
							.collect(Collectors.toList());
					for (Path f : netFiles) {
						v = Files.readString(f);
					}
				}
			}
			return new String[] { log, v.replaceAll("\\s+", "") };
		} finally {
			deleteRecursive(projectDir);
		}
	}

	@Test
	public void aStructArgument_fillsItsWholePort_andTheNextArgumentTheNextPort() throws Exception {
		String[] r = generate(network("  q = new Q();\n  q.reads(s.d, s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("must generate\n" + r[0], r[0].contains("Success!"));
		assertTrue("d$len from s.d$len\n" + r[1], r[1].contains(".d$len(s_d$len)"));
		assertTrue("d$chk from s.d$chk\n" + r[1], r[1].contains(".d$chk(s_d$chk)"));
		assertTrue("y from s.y, not tied to 0\n" + r[1], r[1].contains(".y(s_y)"));
		assertFalse("nothing tied to 0\n" + r[1], r[1].contains("8'b0)"));
	}

	@Test
	public void anArrayArgument_fillsItsWholePort_andTheNextArgumentTheNextPort() throws Exception {
		String[] r = generate(network("  q = new R();\n  q.reads(s.w, s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("must generate\n" + r[0], r[0].contains("Success!"));
		assertTrue(".w_0(s_w_0)\n" + r[1], r[1].contains(".w_0(s_w_0)"));
		assertTrue(".w_1(s_w_1)\n" + r[1], r[1].contains(".w_1(s_w_1)"));
		assertTrue(".y(s_y)\n" + r[1], r[1].contains(".y(s_y)"));
	}

	@Test
	public void aScalarAtTheStructsPosition_isRefused() throws Exception {
		String[] r = generate(network("  q = new Q();\n  q.reads(s.y, s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("refused, naming the struct port\n" + r[0],
				r[0].contains("argument 1 of 'q.reads' is a single port") && r[0].contains("the struct port `d`"));
		assertFalse(r[0], r[0].contains("Success!"));
	}

	@Test
	public void aStructAtAScalarsPosition_isRefused() throws Exception {
		String[] r = generate(network("  q = new R();\n  q.reads(s.d, s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("refused: a struct does not line up with an array port\n" + r[0],
				r[0].contains("argument 1 of 'q.reads' is `d`, a port of 2 fields"));
		assertFalse(r[0], r[0].contains("Success!"));
	}

	// Named wiring of a struct or array port (`q.d.reads(s.d)`) -- refused before, since
	// the connector saw only the flattened names d$len, d$chk

	@Test
	public void aNamedStructPort_isConnectedFieldByField() throws Exception {
		String[] r = generate(network("  q = new Q();\n  q.y.reads(s.y);\n  q.d.reads(s.d);\n  this.o.reads(q.z);\n"));
		assertTrue("must generate\n" + r[0], r[0].contains("Success!"));
		assertTrue("d$len from s.d$len\n" + r[1], r[1].contains(".d$len(s_d$len)"));
		assertTrue("d$chk from s.d$chk\n" + r[1], r[1].contains(".d$chk(s_d$chk)"));
		assertTrue(".y(s_y)\n" + r[1], r[1].contains(".y(s_y)"));
		assertFalse("nothing tied to 0\n" + r[1], r[1].contains("8'b0)"));
	}

	@Test
	public void aNamedArrayPort_isConnectedElementByElement() throws Exception {
		String[] r = generate(network("  q = new R();\n  q.w.reads(s.w);\n  q.y.reads(s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("must generate\n" + r[0], r[0].contains("Success!"));
		assertTrue(".w_0(s_w_0)\n" + r[1], r[1].contains(".w_0(s_w_0)"));
		assertTrue(".w_1(s_w_1)\n" + r[1], r[1].contains(".w_1(s_w_1)"));
		assertTrue(".y(s_y)\n" + r[1], r[1].contains(".y(s_y)"));
	}

	@Test
	public void aSinglePortGivenToANamedStructPort_isRefused() throws Exception {
		String[] r = generate(network("  q = new Q();\n  q.d.reads(s.y);\n  q.y.reads(s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("refused, naming both\n" + r[0],
				r[0].contains("`q.d` is a struct or array port, but `y` is a single port"));
		assertFalse(r[0], r[0].contains("Success!"));
	}

	@Test
	public void anUnknownName_listsThePortsAsDeclared() throws Exception {
		String[] r = generate(network("  q = new Q();\n  q.e.reads(s.d);\n  q.y.reads(s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("lists d, not d$len\n" + r[0], r[0].contains("'q' has no input port `e`; its input ports: d, y"));
		assertFalse(r[0], r[0].contains("Success!"));
	}

	// A struct or array input left unconnected was skipped by the connectivity check
	// (it has no single IR port), so a design generated with it tied to 0 and said Success

	@Test
	public void anUnconnectedStructInput_blocksADesign_namedAsDeclared() throws Exception {
		String[] r = generate(network("  q = new Q();\n  q.y.reads(s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("blocks, naming d\n" + r[0], r[0].contains("input port 'd' of 'q' is not connected"));
		assertFalse(r[0], r[0].contains("Success!"));
	}

	@Test
	public void anUnconnectedArrayInput_blocksADesign_namedAsDeclared() throws Exception {
		String[] r = generate(network("  q = new R();\n  q.y.reads(s.y);\n  this.o.reads(q.z);\n"));
		assertTrue("blocks, naming w\n" + r[0], r[0].contains("input port 'w' of 'q' is not connected"));
		assertFalse(r[0], r[0].contains("Success!"));
	}
}
