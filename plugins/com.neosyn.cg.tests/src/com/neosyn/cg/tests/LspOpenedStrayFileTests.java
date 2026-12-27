/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;
import static com.neosyn.cg.tests.LspTestSupport.findWorkspaceRoot;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/**
 * The editor showed errors the CLI does not (2026-12-06): VS Code opened on a multi-project folder, the
 * Problems panel listed "'Rv32im' is also defined in Rv32im.cg ..." on RISC-V/src/.../Rv32im.cg and on
 * its stale copy RISC-V/build/rv32im/synth/Rv32im.cg, while {@code generate} reports 0 errors. Plane #250
 * keeps such copies out of the editor's INDEX, but Xtext indexes every document the client OPENS, and the
 * Network View opened every .cg file of the workspace. Here: a folder of projects as VS Code opens it, the
 * build/ copy opened, the src/ original must stay clean -- as must the extension's own copy of a built-in
 * model (builtin-cg/Mem.cg), which go-to-definition opens. Drives the real language-server jar.
 */
public class LspOpenedStrayFileTests {

	private static final String TASK_A = "package com.neosyn.stray;\n"
			+ "task A {\n"
			+ "  in u8 x; out u8 y;\n"
			+ "  void loop() { y.write(x.read()); }\n"
			+ "}\n";

	/** A REAL duplicate, both under src/: the control that the check still runs in the editor. */
	private static final String TASK_B = "package com.neosyn.stray;\n"
			+ "task B {\n"
			+ "  in u8 x; out u8 y;\n"
			+ "  void loop() { y.write(x.read()); }\n"
			+ "}\n";

	@Test
	public void openedBuildCopy_doesNotPutAlsoDefinedOnTheCompiledFile() throws Exception {
		Path jar = requireLspJar();
		Path ws = Files.createTempDirectory("lsp-stray-");
		LspClient lsp = null;
		try {
			// cg-ip-cores' shape: a folder (no marker) holding a src-only project with a stale build/ copy
			Path pkg = Files.createDirectories(ws.resolve("Core/src/com/neosyn/stray"));
			Path build = Files.createDirectories(ws.resolve("Core/build/synth"));
			writeUtf8(pkg.resolve("A.cg"), TASK_A);
			writeUtf8(build.resolve("A.cg"), TASK_A);
			writeUtf8(pkg.resolve("B.cg"), TASK_B);
			writeUtf8(pkg.resolve("B2.cg"), TASK_B);
			String original = pkg.resolve("A.cg").toUri().toString();
			String copy = build.resolve("A.cg").toUri().toString();
			String b2 = pkg.resolve("B2.cg").toUri().toString();

			lsp = start(jar, ws);
			open(lsp, original, TASK_A);
			open(lsp, copy, TASK_A);
			open(lsp, b2, TASK_B);
			sync(lsp, copy);

			// the control first: the real duplicate is reported, so the check runs in the editor
			assertTrue("the editor no longer reports a REAL duplicate (B in B.cg and B2.cg, both under src/)",
					await(lsp, b2, d -> isError(d) && message(d).contains("also defined")));
			for (int i = 0; i < 300 && !lastDiagnostics(lsp).containsKey(copy); i++) {
				Thread.sleep(100);
			}
			Thread.sleep(1000);
			Map<String, JsonArray> last = lastDiagnostics(lsp);
			assertEquals("errors on the compiled src/ file because a build/ copy is open (the CLI reports none)",
					List.of(), errors(last.get(original)));
			assertEquals("errors on the build/ copy, a file the CLI never compiles",
					List.of(), errors(last.get(copy)));
			// and the copy WAS validated, not merely ignored: it says why it is silent
			assertTrue("no 'not compiled' warning on the opened build/ copy",
					await(lsp, copy, d -> message(d).contains("not compiled")));
		} finally {
			if (lsp != null) {
				lsp.close();
			}
			deleteRecursive(ws);
		}
	}

	@Test
	public void openedBuiltinModelCopy_hasNoErrors() throws Exception {
		Path jar = requireLspJar();
		Path ws = Files.createTempDirectory("lsp-builtin-");
		LspClient lsp = null;
		try {
			Path pkg = Files.createDirectories(ws.resolve("Core/src/com/neosyn/stray"));
			writeUtf8(pkg.resolve("A.cg"), TASK_A);
			// the extension ships its models in <extension>/builtin-cg/; VS Code opens them as file: URIs
			Path ext = Files.createDirectories(Files.createTempDirectory("lsp-ext-").resolve("builtin-cg"));
			String memText = new String(Files.readAllBytes(
					findWorkspaceRoot().resolve("plugins/com.neosyn.cg/model/Mem.cg")), StandardCharsets.UTF_8);
			writeUtf8(ext.resolve("Mem.cg"), memText);
			String mem = ext.resolve("Mem.cg").toUri().toString();
			String a = pkg.resolve("A.cg").toUri().toString();

			lsp = start(jar, ws);
			open(lsp, a, TASK_A);
			open(lsp, mem, memText);
			sync(lsp, mem);
			for (int i = 0; i < 300 && !lastDiagnostics(lsp).containsKey(mem); i++) {
				Thread.sleep(100);
			}
			assertTrue("no diagnostics were published for the opened Mem.cg", lastDiagnostics(lsp).containsKey(mem));
			Thread.sleep(1000);
			assertEquals("errors on the extension's copy of the built-in std.mem model (the compiler never checks it)",
					List.of(), errors(lastDiagnostics(lsp).get(mem)));
			deleteRecursive(ext.getParent());
		} finally {
			if (lsp != null) {
				lsp.close();
			}
			deleteRecursive(ws);
		}
	}

	private static LspClient start(Path jar, Path ws) throws Exception {
		LspClient lsp = new LspClient(jar, ws);
		JsonObject init = new JsonObject();
		init.add("processId", JsonNull.INSTANCE);
		init.addProperty("rootUri", ws.toUri().toString());
		JsonArray folders = new JsonArray();
		JsonObject folder = new JsonObject();
		folder.addProperty("uri", ws.toUri().toString());
		folder.addProperty("name", ws.getFileName().toString());
		folders.add(folder);
		init.add("workspaceFolders", folders);
		init.add("capabilities", new JsonObject());
		lsp.request("initialize", init, 180);
		lsp.notify("initialized", new JsonObject());
		return lsp;
	}

	/** Polls (up to 30 s) for a published diagnostic on {@code uri} matching {@code want}. */
	private static boolean await(LspClient lsp, String uri, java.util.function.Predicate<JsonObject> want)
			throws InterruptedException {
		for (int i = 0; i < 300; i++) {
			JsonArray ds = lastDiagnostics(lsp).get(uri);
			if (ds != null) {
				for (JsonElement d : ds) {
					if (want.test(d.getAsJsonObject())) {
						return true;
					}
				}
			}
			Thread.sleep(100);
		}
		return false;
	}

	/** The LAST diagnostics published per URI: what the Problems panel shows. */
	private static Map<String, JsonArray> lastDiagnostics(LspClient lsp) {
		Map<String, JsonArray> last = new HashMap<>();
		for (JsonObject n : lsp.notifications()) {
			if ("textDocument/publishDiagnostics".equals(n.get("method").getAsString())) {
				JsonObject p = n.getAsJsonObject("params");
				last.put(p.get("uri").getAsString(), p.getAsJsonArray("diagnostics"));
			}
		}
		return last;
	}

	private static List<String> errors(JsonArray ds) {
		List<String> out = new ArrayList<>();
		if (ds != null) {
			for (JsonElement e : ds) {
				JsonObject d = e.getAsJsonObject();
				if (isError(d)) {
					out.add((d.getAsJsonObject("range").getAsJsonObject("start").get("line").getAsInt() + 1)
							+ ": " + message(d));
				}
			}
		}
		return out;
	}

	private static boolean isError(JsonObject d) {
		return !d.has("severity") || d.get("severity").getAsInt() == 1;
	}

	private static String message(JsonObject d) {
		return d.get("message").getAsString();
	}

	private static void open(LspClient lsp, String uri, String text) throws Exception {
		JsonObject doc = new JsonObject();
		doc.addProperty("uri", uri);
		doc.addProperty("languageId", "cg");
		doc.addProperty("version", 1);
		doc.addProperty("text", text);
		JsonObject p = new JsonObject();
		p.add("textDocument", doc);
		lsp.notify("textDocument/didOpen", p);
	}

	/** documentSymbol on {@code uri}: its answer means the notifications sent before it were handled. */
	private static void sync(LspClient lsp, String uri) throws Exception {
		JsonObject id = new JsonObject();
		id.addProperty("uri", uri);
		JsonObject p = new JsonObject();
		p.add("textDocument", id);
		lsp.request("textDocument/documentSymbol", p, 120);
	}
}
