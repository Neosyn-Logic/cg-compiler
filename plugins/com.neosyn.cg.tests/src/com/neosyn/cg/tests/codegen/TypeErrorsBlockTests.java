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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/**
 * TRAPS T197 + T250, decision 11-10: type errors block, and "a wider VALUE needs a cast".
 * {@code bool == u2} warned, then the Verilog compared 1 bit with 2 behind "Success!";
 * {@code u8 t = w} with a u16 {@code w} truncated with no message at all. Arithmetic widens in
 * C⏚ ({@code u8 + 1} is u9) and wraps at the target width, as in hardware, so a counter
 * ({@code c = c + 1}) must stay legal with no message. A compile-time constant counts at its
 * value's width ({@code round = Nr} with {@code const int Nr = 10}: AES, found by the census).
 *
 * <p>Skipped when the LSP jar isn't built.
 */
public class TypeErrorsBlockTests {

	private static String task(String body) {
		return "package com.neosyn.test.types;\n"
				+ "task T {\n"
				+ "    push { in u8 a; in bool f; in u2 s; out u8 o; out bool q; }\n"
				+ "    const int N = 10;\n"
				+ "    u8 c = 0; u16 w = 0; u4 r = 0;\n"
				+ "    void loop() {\n"
				+ "        c = a.read(); w = w + 1;\n"
				+ "        " + body + "\n"
				+ "    }\n"
				+ "}\n";
	}

	private static String generate(String body) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("type-errors-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/types");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>type-errors</name></projectDescription>\n");
			writeUtf8(pkgDir.resolve("T.cg"), task(body));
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

	private static void assertRefused(String body, String... expected) throws Exception {
		String log = generate(body);
		for (String e : expected) {
			assertTrue("T197: `" + body + "` must be refused with: " + e + "\n" + log, log.contains(e));
		}
		assertTrue("T197: the message must carry the line\n" + log, log.contains("T.cg:8:"));
		assertFalse("T197: generate must not report success for `" + body + "`\n" + log,
				log.contains("Success!"));
	}

	private static void assertBuilds(String body) throws Exception {
		String log = generate(body);
		assertFalse("`" + body + "` is legal and must draw no type message\n" + log,
				log.contains("does not fit") || log.contains("Type mismatch") || log.contains("is undefined"));
		assertTrue("`" + body + "` must generate\n" + log, log.contains("Success!"));
	}

	@Test
	public void boolComparedWithANumber_isRefused() throws Exception {
		assertRefused("q.write(f.read() == s.read());", "The operator == is undefined for the argument types bool and u2",
				"compare a bool with a bool");
	}

	@Test
	public void widerVariableIntoAPort_isRefused() throws Exception {
		assertRefused("o.write(w);", "A u16 value does not fit in u8: 8 bits would be lost", "`(u8) w`");
	}

	@Test
	public void widerVariableIntoALocal_isRefused() throws Exception {
		// T250: this truncated with no message at all
		assertRefused("u8 t = w; o.write(t);", "A u16 value does not fit in u8");
	}

	@Test
	public void widerVariableAssigned_isRefused() throws Exception {
		assertRefused("c = w; o.write(c);", "A u16 value does not fit in u8");
	}

	@Test
	public void counterAndArithmetic_wrapWithoutAMessage() throws Exception {
		assertBuilds("c = c + 1; o.write(c + 1);");
	}

	@Test
	public void explicitCast_builds() throws Exception {
		assertBuilds("o.write((u8) w);");
	}

	@Test
	public void constantThatFits_builds() throws Exception {
		assertBuilds("r = N; o.write(c);");
	}
}
