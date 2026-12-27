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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** Escapes in char literals ({@code '\t'}, {@code '\x41'}, {@code '\101'}) read as the codes C gives them. */
public class CharEscapeSimTests {

	private static final String SOURCE = "package chars;\n"
			+ "\n"
			+ "network CharEscapes {\n"
			+ "\tproperties { test: { terminate: \"chk.finished\" } }\n"
			+ "\n"
			+ "\tchk = new task {\n"
			+ "\t\tbool finished;\n"
			+ "\t\tvoid loop() {\n"
			+ "\t\t\tu8 tab = '\\t';\n"
			+ "\t\t\tu8 nl = '\\n';\n"
			+ "\t\t\tu8 cr = '\\r';\n"
			+ "\t\t\tu8 plain = 'a';\n"
			+ "\t\t\tu8 hex = '\\x41';\n"
			+ "\t\t\tu8 oct = '\\101';\n"
			+ "\t\t\tu8 bs = '\\\\';\n"
			+ "\t\t\tu8 quote = '\\'';\n"
			+ "\t\t\tassert(tab == 9);\n"
			+ "\t\t\tassert(nl == 10);\n"
			+ "\t\t\tassert(cr == 13);\n"
			+ "\t\t\tassert(plain == 97);\n"
			+ "\t\t\tassert(hex == 65);\n"
			+ "\t\t\tassert(oct == 65);\n"
			+ "\t\t\tassert(bs == 92);\n"
			+ "\t\t\tassert(quote == 39);\n"
			+ "\t\t\tfinished = true;\n"
			+ "\t\t}\n"
			+ "\t};\n"
			+ "}"
			+ "\n";

	@Test
	public void charEscapesHaveTheirCodes() throws Exception {
		Path project = Files.createTempDirectory("char-escapes-");
		try {
			Path file = project.resolve("CharEscapes.cg");
			writeUtf8(file, SOURCE);
			ProcessBuilder pb = new ProcessBuilder(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					file.toString()));
			pb.environment().put("NEOSYN_CG_DEV", "1");
			pb.directory(project.toFile());
			pb.redirectErrorStream(true);
			pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
			Process process = pb.start();
			if (!process.waitFor(120, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				fail("simulate timed out");
			}
			String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

			// Eight asserts, one per escape: a run that checked nothing must not pass.
			assertTrue("every escape must be checked\n" + output, output.contains("Checks executed: 8"));
		} finally {
			deleteRecursive(project);
		}
	}
}
