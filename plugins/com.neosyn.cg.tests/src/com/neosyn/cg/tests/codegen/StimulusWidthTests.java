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
import static com.neosyn.cg.tests.LspTestSupport.findWorkspaceRoot;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;

/**
 * A {@code test:} value wider than its INPUT port was cut to the port's low bits with
 * no word: {@code a: [0x1F]} on a u4 drove 0xF, so a typo became another, valid-looking stimulus.
 * Fixture tools/qa/repro/T336/Wide.cg: values that lose bits are warned, one warning each, at the
 * value's line (a scalar port, a signed port both ways, an array port element, a value inside a
 * frame); values that lose none (0xFF and -1 on an i8, -1 on a u8) are not. Generation still
 * succeeds: it is a warning (see EntityPropertiesChecker.WIDE_INPUT_VALUE_BLOCKING).
 */
public class StimulusWidthTests {

	private static final String WARNING = "does not fit in the ";

	@Test
	public void aStimulusWiderThanItsInputPortIsWarned() throws Exception {
		Path jar = requireLspJar();
		Path file = findWorkspaceRoot().resolve("tools/qa/repro/T336/Wide.cg");
		Assume.assumeTrue("fixture missing: " + file, Files.isRegularFile(file));
		Path project = Files.createTempDirectory("t336-");
		try {
			Files.createDirectories(project.resolve("src/t336"));
			writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>t336</name></projectDescription>\n");
			Files.copy(file, project.resolve("src/t336/Wide.cg"));
			String gen = run(List.of("java", "-jar", jar.toString(), "generate", project.toString(), "--target",
					"verilog", "--output", project.resolve("out").toString()), project);
			assertTrue("generate still builds (a warning)\n" + gen, gen.contains("Success!"));

			List<String> warnings = new ArrayList<>();
			for (String line : gen.split("\n")) {
				if (line.contains(WARNING)) {
					warnings.add(line.substring(line.indexOf("Wide.cg:")).trim());
				}
			}
			assertEquals("TRAPS T336: one warning per value that loses bits, none for the others\n" + gen,
					List.of("Wide.cg:21: test value 0x1F (31) does not fit in the 4-bit input port \"a\": the test"
							+ " would drive 0xF (15) (its low 4 bits). Fix the value, or widen the port",
							"Wide.cg:22: test value 0x100 (256) does not fit in the 8-bit input port \"b\": the test"
									+ " would drive 0 (its low 8 bits). Fix the value, or widen the port",
							"Wide.cg:22: test value -129 does not fit in the 8-bit input port \"b\": the test"
									+ " would drive 0x7F (127) (its low 8 bits). Fix the value, or widen the port",
							"Wide.cg:31: test value 4 does not fit in the 2-bit input port \"a_0\": the test"
									+ " would drive 0 (its low 2 bits). Fix the value, or widen the port",
							"Wide.cg:33: test value 0x12C (300) does not fit in the 8-bit input port \"f\": the test"
									+ " would drive 0x2C (44) (its low 8 bits). Fix the value, or widen the port"),
					warnings);
			assertTrue("the warnings are warnings\n" + gen, gen.contains("warning: Wide.cg:21: test value 0x1F"));
		} finally {
			deleteRecursive(project);
		}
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
