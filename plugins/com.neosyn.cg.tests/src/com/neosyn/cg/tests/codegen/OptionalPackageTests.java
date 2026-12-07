/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.emf.common.util.URI;
import org.junit.Test;

import com.neosyn.cg.CgUtil;

/**
 * Redesign #3 (decision 11-10, TRAPS T258): {@code package} is optional; a file without it takes the
 * package its folder-mates declare, else the one
 * its path gives. 76 of 149 model drafts had no {@code package} line, and each was
 * told, on line 1, that "a `}` is missing above this line" -- a valid task, refused under the
 * wrong name. Two files of one folder must still see each other without an import, with or
 * without the line.
 *
 * <p>The generate tests are skipped when the LSP jar isn't built.
 */
public class OptionalPackageTests {

	private static final String INC = "task Inc {\n"
			+ "    sync { in u8 a; out u8 b; }\n"
			+ "    void loop() { b.write((u8) (a.read() + 1)); }\n"
			+ "}\n";

	/** generate over a project holding {@code files} (path, text pairs); returns the log + ".v count". */
	private static String generate(String... files) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("optional-package-");
		try {
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>optional-package</name></projectDescription>\n");
			for (int i = 0; i < files.length; i += 2) {
				Path f = projectDir.resolve(files[i]);
				Files.createDirectories(f.getParent());
				writeUtf8(f, files[i + 1]);
			}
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
			String log = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			long v = 0;
			Path out = projectDir.resolve("out");
			if (Files.isDirectory(out)) {
				try (Stream<Path> s = Files.walk(out)) {
					v = s.filter(x -> x.toString().endsWith(".v")).count();
				}
			}
			return log + "\n.v files: " + v + "\n";
		} finally {
			deleteRecursive(projectDir);
		}
	}

	private static void assertGenerates(String log) {
		assertFalse("T258: no error expected\n" + log, log.contains("Error:") || log.contains("Syntax error") || log.contains("cannot be resolved"));
		assertFalse("T258: Verilog expected\n" + log, log.contains(".v files: 0\n"));
	}

	@Test
	public void aTaskWithoutPackage_generates() throws Exception {
		String log = generate("Inc.cg", INC);
		assertFalse("T258: the old misdiagnosis\n" + log, log.contains("is missing above this line"));
		assertGenerates(log);
	}

	@Test
	public void twoFilesOfOneFolderWithoutPackage_seeEachOther() throws Exception {
		assertGenerates(generate(
				"src/com/acme/Inc.cg", INC,
				"src/com/acme/Top.cg", "network Top {\n"
						+ "    in sync u8 x; out sync u8 b;\n"
						+ "    i = new Inc(); i.reads(x); this.reads(i.b);\n"
						+ "}\n"));
	}

	@Test
	public void aFileWithoutPackage_seesADeclaredOneOfTheSamePath() throws Exception {
		// the derived package of src/com/acme is com.acme: the same package as the declared one
		assertGenerates(generate(
				"src/com/acme/Inc.cg", "package com.acme;\n" + INC,
				"src/com/acme/Top.cg", "network Top {\n"
						+ "    in sync u8 x; out sync u8 b;\n"
						+ "    i = new Inc(); i.reads(x); this.reads(i.b);\n"
						+ "}\n"));
	}

	@Test
	public void aFileWithoutPackage_joinsThePackageItsFolderMatesDeclare() throws Exception {
		// a model adding a file to an existing project: the path would give `main.cg`, but the
		// folder's other file declares com.acme.nbody, so the new file is in com.acme.nbody
		assertGenerates(generate(
				"fpga/src/main/cg/Inc.cg", "// package not.this.one;\npackage com.acme.nbody;\n" + INC,
				"fpga/src/main/cg/Top.cg", "network Top {\n"
						+ "    in sync u8 x; out sync u8 b;\n"
						+ "    i = new Inc(); i.reads(x); this.reads(i.b);\n"
						+ "}\n"));
	}

	@Test
	public void theDerivedPackage_isTheFoldersBelowSrc_elseTheFolder() {
		assertEquals("com.acme", CgUtil.packageFromPath(URI.createFileURI("/p/src/com/acme/X.cg")));
		assertEquals("p", CgUtil.packageFromPath(URI.createFileURI("/p/src/X.cg")));
		assertEquals("draft_1", CgUtil.packageFromPath(URI.createFileURI("/tmp/draft-1/X.cg")));
		assertEquals("_9x", CgUtil.packageFromPath(URI.createFileURI("/tmp/9x/X.cg")));
		assertEquals("main", CgUtil.packageFromPath(URI.createFileURI("/X.cg")));
	}
}
