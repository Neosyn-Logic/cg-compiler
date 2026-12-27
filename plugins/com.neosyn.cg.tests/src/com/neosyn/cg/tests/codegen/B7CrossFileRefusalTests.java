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
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static com.neosyn.cg.tests.codegen.B7Support.runLspGenerate;
import static com.neosyn.cg.tests.codegen.B7Support.runLspSimulate;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Assume;
import org.junit.Test;

/**
 * What the standalone LSP jar refuses, and how it says so, when several files are involved: the same entity in
 * two files, a blocking error in a sibling or in an instantiated file, a read of a port that does not exist, and
 * an instance of an unresolved entity.
 *
 * <p>Skipped when the standalone LSP jar isn't built.
 */
public class B7CrossFileRefusalTests {

	/**
	 * Two files defining the same entity (same package and name) were accepted without a
	 * word, and one copy was ignored. generate must now stop and name the other file.
	 */
	@Test
	public void sameEntityInTwoFiles_isRefusedNamingBoth() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		Path projectDir = Files.createTempDirectory("t157-dup-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/t157");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>t157-dup</name></projectDescription>\n");
			Path first = pkgDir.resolve("Counter.cg");
			writeUtf8(first,
					"package com.neosyn.test.t157;\n"
					+ "task Counter { out u8 count; u8 c; void loop() { count.write(c); c++; } }\n");
			writeUtf8(pkgDir.resolve("Extra.cg"),
					"package com.neosyn.test.t157;\n"
					+ "task Counter { out u8 count; void loop() { count.write(7); } }\n");

			String stderr = runLspGenerate(lspJar, first, projectDir.resolve("out"));

			assertTrue("generate must name the other file: " + stderr,
					stderr.contains("is also defined in Extra.cg"));
			assertTrue("...and must refuse to build: " + stderr,
					stderr.contains("Cannot generate HDL"));
		} finally {
			deleteRecursive(projectDir);
		}
	}

	/**
	 * `generate Top.cg` checked blocking errors in Top.cg only, then emitted every entity
	 * of the project -- a sibling with an impossible cast came out as Verilog behind "Success!". The
	 * file form now refuses, naming the sibling, as `generate .` always did.
	 */
	@Test
	public void blockingErrorInASibling_refusesTheFileForm() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		Path projectDir = Files.createTempDirectory("t170-sibling-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/t170");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>t170-sibling</name></projectDescription>\n");
			Path top = pkgDir.resolve("Top.cg");
			writeUtf8(top,
					"package com.neosyn.test.t170;\n"
					+ "task Top { out u8 count; u8 c; void loop() { count.write(c); c++; } }\n");
			writeUtf8(pkgDir.resolve("Broken.cg"),
					"package com.neosyn.test.t170;\n"
					+ "task Broken { in bool a; out u8 b; void loop() { b.write((u8) a.read()); } }\n");

			String stderr = runLspGenerate(lspJar, top, projectDir.resolve("out"));

			assertTrue("generate must refuse and name the sibling: " + stderr,
					stderr.contains("Cannot generate HDL") && stderr.contains("Broken.cg"));
			assertFalse("...and must not emit the sibling: " + stderr, stderr.contains("Success!"));
		} finally {
			deleteRecursive(projectDir);
		}
	}

	/**
	 * `checker.reads(dut.y)` where dut has no port y. The linker says "y cannot be resolved";
	 * simulate then printed a NullPointerException (ConnectorHelper.getEndpoint), and generate printed only
	 * "No IR files generated" without the error itself.
	 */
	@Test
	public void readsOfAPortThatDoesNotExist_saysSoWithoutANPE() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		Path projectDir = Files.createTempDirectory("t61-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/t61");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>t61</name></projectDescription>\n");
			Path m = pkgDir.resolve("M.cg");
			writeUtf8(m,
					"package com.neosyn.test.t61;\n"
					+ "task Producer { void loop() { } }\n"
					+ "network M {\n"
					+ "  dut = new Producer();\n"
					+ "  checker = new task { in push u8 c; void loop() { u8 v = c.read(); } };\n"
					+ "  checker.reads(dut.y);\n"
					+ "}\n");

			String gen = runLspGenerate(lspJar, m, projectDir.resolve("out"));
			assertTrue("generate must name the missing port: " + gen, gen.contains("y cannot be resolved"));
			assertFalse("generate must not crash: " + gen, gen.contains("NullPointerException"));

			String sim = runLspSimulate(lspJar, m, "M");
			assertTrue("simulate must name the missing port: " + sim, sim.contains("y cannot be resolved"));
			assertFalse("simulate must not crash: " + sim, sim.contains("NullPointerException"));
		} finally {
			deleteRecursive(projectDir);
		}
	}

	@Test
	public void unresolvedInstEntity_givesClearError_notNPE() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		Path projectDir = Files.createTempDirectory("b7-unresolved-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/b7unresolved");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>b7-unresolved</name></projectDescription>\n");
			writeUtf8(pkgDir.resolve("WorkerB7.cg"),
					"package com.neosyn.test.b7unresolved;\n"
					+ "task WorkerB7 {\n"
					+ "    out u16 z;\n"
					+ "    void setup() { z.write(16); }\n"
					+ "}\n");
			// `nonexistent.pkg.NoSuchEntity` is genuinely unresolvable — no
			// such file in the project, no matching implicit-package-import
			// prefix. Used to NPE deep in the IR pipeline; now must give a
			// clear IllegalStateException at the call site.
			Path topCg = pkgDir.resolve("TopB7.cg");
			writeUtf8(topCg,
					"package com.neosyn.test.b7unresolved;\n"
					+ "network TopB7 {\n"
					+ "    consumer = new task {\n"
					+ "        void setup() { assert(w.z.read == 16); }\n"
					+ "    };\n"
					+ "    w = new nonexistent.pkg.NoSuchEntity();\n"
					+ "}\n");

			Path outputDir = projectDir.resolve("out");
			String stderr = runLspGenerate(lspJar, topCg, outputDir);

			assertFalse("Should not see NullPointerException: " + stderr,
					stderr.contains("NullPointerException"));
			// The clear message now comes from the LINKER, not from an exception thrown
			// deep in the IR pipeline, and it is strictly better: it names the entity AND
			// carries a file and line, which the transform-layer "Unresolved reference"
			// never did.
			//
			// This assertion used to look for that transform-layer text. The IR transform
			// no longer runs at all on a source the front end has already rejected -- the
			// root-cause fix behind a run of NPEs that printed above the real diagnostic --
			// so the exception is gone by design rather than by regression. The test's
			// intent is unchanged and better served: a clear error, not a crash.
			assertTrue("Should name the unresolved entity, with a location: " + stderr,
					stderr.contains("Couldn't resolve reference to Instantiable"));
			assertTrue("...and must still name the entity that failed: " + stderr,
					stderr.contains("NoSuchEntity"));
			assertFalse("...and no transform-layer error may compete with it: " + stderr,
					stderr.contains("Transform error"));
		} finally {
			deleteRecursive(projectDir);
		}
	}
}
