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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/**
 * Completion through the built jar, as VS Code sends it: {@code textDocument/completion} right after a dot,
 * on an unfinished line, with a std library entity as the receiver. Before, {@code ram.} answered every name
 * in scope (qualified duplicates, the inline task's synthetic name) and none of the RAM's ports.
 *
 * <p>Skipped when the standalone LSP jar isn't built.
 */
public class LspCompletionTests {

	private static final String PKG = "src/com/neosyn/lspcompl/";

	private static final String NET = "package com.neosyn.lspcompl;\n"
			+ "import std.mem.DualPortRAM;\n"
			+ "network Net {\n"
			+ "\tin u4 aa;\n"
			+ "\tram = new DualPortRAM({ size: 16, width: 8 });\n"
			+ "\tsink = new task {\n"
			+ "\t\tout u8 last;\n"
			+ "\t\tvoid loop() {\n"
			+ "\t\t\tram.\n"
			+ "\t\t\tlast.\n"
			+ "\t\t}\n"
			+ "\t};\n"
			+ "}\n";

	@Test
	public void dotOnAStdInstanceListsItsPortsOnly() throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("lsp-completion-");
		LspClient lsp = null;
		try {
			Path pkg = Files.createDirectories(projectDir.resolve(PKG));
			writeUtf8(projectDir.resolve(".project"),
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>lsp-completion</name></projectDescription>\n");
			writeUtf8(pkg.resolve("Net.cg"), NET);
			String uri = pkg.resolve("Net.cg").toUri().toString();

			lsp = new LspClient(lspJar, projectDir);
			JsonObject init = new JsonObject();
			init.add("processId", JsonNull.INSTANCE);
			init.addProperty("rootUri", projectDir.toUri().toString());
			init.add("capabilities", new JsonObject());
			JsonObject initResult = lsp.request("initialize", init, 180);
			JsonElement provider = initResult.getAsJsonObject("capabilities").get("completionProvider");
			assertTrue("the server does not advertise completionProvider: " + initResult,
					provider != null && provider.isJsonObject());
			lsp.notify("initialized", new JsonObject());

			JsonObject doc = new JsonObject();
			doc.addProperty("uri", uri);
			doc.addProperty("languageId", "cg");
			doc.addProperty("version", 1);
			doc.addProperty("text", NET);
			JsonObject open = new JsonObject();
			open.add("textDocument", doc);
			lsp.notify("textDocument/didOpen", open);

			List<String> ports = complete(lsp, uri, 8, "\t\t\tram.".length());
			assertTrue("DualPortRAM ports missing: " + ports,
					ports.containsAll(List.of("address_a", "data_a", "q_a", "address_b", "data_b", "q_b")));
			for (String l : ports) {
				assertFalse("not a port of ram: " + l + " in " + ports, l.contains(".") || l.contains("_sink")
						|| l.equals("aa") || l.equals("last"));
			}

			assertEquals(List.of("write(value)"), complete(lsp, uri, 9, "\t\t\tlast.".length()));
		} finally {
			if (lsp != null) {
				lsp.close();
			}
			deleteRecursive(projectDir);
		}
	}

	private static List<String> complete(LspClient lsp, String uri, int line, int character) throws Exception {
		JsonObject id = new JsonObject();
		id.addProperty("uri", uri);
		JsonObject position = new JsonObject();
		position.addProperty("line", line);
		position.addProperty("character", character);
		JsonObject params = new JsonObject();
		params.add("textDocument", id);
		params.add("position", position);
		JsonObject result = lsp.request("textDocument/completion", params, 120);
		JsonArray items = result.getAsJsonArray("items");
		assertTrue("no CompletionList: " + result, items != null);
		List<String> out = new ArrayList<>();
		for (JsonElement e : items) {
			out.add(e.getAsJsonObject().get("label").getAsString());
		}
		return out;
	}
}
