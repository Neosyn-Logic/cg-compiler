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
import static com.neosyn.cg.tests.codegen.B7Support.runLspGenerateIr;
import static com.neosyn.cg.tests.codegen.B7Support.runLspSimulate;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Assume;
import org.junit.Test;

/**
 * Cross-file IR generation through the standalone LSP jar: a task or network that uses something defined in a
 * sibling .cg file (a typedef, an instance port, a bundle constant or struct, a file-scope declaration) must
 * compile and simulate, never hit a NullPointerException.
 *
 * <p>The resource set is pre-loaded before per-file IR generation ({@code IrGenerationHandler.preloadAndResolve},
 * called by {@code HdlGenerationHandler.generate}), and a cross-file Bundle is instantiated lazily on its first
 * typedef query ({@code InstantiatorImpl.getMapping}).
 *
 * <p>Skipped when the standalone LSP jar isn't built, like {@link IrPathDriftTests}.
 */
public class B7CrossFileResolutionTests {

	@Test
	public void crossFileTypedef_doesNotNPE() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		Path projectDir = Files.createTempDirectory("b7-typedef-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/b7typedef");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>b7-typedef</name></projectDescription>\n");
			writeUtf8(pkgDir.resolve("Defs.cg"),
					"package com.neosyn.test.b7typedef;\n"
					+ "bundle Defs {\n"
					+ "    typedef u9 count_t;\n"
					+ "}\n");
			Path counterCg = pkgDir.resolve("CounterB7.cg");
			writeUtf8(counterCg,
					"package com.neosyn.test.b7typedef;\n"
					+ "task CounterB7 {\n"
					+ "    import com.neosyn.test.b7typedef.Defs.*;\n"
					+ "    out count_t count;\n"
					+ "    count_t count_i;\n"
					+ "    void loop() {\n"
					+ "        count.write(count_i);\n"
					+ "        count_i++;\n"
					+ "    }\n"
					+ "}\n");

			Path outputDir = projectDir.resolve("out");
			String stderr = runLspGenerate(lspJar, counterCg, outputDir);

			assertFalse("Should not see Transform error for CounterB7: " + stderr,
					stderr.contains("Transform error in com.neosyn.test.b7typedef.CounterB7"));
			assertFalse("Should not see NullPointerException: " + stderr,
					stderr.contains("NullPointerException"));
			assertTrue("Should generate CounterB7.v",
					Files.isRegularFile(outputDir.resolve(
							"verilog-gen/com/neosyn/test/b7typedef/CounterB7.v")));
		} finally {
			deleteRecursive(projectDir);
		}
	}

	@Test
	public void crossInstancePortRead_doesNotNPE() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		Path projectDir = Files.createTempDirectory("b7-portread-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/b7portread");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>b7-portread</name></projectDescription>\n");
			writeUtf8(pkgDir.resolve("ProducerB7.cg"),
					"package com.neosyn.test.b7portread;\n"
					+ "task ProducerB7 {\n"
					+ "    out u16 data;\n"
					+ "    void setup() { data.write(42); }\n"
					+ "}\n");
			Path topCg = pkgDir.resolve("TopB7.cg");
			writeUtf8(topCg,
					"package com.neosyn.test.b7portread;\n"
					+ "network TopB7 {\n"
					+ "    import com.neosyn.test.b7portread.ProducerB7;\n"
					+ "    producer = new ProducerB7();\n"
					+ "    consumer = new task {\n"
					+ "        void setup() { assert(producer.data.read == 42); }\n"
					+ "    };\n"
					+ "}\n");

			Path outputDir = projectDir.resolve("out");
			String stderr = runLspGenerate(lspJar, topCg, outputDir);

			assertFalse("Should not see NullPointerException: " + stderr,
					stderr.contains("NullPointerException"));
			assertFalse("Should not see Variable.getBody error: " + stderr,
					stderr.contains("Variable.getBody()"));
			assertTrue("Should generate TopB7_consumer.v",
					Files.isRegularFile(outputDir.resolve(
							"verilog-gen/com/neosyn/test/b7portread/TopB7_consumer.v")));
		} finally {
			deleteRecursive(projectDir);
		}
	}

	/**
	 * A network's own instances must resolve in {@code reads(inst.port)} even
	 * when the network is a SECONDARY resource (generation anchored on another
	 * file). The network-scope provider used to delegate entirely to the global
	 * index, so a sibling network reported "prod cannot be resolved" unless it
	 * was itself the anchor (e.g. project-wide IR gen of the Ethernet tests).
	 */
	@Test
	public void siblingNetworkInstanceReads_resolveWhenAnchoredElsewhere() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		Path projectDir = Files.createTempDirectory("scope-network-reads-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/scopereads");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>scope-reads</name></projectDescription>\n");
			// The anchor we point `generate` at — a trivial standalone task.
			Path anchorCg = pkgDir.resolve("Anchor.cg");
			writeUtf8(anchorCg,
					"package com.neosyn.test.scopereads;\n"
					+ "task Anchor {\n"
					+ "    out u8 a;\n"
					+ "    void setup() { a.write(1); }\n"
					+ "}\n");
			writeUtf8(pkgDir.resolve("Prod.cg"),
					"package com.neosyn.test.scopereads;\n"
					+ "task Prod {\n"
					+ "    out u8 outp;\n"
					+ "    void setup() { outp.write(7); }\n"
					+ "}\n");
			// Sibling network whose reads() references its own instances. It is a
			// SECONDARY resource when generation is anchored on Anchor.cg.
			writeUtf8(pkgDir.resolve("SibNet.cg"),
					"package com.neosyn.test.scopereads;\n"
					+ "network SibNet {\n"
					+ "    import com.neosyn.test.scopereads.Prod;\n"
					+ "    prod = new Prod();\n"
					+ "    sink = new task {\n"
					+ "        in u8 inp;\n"
					+ "        void loop() { inp.read; }\n"
					+ "    };\n"
					+ "    sink.reads(prod.outp);\n"
					+ "}\n");

			Path outputDir = projectDir.resolve("out");
			String stderr = runLspGenerate(lspJar, anchorCg, outputDir);

			assertFalse("Sibling network instance refs must resolve even when "
					+ "anchored on another file: " + stderr,
					stderr.contains("cannot be resolved"));
		} finally {
			deleteRecursive(projectDir);
		}
	}

	/**
	 * Guards the SHIPPED codegen path. The direct held-producer sync-ready fix is gated on
	 * {@code StreamLinkMarker}, applied via {@code ICodeGenerator.prepare()}. That hook is called by
	 * {@code fullBuild} and the codegen test harness — but the LSP {@code generate} command
	 * ({@code HdlGenerationHandler}) originally did NOT call it, so the fix passed every unit test
	 * yet was absent from the product (it emitted the old {@code ready = !valid} handshake that
	 * drops values under backpressure). This test exercises the real LSP jar end-to-end and fails
	 * if the marking is ever dropped from the product path again — a green harness is not enough.
	 */
	@Test
	public void lspGenerate_appliesDirectHeldStreamHandshake() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		Path projectDir = Files.createTempDirectory("held-handshake-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/heldstream");
			Files.createDirectories(pkgDir);
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>held-handshake</name></projectDescription>\n");
			// A direct held link: a producer task wired straight to a consumer task (no FIFO),
			// consumer applies backpressure via idle() — the exact pattern the held-producer handshake fix targets.
			Path netCg = pkgDir.resolve("TestHeld.cg");
			writeUtf8(netCg,
					"package com.neosyn.test.heldstream;\n"
					+ "network TestHeld {\n"
					+ "    source = new task {\n"
					+ "        out sync ready u4 dout;\n"
					+ "        void setup() { dout.write(4); dout.write(5); dout.write(6); }\n"
					+ "    };\n"
					+ "    expected = new task {\n"
					+ "        void setup() {\n"
					+ "            assert(source.dout.read() == 4); idle(1);\n"
					+ "            assert(source.dout.read() == 5); idle(1);\n"
					+ "            assert(source.dout.read() == 6);\n"
					+ "        }\n"
					+ "    };\n"
					+ "}\n");

			Path outputDir = projectDir.resolve("out");
			String stderr = runLspGenerate(lspJar, netCg, outputDir);

			Path genDir = outputDir.resolve("verilog-gen/com/neosyn/test/heldstream");
			Path expectedV = genDir.resolve("TestHeld_expected.v");
			Path sourceV = genDir.resolve("TestHeld_source.v");
			assertTrue("Should generate TestHeld_expected.v: " + stderr, Files.isRegularFile(expectedV));
			assertTrue("Should generate TestHeld_source.v: " + stderr, Files.isRegularFile(sourceV));

			String expected = new String(Files.readAllBytes(expectedV), StandardCharsets.UTF_8);
			assertTrue("LSP generate path must apply the direct-held-stream marking: the consumer's "
					+ "read states must assert ready = 1'b1, not the registered-FIFO ready = !valid "
					+ "pulse that drops a value against a held producer. If this fails, "
					+ "HdlGenerationHandler stopped calling ICodeGenerator.prepare().",
					expected.contains("source_dout_ready = 1'b1"));

			String source = new String(Files.readAllBytes(sourceV), StandardCharsets.UTF_8);
			// Held until taken, and the writing action waits for the slot
			assertTrue("Held producer must hold its value until taken and gate its writing actions on the slot",
					source.contains("dout_valid <= dout_valid && !dout_ready;")
							&& java.util.regex.Pattern
									.compile("\\bif \\([^\\n]*!dout_valid \\|\\| dout_ready\\)+ begin")
									.matcher(source).find());
		} finally {
			deleteRecursive(projectDir);
		}
	}

	/**
	 * A task using a struct from a bundle in ANOTHER file, in a file whose own
	 * entities did not pull that bundle in during instantiation, failed its transform with
	 * "NullPointerException -- ResourceSet.getLoadOptions() ... resourceSet is null": the lazy
	 * cross-file bundle lookup in InstantiatorImpl.getMapping ran after update() had reset the
	 * resource set. generate skipped the entities ("2 entity/entities skipped"), simulate ran a
	 * half-built class (NoSuchFieldError) -- on 3.5.2 too. Both load orders are checked.
	 */
	@Test
	public void bundleStructFromAnotherFile_inAnInlineTask_transformsInEitherLoadOrder() throws Exception {
		Path lspJar = findWorkspaceRoot().resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue("LSP jar not built at " + lspJar, Files.isRegularFile(lspJar));
		String[][] orders = { { "ATypes.cg", "ZUser.cg" }, { "ZTypes.cg", "AUser.cg" } };
		for (String[] order : orders) {
			Path projectDir = Files.createTempDirectory("b7-bundlestruct-");
			try {
				writeUtf8(projectDir.resolve(order[0]), "package q;\n"
						+ "bundle PktTypes {\n    struct Desc { u8 len; u8 chk; }\n}\n");
				writeUtf8(projectDir.resolve(order[1]), "package q;\n"
						+ "task P1 { out push PktTypes.Desc desc;\n"
						+ "  void loop() { PktTypes.Desc d; d.len = 1; d.chk = 2; desc.write(d); } }\n"
						+ "network T {\n"
						+ "  properties { test: { terminate: \"mon.finished\" } }\n"
						+ "  p = new P1();\n"
						+ "  mon = new task { in push PktTypes.Desc desc; bool finished = false;\n"
						+ "    void loop() { PktTypes.Desc v = desc.read(); assert(v.len == 1); finished = true; } };\n"
						+ "  mon.reads(p.desc);\n"
						+ "}\n");
				String out = runLspGenerateIr(lspJar, projectDir);
				String where = order[1] + " with " + order[0] + ": " + out;
				assertFalse("no transform error, " + where, out.contains("Transform error"));
				assertFalse("no crash, " + where, out.contains("NullPointerException"));
				assertTrue("must generate, " + where, out.contains("Success!"));
			} finally {
				deleteRecursive(projectDir);
			}
		}
	}

	/**
	 * A file-scope declaration is private to its file. Another file of the same package that
	 * uses it must get the linker's "X cannot be resolved" at the use -- in EITHER load order.
	 *
	 * <p>It used to be exported to the index as {@code <package>.<member>}, so the same-package
	 * implicit import resolved it from every file whenever the defining file happened to be
	 * loaded, and the back end then failed in a way that depended on the order: a
	 * NullPointerException ({@code ResourceSet.getLoadOptions()}), "Call to function 'twice'
	 * that has no compiled body", or "Unresolved reference" -- never with a file or line, and
	 * even when the file being checked was the correct one (user report, 2026-09-28).
	 */
	@Test
	public void fileScopeDeclaration_isPrivateToItsFile_inEitherLoadOrder() throws Exception {
		Path workspaceRoot = findWorkspaceRoot();
		Path lspJar = workspaceRoot.resolve("releng/lsp-server/target/cg-language-server.jar");
		Assume.assumeTrue(
				"LSP jar not built at " + lspJar + "; run `mvn package -pl releng/lsp-server` first",
				Files.isRegularFile(lspJar));

		// {defining file, using file}: the directory is walked in name order, so these two
		// put the definition before and after the use.
		String[][] orders = { { "ATwice.cg", "ZUsesTwice.cg" }, { "ZTwice.cg", "AUsesTwice.cg" } };
		for (String[] order : orders) {
			Path projectDir = Files.createTempDirectory("b7-filescope-");
			try {
				writeUtf8(projectDir.resolve(order[0]),
						"package com.neosyn.test.b7filescope;\n"
						+ "const u8 twice(u8 a) { return (u8) (a << 1); }\n"
						+ "const u8 SHARED = 7;\n"
						+ "task Definer {\n"
						+ "    in push u8 a;\n"
						+ "    out push u8 y;\n"
						+ "    void loop() { y.write((u8) (twice(a.read()) + SHARED)); }\n"
						+ "}\n");
				writeUtf8(projectDir.resolve(order[1]),
						"package com.neosyn.test.b7filescope;\n"
						+ "task User {\n"
						+ "    in push u8 a;\n"
						+ "    out push u8 y;\n"
						+ "    void loop() { y.write(twice(a.read())); }\n"
						+ "}\n");

				String out = runLspGenerateIr(lspJar, projectDir);
				String where = order[1] + " after " + order[0] + ": " + out;
				assertTrue("the use must be reported at its file and line, " + where,
						out.contains(order[1] + ":5: twice cannot be resolved"));
				// ...and say WHY: the name exists, at the top of the other file, where it is
				// private (a user read the bare message as a typo it could not find)
				assertTrue("the error must name the file that declares it, " + where,
						out.contains("declared at the top of " + order[0]));
				assertTrue("...and the way to share it, " + where, out.contains("put it in a bundle"));
				assertFalse("no transform-layer error may compete with it, " + where,
						out.contains("Transform error"));
				assertFalse("no crash, " + where, out.contains("NullPointerException"));

				// Control: the defining file, alone, still uses its own declarations.
				Files.delete(projectDir.resolve(order[1]));
				String alone = runLspGenerateIr(lspJar, projectDir);
				assertTrue("file scope must still work inside its own file: " + alone,
						alone.contains("Success!"));
			} finally {
				deleteRecursive(projectDir);
			}
		}
	}
}
