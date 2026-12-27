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
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * A sign extension of a ternary is printed ONCE around the ternary, not once per
 * branch. `(int<32>) (x * y)` on two int<16> stream inputs reads each operand through its skid
 * register (`x_valid ? internal_x : x`); with the extension pushed into both branches Yosys could
 * not see that the top bits are copies of the sign and kept a 32x32 multiplier (MulFixed on ECP5:
 * 4 MULT18X18D, 2 after the fix). The values are checked on all three back ends by
 * Bytecode/Iverilog/GhdlPassTests (bytecode_mulSextTernary); this class checks the Verilog SHAPE,
 * which is what the synthesis result depends on. Against the old jar: 4 per-branch sites, 0 around.
 */
public class MulSextTernaryTests {

	/** `c ? $signed({{16{...` = one extension per ternary branch (the old shape). */
	private static final Pattern PER_BRANCH = Pattern.compile("\\?\\s*\\$signed\\(\\{\\{16\\{");
	/** `$signed({{16{(c ? x[15] : y[15])}}, (c ? x : y)})` = one extension around the ternary. */
	private static final Pattern AROUND = Pattern.compile("\\$signed\\(\\{\\{16\\{\\(\\w+ \\? \\w+\\[15\\] : "
			+ "\\w+\\[15\\]\\)\\}\\}, \\(\\w+ \\? \\w+ : \\w+\\)\\}\\)");

	@Test
	public void signExtensionWrapsTheTernaryOnce() throws Exception {
		requireLspJar();
		Path fixture = findWorkspaceRoot()
				.resolve("plugins/com.neosyn.cg.tests/tests/com/neosyn/test/bytecode/MulSextTernaryTest.cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		Path project = Files.createTempDirectory("t210-");
		try {
			Files.createDirectories(project.resolve("src/com/neosyn/test/bytecode"));
			writeUtf8(project.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
							+ "<projectDescription><name>t210</name></projectDescription>\n");
			Files.copy(fixture, project.resolve("src/com/neosyn/test/bytecode/MulSextTernaryTest.cg"));
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Path v;
			try (Stream<Path> walk = Files.walk(out)) {
				v = walk.filter(p -> "MulSextQ.v".equals(p.getFileName().toString())).findFirst()
						.orElseThrow(() -> new AssertionError("MulSextQ.v not generated\n" + log));
			}
			String text = new String(Files.readAllBytes(v), StandardCharsets.UTF_8);
			assertEquals("T210: a sign extension pushed into each branch of a ternary\n" + text, 0,
					count(PER_BRANCH, text));
			assertTrue("T210: expected one sign extension around each operand's ternary\n" + text,
					count(AROUND, text) >= 2);
		} finally {
			deleteRecursive(project);
		}
	}

	private static int count(Pattern p, String text) {
		Matcher m = p.matcher(text);
		int n = 0;
		while (m.find()) {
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
