/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;
import static com.neosyn.cg.tests.LspTestSupport.findWorkspaceRoot;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.Assume;
import org.junit.Test;

/**
 * TRAPS T228: the simulator's std.fifo.SynchronousFIFO model stopped accepting at size - 2 and
 * only wrapped correctly for a power-of-two size, so a FIFO of size 1, 2 or 3 hung the simulation
 * ("timed out after 10000000 cycles") while the generated HDL, which holds exactly `size` values,
 * ran. Fixture tools/qa/repro/T228/SmallFifo.cg (size 2), run here with size 1, 2 and 3. The
 * model's own capacity is unit-tested in com.neosyn.ide.libraries.tests (SynchronousFIFOTest).
 */
public class SmallFifoTests {

	@Test
	public void size1() throws Exception {
		simulate(1);
	}

	@Test
	public void size2() throws Exception {
		simulate(2);
	}

	@Test
	public void size3() throws Exception {
		simulate(3);
	}

	private static void simulate(int size) throws Exception {
		requireLspJar();
		Path fixture = findWorkspaceRoot().resolve("tools/qa/repro/T228/SmallFifo.cg");
		Assume.assumeTrue("fixture missing: " + fixture, Files.isRegularFile(fixture));
		String source = new String(Files.readAllBytes(fixture), StandardCharsets.UTF_8);
		assertTrue("fixture shape changed", source.contains("{size: 2, width: 8}"));
		Path project = Files.createTempDirectory("t228-");
		try {
			Files.createDirectories(project.resolve("src/t228"));
			writeUtf8(project.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>t228</name></projectDescription>\n");
			Path file = project.resolve("src/t228/SmallFifo.cg");
			writeUtf8(file, source.replace("{size: 2, width: 8}", "{size: " + size + ", width: 8}"));
			ProcessBuilder pb = new ProcessBuilder(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					file.toString()));
			pb.environment().put("NEOSYN_CG_DEV", "1");
			pb.directory(project.toFile());
			pb.redirectErrorStream(true);
			pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
			Process p = pb.start();
			if (!p.waitFor(120, TimeUnit.SECONDS)) {
				p.destroyForcibly();
				fail("timed out");
			}
			String sim = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			// 21 values in order: a hung FIFO times out, a reordering one fails an assert
			assertTrue("TRAPS T228: a FIFO of size " + size + " must pass the simulator\n" + sim,
					sim.contains("Checks executed: 21") && !sim.contains("Assertion failed"));
		} finally {
			deleteRecursive(project);
		}
	}

}
