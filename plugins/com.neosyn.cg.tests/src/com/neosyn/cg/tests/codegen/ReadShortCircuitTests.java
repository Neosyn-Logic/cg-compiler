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
 * A read of a push or stream input in the right
 * operand of {@code &&} / {@code ||}, or in a branch of {@code ?:}, is not short-circuited -- it
 * happens on every pass and waits for a value, so {@code p.available() && p.read()} stalled the task
 * until p had one, on every backend, without a word. Fixture tools/qa/repro/T340/AvailRead.cg: the
 * three such reads are warned at their lines; the if form, a read as the LEFT operand and a read in
 * the condition of {@code ?:} are not.
 */
public class ReadShortCircuitTests {

	@Test
	public void aReadThatIsNotShortCircuitedIsWarned() throws Exception {
		Path jar = requireLspJar();
		Path file = findWorkspaceRoot().resolve("tools/qa/repro/T340/AvailRead.cg");
		Assume.assumeTrue("fixture missing: " + file, Files.isRegularFile(file));
		Path project = Files.createTempDirectory("t340-");
		try {
			Files.createDirectories(project.resolve("src/t340"));
			writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>t340</name></projectDescription>\n");
			Files.copy(file, project.resolve("src/t340/AvailRead.cg"));
			String gen = run(List.of("java", "-jar", jar.toString(), "generate", project.toString(), "--target",
					"verilog", "--output", project.resolve("out").toString()), project);
			assertTrue("generate still builds (a warning)\n" + gen, gen.contains("Success!"));

			List<String> warnings = new ArrayList<>();
			for (String line : gen.split("\n")) {
				if (line.contains("always happens")) {
					warnings.add(line.substring(line.indexOf("warning: ")).trim());
				}
			}
			String fix = " and waits for a value; to read only when one is there, write: if (";
			assertEquals("TRAPS T340: one warning per read that is not short-circuited, none for the others\n" + gen,
					List.of("warning: AvailRead.cg:13: The read of `a` always happens (it is not short-circuited by"
							+ " `&&`)" + fix + "a.available()) { t = a.read(); }",
							"warning: AvailRead.cg:14: The read of `b` always happens (it is not short-circuited by"
									+ " `||`)" + fix + "b.available()) { t = b.read(); }",
							"warning: AvailRead.cg:15: The read of `c` always happens (both branches of `?:` are"
									+ " evaluated)" + fix + "c.available()) { t = c.read(); }"),
					warnings);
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
