/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests.codegen;

import static com.neosyn.core.ICoreConstants.FOLDER_CLASSES;
import static com.neosyn.core.ICoreConstants.FOLDER_SIM;
import static com.neosyn.neosynide.NeosynIdeModule.JAVA;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

import org.eclipse.xtext.testing.InjectWith;
import org.junit.Test;

import com.google.inject.Inject;
import com.google.inject.name.Named;
import com.neosyn.cg.tests.AbstractCxTest;
import com.neosyn.cg.tests.CustomCgInjectorProvider;
import com.neosyn.core.ICodeGenerator;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;

/**
 * Pins the report a timed-out Fast Sim run prints about {@code push} values nobody read. It is
 * fed by {@code CommitCompiler.countPushDiscard} (counts a value overwritten while still unread)
 * and {@code CommitCompiler.markPushUnread} (flags a freshly presented value as unread), so a
 * change to either shows up as a different count, a missing port or no report at all.
 */
@InjectWith(CustomCgInjectorProvider.class)
public class PushStarvationReportTest extends AbstractCxTest {

	private static final int MAX_CYCLES = 1000;

	/** The report: ranked by staleness (never read first), counts exact for the 1000-cycle run. */
	private static final String REPORT = "Simulation timed out after 1000 cycles\n"
			+ "Push ports that overwrote values nobody read (a `push` port does not back-pressure):\n"
			+ "  PushStarvationReportTest_src.q: 999 writes discarded, NEVER read\n"
			+ "  PushStarvationReportTest_src.p: 749 writes discarded, last read 1 cycles ago\n"
			+ "The port at the top has been starved longest and is the one to look at: its consumer stopped taking"
			+ " values while its producer kept writing. A port read a few cycles ago is a broadcast being sampled,"
			+ " which is normal. If the dropped words were data the consumer had to see, pace the producer or use"
			+ " `stream`, which back-pressures.\n";

	@Inject
	@Named(JAVA)
	private ICodeGenerator generator;

	@Test
	public void timeoutReportNamesThePortsThatDroppedValues() throws Exception {
		generator.setOutputFolder(outputPath);
		generator.copyLibraries();

		Entity top = null;
		for (Entity entity : compileFile("com/neosyn/test/bytecode/PushStarvationReportTest.cg")) {
			generator.prepare(entity);
			for (Entity ent : DpnFactory.eINSTANCE.collectEntities(entity)) {
				generator.transform(ent);
				generator.print(ent);
			}
			generator.printTestbench(entity);
			top = entity;
		}

		Path workingDir = Paths.get(outputPath, FOLDER_SIM);
		File err = Files.createTempFile("push-starvation", ".err").toFile();
		Process process = new ProcessBuilder("java", "-ea", "-Dneosyn.sim.maxCycles=" + MAX_CYCLES, "-cp",
				workingDir.resolve(FOLDER_CLASSES).toString(), top.getName())
				.directory(workingDir.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(err).start();
		assertTrue("simulation did not stop", process.waitFor(60, TimeUnit.SECONDS));
		String stderr = new String(Files.readAllBytes(err.toPath()), "UTF-8");
		err.delete();

		assertEquals("a timeout exits 1", 1, process.exitValue());
		assertEquals(REPORT, stderr);
	}
}
