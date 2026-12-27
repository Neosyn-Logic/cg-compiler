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
import static com.neosyn.cg.tests.codegen.B7Support.runLspGenerateIr;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;

/**
 * Where the standalone LSP jar finds the project root: {@code generate-ir} on a file or on a folder of
 * projects, and {@code generate} on a folder, writing each project's own output.
 *
 * <p>Skipped when the standalone LSP jar isn't built.
 */
public class B7ProjectRootTests {

	/**
	 * {@code generate-ir <file>} walked only the file's own directory, so a reference
	 * into a PARENT package never resolved (Ethernet's MacTop.cg -> com.neosyn.net.FrameDriver; 144
	 * of 246 core files failed). The editor runs this on every save.
	 */
	@Test
	public void generateIrOnAFile_resolvesAParentPackage() throws Exception {
		Path lspJar = findWorkspaceRoot().resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue("LSP jar not built at " + lspJar, Files.isRegularFile(lspJar));
		Path projectDir = Files.createTempDirectory("b7-parentpkg-");
		try {
			Path pkg = projectDir.resolve("src/com/neosyn/test/b7up");
			Files.createDirectories(pkg.resolve("sub"));
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>b7-parentpkg</name></projectDescription>\n");
			writeUtf8(pkg.resolve("Defs.cg"), "package com.neosyn.test.b7up;\n"
					+ "bundle Defs {\n    const u8 STEP = 3;\n}\n");
			Path user = pkg.resolve("sub/User.cg");
			writeUtf8(user, "package com.neosyn.test.b7up.sub;\n"
					+ "task User {\n"
					+ "    import com.neosyn.test.b7up.Defs.*;\n"
					+ "    in push u8 a; out push u8 y;\n"
					+ "    void loop() { y.write((u8) (a.read() + STEP)); }\n"
					+ "}\n");
			String out = runLspGenerateIr(lspJar, user);
			assertFalse("the parent package must resolve: " + out, out.contains("Couldn't resolve"));
			assertTrue("generate-ir on the file must succeed: " + out, out.contains("Success!"));
		} finally {
			deleteRecursive(projectDir);
		}

		// Control, the agent kit's shape: a loose file with no .project and no src/ -- its own
		// directory only, nothing above it is walked.
		Path loose = Files.createTempDirectory("b7-loose-");
		try {
			Path f = loose.resolve("Echo.cg");
			writeUtf8(f, "package p;\ntask Echo { in push u8 a; out push u8 y; void loop() { y.write(a.read()); } }\n");
			String out = runLspGenerateIr(lspJar, f);
			assertTrue("a loose file must still compile on its own: " + out, out.contains("Success!"));
		} finally {
			deleteRecursive(loose);
		}
	}

	/**
	 * {@code generate-ir} on a folder holding two projects took its root from the first
	 * file it walked, so one project got its IR and the other none -- behind "Success!". Each
	 * project now gets its own .ir.
	 */
	@Test
	public void generateIrOnAFolderOfProjects_buildsEveryProject() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue("LSP jar not built at " + lspJar, Files.isRegularFile(lspJar));

		Path ws = Files.createTempDirectory("t191-ws-");
		try {
			for (String name : new String[] { "Alpha", "Beta" }) {
				Path pkg = ws.resolve(name + "/src/p" + name.toLowerCase(Locale.ROOT));
				Files.createDirectories(pkg);
				writeUtf8(pkg.resolve(name + ".cg"), "package p" + name.toLowerCase(Locale.ROOT) + ";\ntask " + name
						+ " { in push u8 a; out push u8 y; void loop() { y.write(a.read()); } }\n");
			}
			String out = runLspGenerateIr(lspJar, ws);
			assertTrue("generate-ir must succeed: " + out, out.contains("Success!"));
			for (String name : new String[] { "Alpha", "Beta" }) {
				String packageName = "p" + name.toLowerCase(Locale.ROOT);
				assertTrue(name + " must get its own IR: " + out,
						Files.isRegularFile(ws.resolve(name + "/.ir/" + packageName + "/" + name + ".ir")));
			}
		} finally {
			deleteRecursive(ws);
		}
	}

	/**
	 * {@code generate} on a folder holding two projects found no project marker at or
	 * above the folder, fell back to its PARENT and wrote both projects into
	 * {@code <parent>/verilog-gen} -- outside the folder named. Each project now gets its own.
	 */
	@Test
	public void generateOnAFolderOfProjects_writesEachProjectsOwnOutput() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue("LSP jar not built at " + lspJar, Files.isRegularFile(lspJar));

		Path parent = Files.createTempDirectory("t192-");
		Path ws = Files.createDirectories(parent.resolve("ws"));
		try {
			for (String name : new String[] { "Alpha", "Beta" }) {
				Path pkg = ws.resolve(name + "/src/p" + name.toLowerCase(Locale.ROOT));
				Files.createDirectories(pkg);
				writeUtf8(pkg.resolve(name + ".cg"), "package p" + name.toLowerCase(Locale.ROOT) + ";\ntask " + name
						+ " { in push u8 a; out push u8 y; void loop() { y.write(a.read()); } }\n");
			}
			ProcessBuilder pb = new ProcessBuilder("java", "-jar", lspJar.toString(),
					"generate", ws.toAbsolutePath().toString(), "--target", "verilog");
			pb.environment().put("NEOSYN_CG_DEV", "1");
			pb.redirectErrorStream(true);
			pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
			Process p = pb.start();
			if (!p.waitFor(120, TimeUnit.SECONDS)) {
				p.destroyForcibly();
				fail("LSP generate timed out after 120s");
			}
			String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			assertEquals("generate must succeed: " + out, 0, p.exitValue());
			assertFalse("nothing may be written beside the folder named: " + out,
					Files.exists(parent.resolve("verilog-gen")));
			for (String name : new String[] { "Alpha", "Beta" }) {
				String packageName = "p" + name.toLowerCase(Locale.ROOT);
				assertTrue(name + " must get its own HDL: " + out,
						Files.isRegularFile(ws.resolve(name + "/verilog-gen/" + packageName + "/" + name + ".v")));
			}
		} finally {
			deleteRecursive(parent);
		}
	}
}
