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
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * Signature help through the built jar, as VS Code asks for it: {@code textDocument/signatureHelp}.
 *
 * <p>E1.5 (dd779b42) had switched the capability off because Xtext's default answered every "(" and ","
 * with an EMPTY signature help -- an empty popup. This walks the whole path: the capability is advertised
 * with its trigger characters, a call to a local or an imported function gets its signature, and a
 * non-call paren gets a null result (an empty JSON object from {@link LspClient}), never an empty list.
 *
 * <p>Skipped when the standalone LSP jar isn't built.
 */
public class LspSignatureHelpTests {

	private static final String PKG = "src/com/neosyn/lspsig/";

	private static final String COMMON = "package com.neosyn.lspsig;\n"
			+ "bundle Common {\n"
			+ "\tu32 ucSigma1(u32 x) { return (x >> 6) ^ (x >> 11); }\n"
			+ "\tu32 Ch(u32 x, u32 y, u32 z) { return (x & y) ^ (~x & z); }\n"
			+ "}\n";

	private static final String USER = "package com.neosyn.lspsig;\n"
			+ "import com.neosyn.lspsig.Common.*;\n"
			+ "task User {\n"
			+ "\tin u8 k;\n"
			+ "\tout u8 o;\n"
			+ "\tin u32 e;\n"
			+ "\tout u32 r;\n"
			+ "\tvoid emit(u8 base) { for (u8 i = base; i < (u8) (base + 2); i++) { o.write(i); } }\n"
			+ "\tvoid loop() {\n"
			+ "\t\temit(k);\n" // line 9
			+ "\t\tif (k.read() > 3) { r.write(Ch(e.read(), ucSigma1(e.read()), 0)); }\n" // line 10
			+ "\t}\n"
			+ "}\n";

	@Test
	public void signatureHelpThroughTheJar() throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("lsp-sighelp-");
		LspClient lsp = null;
		try {
			Path pkg = Files.createDirectories(projectDir.resolve(PKG));
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>lsp-sighelp</name></projectDescription>\n");
			writeUtf8(pkg.resolve("Common.cg"), COMMON);
			writeUtf8(pkg.resolve("User.cg"), USER);
			String uri = pkg.resolve("User.cg").toUri().toString();

			lsp = new LspClient(lspJar, projectDir);
			JsonObject init = new JsonObject();
			init.add("processId", JsonNull.INSTANCE);
			init.addProperty("rootUri", projectDir.toUri().toString());
			init.add("capabilities", new JsonObject());
			JsonObject caps = lsp.request("initialize", init, 180).getAsJsonObject("capabilities");
			assertTrue("signatureHelpProvider not advertised: " + caps, caps.has("signatureHelpProvider")
					&& caps.get("signatureHelpProvider").isJsonObject());
			JsonObject provider = caps.getAsJsonObject("signatureHelpProvider");
			assertEquals("[\"(\",\",\"]", provider.get("triggerCharacters").toString());
			assertEquals("[\",\"]", provider.get("retriggerCharacters").toString());
			lsp.notify("initialized", new JsonObject());

			JsonObject doc = new JsonObject();
			doc.addProperty("uri", uri);
			doc.addProperty("languageId", "cg");
			doc.addProperty("version", 1);
			doc.addProperty("text", USER);
			JsonObject open = new JsonObject();
			open.add("textDocument", doc);
			lsp.notify("textDocument/didOpen", open);

			assertEquals("emit(u8 base) -> void @0", help(lsp, uri, 9, "emit(", 5));
			assertEquals("imported, first argument", "Ch(u32 x, u32 y, u32 z) -> u32 @0",
					help(lsp, uri, 10, "Ch(", 3));
			assertEquals("imported, nested", "ucSigma1(u32 x) -> u32 @0", help(lsp, uri, 10, "ucSigma1(", 9));
			assertEquals("imported, third argument", "Ch(u32 x, u32 y, u32 z) -> u32 @2",
					help(lsp, uri, 10, "0))", 0));
			assertEquals("if (", "null", help(lsp, uri, 10, "if (", 4));
			assertEquals("port method", "null", help(lsp, uri, 10, "r.write(", 8));
			assertEquals("cast operand", "null", help(lsp, uri, 7, "(base + 2", 1));
			assertEquals("for (", "null", help(lsp, uri, 7, "for (", 5));
			assertEquals("declaration", "null", help(lsp, uri, 7, "emit(", 5));
		} finally {
			if (lsp != null) {
				lsp.close();
			}
			deleteRecursive(projectDir);
		}
	}

	/** "label @activeParameter", "null" for no popup, "EMPTY" for an empty signature list (the E1.5 bug). */
	private static String help(LspClient lsp, String uri, int line, String needle, int delta) throws Exception {
		int character = USER.split("\n", -1)[line].indexOf(needle);
		assertTrue("fixture: '" + needle + "' not on line " + line, character >= 0);
		JsonObject id = new JsonObject();
		id.addProperty("uri", uri);
		JsonObject position = new JsonObject();
		position.addProperty("line", line);
		position.addProperty("character", character + delta);
		JsonObject params = new JsonObject();
		params.add("textDocument", id);
		params.add("position", position);
		JsonObject result = lsp.request("textDocument/signatureHelp", params, 120);
		if (!result.has("signatures")) {
			return "null";
		}
		JsonArray sigs = result.getAsJsonArray("signatures");
		if (sigs.size() == 0) {
			return "EMPTY";
		}
		List<String> labels = new ArrayList<>();
		sigs.forEach(s -> labels.add(s.getAsJsonObject().get("label").getAsString()));
		return String.join(" | ", labels) + " @" + result.get("activeParameter").getAsInt();
	}
}
