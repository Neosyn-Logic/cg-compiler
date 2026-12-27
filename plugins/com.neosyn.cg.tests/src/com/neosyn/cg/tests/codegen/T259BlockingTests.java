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
 * Errors that printed as WARNINGS while generate went on and said Success!
 * (an unconnected network output, an illegal clock crossing, an out-of-range enum value...).
 * Each now carries a code in BlockingIssueCodes; generate must refuse with the message. Measured
 * before the change: every one of these printed "warning:" and then "Success!".
 *
 * <p>Skipped when the LSP jar isn't built.
 */
public class T259BlockingTests {

	private static String generate(String source) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("t259-");
		try {
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>t259</name></projectDescription>\n");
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

	private static void assertRefused(String source, String expected) throws Exception {
		String log = generate(source);
		assertTrue("must be refused with: " + expected + "\n" + log, log.contains(expected));
		assertFalse("refused means nothing generated\n" + log, log.contains("Success!"));
	}

	@Test
	public void aCombinationalTaskWithSetup_isRefused() throws Exception {
		assertRefused("package p;\ntask T {\n\tproperties { type: \"combinational\" }\n\tin u8 a; out u8 o;\n"
				+ "\tvoid setup() { }\n\tvoid loop() { o.write(a.read()); }\n}\n",
				"A combinational task cannot have a 'setup' function");
	}

	@Test
	public void anIllegalClockCrossing_isRefused() throws Exception {
		assertRefused("package p;\ntask Pass { in u8 a; out u8 b; void loop() { b.write(a.read()); } }\n"
				+ "network T {\n\tproperties { clocks: [\"clka\", \"clkb\"] }\n\tin u8 x; out u8 y;\n"
				+ "\tt1 = new Pass({clocks: [\"clka\"]});\n\tt2 = new Pass({clocks: [\"clkb\"]});\n"
				+ "\tt1.reads(x);\n\tt2.reads(t1.b);\n\tthis.reads(t2.b);\n}\n",
				"Clock domain: illegal crossing");
	}

	@Test
	public void anUnconnectedNetworkOutput_isRefused() throws Exception {
		assertRefused("package p;\ntask Pass { in u8 a; out u8 b; void loop() { b.write(a.read()); } }\n"
				+ "network T {\n\tin u8 x; out u8 y, z;\n\tt = new Pass();\n\tt.reads(x);\n"
				+ "\tthis.reads(t.b);\n}\n",
				"unconnected output port 'z'");
	}

	@Test
	public void tooManyPortsGivenToWrites_isRefused() throws Exception {
		assertRefused("package p;\ntask Pass { in u8 a; out u8 b; void loop() { b.write(a.read()); } }\n"
				+ "network T {\n\tin u8 x; out u8 y, z;\n\tt = new Pass();\n\tt.reads(x);\n"
				+ "\tt.writes(y, z);\n}\n",
				"too many ports given to 't.writes'");
	}

	@Test
	public void aReadsLineWithNoFreeInput_isRefused() throws Exception {
		// The shape of the 11 deleted census lines -- a checker task with no input
		assertRefused("package p;\ntask Src { out u8 y; void loop() { y.write(1); } }\nnetwork T {\n\tout u8 o;\n"
				+ "\ts = new Src();\n\tchk = new task { out u8 z; void loop() { z.write(s.y.read()); } };\n"
				+ "\tchk.writes(o);\n\tchk.reads(s.y);\n}\n",
				"no more ports available, all input ports of 'chk' are already connected");
	}

	@Test
	public void anUnconnectedInputInADesign_isRefused() throws Exception {
		// A test network only warns about this: see UnconnectedInputValidationTest.
		assertRefused("package p;\ntask Child { in u8 a; out u8 y; void loop() { y.write(a.read()); } }\n"
				+ "network T {\n\tout u8 o;\n\tc = new Child();\n\tc.writes(o);\n}\n",
				"input port 'a' of 'c' is not connected; the generated HDL ties it to 0");
	}

	@Test
	public void anEnumLiteralOutOfRange_isRefused() throws Exception {
		assertRefused("package p;\ntask T {\n\tenum E : u2 { A = 0, B = 7 }\n\tin u8 a; out u8 o;\n"
				+ "\tvoid loop() { o.write(a.read()); }\n}\n",
				"is out of range for the underlying type");
	}

	@Test
	public void aDuplicateEnumValue_isRefused() throws Exception {
		assertRefused("package p;\ntask T {\n\tenum E { A = 1, B = 1 }\n\tin u8 a; out u8 o;\n"
				+ "\tvoid loop() { o.write(a.read()); }\n}\n",
				"duplicates the effective value 1");
	}

	@Test
	public void aRecursiveStruct_isRefused() throws Exception {
		assertRefused("package p;\nstruct S { u8 a; S b; }\ntask T {\n\tin u8 a; out u8 o;\n"
				+ "\tvoid loop() { o.write(a.read()); }\n}\n",
				"Recursive struct definition");
	}

	// `=` on a PUSH output sends no value -> refused; on a BARE output it
	// is the write (BareAssignTest.cg checks the values on the three backends).
	@Test
	public void aPushPortAssignedWithEquals_isRefused() throws Exception {
		assertRefused("package p;\ntask T {\n\tin u8 a; out push bool o;\n\tvoid loop() { o = a.read() == 1; }\n"
				+ "}\n",
				"on a push/stream/confirm port `=` sends no value");
	}

	@Test
	public void aBarePortAssignedWithEquals_generates() throws Exception {
		String log = generate(
				"package p;\ntask T {\n\tin u8 a; out bool o;\n\tvoid loop() { o = a.read() == 1; }\n}\n");
		assertTrue("`o = v;` on a bare output must generate\n" + log, log.contains("Success!"));
		assertFalse("...without a port warning\n" + log, log.contains("Port error"));
	}
}
