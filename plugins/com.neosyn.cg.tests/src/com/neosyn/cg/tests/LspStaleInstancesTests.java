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
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * A language server that has been running a while reports on a file what a fresh one reports on the same
 * text, whatever the instantiating networks were before.
 */
public class LspStaleInstancesTests {

	/** A task with an index from a parameter (an error when out of range) on a 4-entry array. */
	private static final String TASK = "task Mem {\n  const u16 IDX = 1;\n  in u8 a; out u8 y;\n  u8 mem[4];\n"
			+ "  void loop() { mem[IDX] = a.read(); y.write(mem[0]); }\n}\n";

	/** A task with the arrayInFlipFlops warning, which a test bench silences. */
	private static final String LARGE = "task Mem {\n  const u8 STEP = 1;\n"
			+ "  in u8 addr; in u8 din; in bool we; out push u8 dout;\n  u8 mem[256];\n  void loop() {\n"
			+ "    u8 a = addr.read; u8 d = din.read; bool w = we.read;\n    if (w) { mem[a] = d; }\n"
			+ "    dout.write(mem[a]);\n    if (a == 255) { for (u9 i = 0; i < 256; i++) { mem[i] = 0; } }\n"
			+ "  }\n}\n";

	private static final String LARGE_BENCH = "network TbTest {\n  in u8 a; in u8 d; in bool w;\n  out u8 y;\n"
			+ "  dut = new Mem({ STEP: 1 });\n  dut.reads(a, d, w);\n  dut.writes(y);\n}\n";

	private static final String PACKAGE = "package t;\n";

	private Path ws;

	private Server server;

	/** A workspace and the long-lived server. */
	@Before
	public void startServer() throws Exception {
		Path jar = requireLspJar();
		ws = Files.createTempDirectory("lsp-stale-");
		Files.createDirectories(ws.resolve("src/t"));
		server = new Server(jar, ws);
	}

	/** Stops it and deletes the workspace. */
	@After
	public void stopServer() throws IOException {
		if (server != null) {
			server.lsp.close();
			deleteRecursive(ws);
		}
	}

	/** A network instantiating Mem once. */
	private static String bench(String name, String arguments) {
		return "network " + name + " {\n  in u8 a; out u8 y;\n  dut = new Mem(" + arguments + ");\n"
				+ "  dut.reads(a);\n  dut.writes(y);\n}\n";
	}

	@Test
	public void deletedNetwork_theWarningComesBack() throws Exception {
		server.show("A", PACKAGE + LARGE + LARGE_BENCH);
		server.show("A", PACKAGE + LARGE);
		assertAsFresh("flip-flops", 1, "A", PACKAGE + LARGE);
	}

	@Test
	public void deletedNetwork_itsArgumentsAreForgotten() throws Exception {
		server.show("A", PACKAGE + TASK + bench("Top", "{ IDX: 9 }"));
		server.show("A", PACKAGE + TASK);
		assertAsFresh("out of range", 0, "A", PACKAGE + TASK);
	}

	@Test
	public void renamedTask() throws Exception {
		server.show("A", PACKAGE + TASK + bench("Top", "{ IDX: 9 }"));
		String renamed = PACKAGE + TASK.replace("task Mem", "task Ram");
		server.show("A", renamed);
		assertAsFresh("out of range", 0, "A", renamed);
	}

	@Test
	public void reorderedTasks_doNotSwapArguments() throws Exception {
		String helper = TASK.replace("task Mem", "task Helper");
		server.show("A", PACKAGE + helper + TASK + bench("Top", "{ IDX: 9 }").replace("new Mem", "new Helper"));
		server.show("A", PACKAGE + TASK + helper);
		assertAsFresh("out of range", 0, "A", PACKAGE + TASK + helper);
	}

	@Test
	public void benchInAnotherFile_closed() throws Exception {
		server.show("A", PACKAGE + LARGE);
		server.show("B", PACKAGE + LARGE_BENCH);
		server.close("B");
		server.show("A", PACKAGE + LARGE + "\n");
		assertAsFresh("flip-flops", 1, "A", PACKAGE + LARGE + "\n");
	}

	@Test
	public void benchInAnotherFile_edited() throws Exception {
		server.show("A", PACKAGE + TASK);
		server.show("B", PACKAGE + bench("Top", "{ IDX: 9 }"));
		server.show("B", PACKAGE + bench("Top", "{ IDX: 2 }"));
		server.show("A", PACKAGE + TASK + "\n");
		assertAsFresh("out of range", 0, "A", PACKAGE + TASK + "\n", "B", PACKAGE + bench("Top", "{ IDX: 2 }"));
	}

	@Test
	public void benchInAnotherFile_removed_warningComesBackAtOnce() throws Exception {
		Files.writeString(ws.resolve("src/t/A.cg"), PACKAGE + LARGE);
		Files.writeString(ws.resolve("src/t/B.cg"), PACKAGE + LARGE_BENCH);
		server.lsp.close();
		server = new Server(requireLspJar(), ws);
		server.show("A", PACKAGE + LARGE);
		server.show("B", PACKAGE + LARGE_BENCH);
		assertEquals("silenced by the bench", 0, flipFlopWarnings());

		server.show("B", PACKAGE + "network TbTest {\n  out u8 y;\n}\n");

		assertEquals("A was not edited", 1, flipFlopWarnings());
	}

	private long flipFlopWarnings() {
		return server.diagnostics("A").stream().filter(d -> d.contains("flip-flops")).count();
	}

	@Test
	public void changedArguments() throws Exception {
		server.show("A", PACKAGE + TASK + bench("Top", "{ IDX: 2 }"));
		String changed = PACKAGE + TASK + bench("Top", "{ IDX: 9 }");
		server.show("A", changed);
		assertAsFresh("out of range", 1, "A", changed);
	}

	@Test
	public void benchKept_stillApplies() throws Exception {
		server.show("A", PACKAGE + TASK + bench("Top", "{ IDX: 9 }"));
		String edited = PACKAGE + TASK.replace("mem[0]", "mem[1]") + bench("Top", "{ IDX: 9 }");
		server.show("A", edited);
		assertAsFresh("out of range", 1, "A", edited);
	}

	/**
	 * The long-lived server's diagnostics of file A equal a fresh server's on the same documents (given as
	 * name, text pairs; the other files first), and {@code expected} of them mention {@code what}.
	 */
	private void assertAsFresh(String what, int expected, String... documents) throws Exception {
		Server fresh = new Server(requireLspJar(), ws);
		try {
			for (int i = documents.length - 2; i >= 0; i -= 2) {
				fresh.show(documents[i], documents[i + 1]);
			}
			List<String> wanted = fresh.diagnostics("A");
			assertEquals("fresh server: " + wanted, expected,
					wanted.stream().filter(d -> d.contains(what)).count());
			assertEquals("long-lived server", wanted, server.diagnostics("A"));
		} finally {
			fresh.lsp.close();
		}
	}

	/** One language server and the versions of the documents open in it. */
	private static final class Server {

		private final LspClient lsp;

		private final Path ws;

		private final Map<String, Integer> versions = new HashMap<>();

		/** Starts a server on the workspace. */
		Server(Path jar, Path ws) throws Exception {
			this.ws = ws;
			lsp = new LspClient(jar, ws);
			JsonObject init = new JsonObject();
			init.add("processId", JsonNull.INSTANCE);
			init.addProperty("rootUri", ws.toUri().toString());
			init.add("capabilities", new JsonObject());
			lsp.request("initialize", init, 180);
			lsp.notify("initialized", new JsonObject());
		}

		private String uri(String name) {
			return ws.resolve("src/t/" + name + ".cg").toUri().toString();
		}

		private JsonObject document(String name) {
			JsonObject doc = new JsonObject();
			doc.addProperty("uri", uri(name));
			return doc;
		}

		/** Opens the document, or replaces its text, and waits for the build. */
		void show(String name, String text) throws Exception {
			boolean opening = !versions.containsKey(name);
			int version = versions.merge(name, 1, Integer::sum);
			JsonObject doc = document(name);
			doc.addProperty("version", version);
			JsonObject params = new JsonObject();
			params.add("textDocument", doc);
			if (opening) {
				doc.addProperty("languageId", "cg");
				doc.addProperty("text", text);
				lsp.notify("textDocument/didOpen", params);
			} else {
				JsonObject change = new JsonObject();
				change.addProperty("text", text);
				JsonArray changes = new JsonArray();
				changes.add(change);
				params.add("contentChanges", changes);
				lsp.notify("textDocument/didChange", params);
			}
			sync(name);
		}

		void close(String name) throws Exception {
			JsonObject params = new JsonObject();
			params.add("textDocument", document(name));
			lsp.notify("textDocument/didClose", params);
			versions.remove(name);
		}

		/** Its answer means the notifications sent before it were handled. */
		private void sync(String name) throws Exception {
			JsonObject params = new JsonObject();
			params.add("textDocument", document(name));
			lsp.request("textDocument/documentSymbol", params, 120);
		}

		/** The last published diagnostics of the document, as "line: message". */
		List<String> diagnostics(String name) {
			JsonArray last = null;
			for (JsonObject n : lsp.notifications()) {
				if ("textDocument/publishDiagnostics".equals(n.get("method").getAsString())
						&& uri(name).equals(n.getAsJsonObject("params").get("uri").getAsString())) {
					last = n.getAsJsonObject("params").getAsJsonArray("diagnostics");
				}
			}
			assertTrue("nothing published for " + name, last != null);
			List<String> found = new ArrayList<>();
			for (JsonElement e : last) {
				JsonObject d = e.getAsJsonObject();
				int line = d.getAsJsonObject("range").getAsJsonObject("start").get("line").getAsInt() + 1;
				String code = d.has("code") ? " [" + d.get("code").getAsString() + "]" : "";
				found.add(line + ": " + d.get("message").getAsString() + code);
			}
			found.sort(null);
			return found;
		}
	}
}
