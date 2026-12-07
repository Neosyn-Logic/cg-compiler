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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/**
 * TRAPS T326: editing a file so that an indexed {@code network} becomes a {@code task} threw
 * {@code ClassCastException: TaskImpl cannot be cast to Network} inside Xtext's Indexer
 * ({@code CgResourceDescriptionManager.isAffectedByAny}), three times per edit, into the server's log.
 * Drives the real language-server jar: open both files, turn {@code Net} into a task whose output is
 * renamed, close them.
 */
public class LspEntityKindChangeTests {

	private static final String PKG = "src/com/neosyn/t326/";

	private static final String NET = "package com.neosyn.t326;\n"
			+ "network Net {\n"
			+ "  in u8 a; out u8 b;\n"
			+ "  t = new task { in u8 x; out u8 y; void loop() { y.write(x.read()); } };\n"
			+ "  t.reads(a);\n"
			+ "  this.reads(t.y);\n"
			+ "}\n";

	/** The same name, now a task, and its output is `c`: Top's `n.b` no longer resolves. */
	private static final String NET_AS_TASK = "package com.neosyn.t326;\n"
			+ "task Net {\n"
			+ "  in u8 a; out u8 c;\n"
			+ "  void loop() { c.write(a.read()); }\n"
			+ "}\n";

	private static final String TOP = "package com.neosyn.t326;\n"
			+ "network Top {\n"
			+ "  n = new Net();\n"
			+ "  src = new task { out u8 o; void loop() { o.write(1); } };\n"
			+ "  sink = new task { in u8 i; void loop() { i.read(); } };\n"
			+ "  n.reads(src.o);\n"
			+ "  sink.reads(n.b);\n"
			+ "}\n";

	@Test
	public void networkEditedIntoATask_noClassCastAndDependantsRevalidated() throws Exception {
		Path jar = requireLspJar();
		Path dir = Files.createTempDirectory("lsp-t326-");
		Path stderr = Files.createTempFile("lsp-t326-", ".err");
		LspClient lsp = null;
		try {
			Path pkg = Files.createDirectories(dir.resolve(PKG));
			writeUtf8(dir.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>lsp-t326</name></projectDescription>\n");
			writeUtf8(pkg.resolve("Net.cg"), NET);
			writeUtf8(pkg.resolve("Top.cg"), TOP);

			lsp = new LspClient(jar, dir, stderr);
			JsonObject init = new JsonObject();
			init.add("processId", JsonNull.INSTANCE);
			init.addProperty("rootUri", dir.toUri().toString());
			init.add("capabilities", new JsonObject());
			lsp.request("initialize", init, 180);
			lsp.notify("initialized", new JsonObject());

			String top = pkg.resolve("Top.cg").toUri().toString();
			String net = pkg.resolve("Net.cg").toUri().toString();
			open(lsp, top, TOP);
			open(lsp, net, NET);
			// a request in the same queue as the notifications: answered once they are processed
			sync(lsp, net);

			JsonObject change = new JsonObject();
			JsonObject id = new JsonObject();
			id.addProperty("uri", net);
			id.addProperty("version", 2);
			change.add("textDocument", id);
			com.google.gson.JsonArray changes = new com.google.gson.JsonArray();
			JsonObject whole = new JsonObject();
			whole.addProperty("text", NET_AS_TASK);
			changes.add(whole);
			change.add("contentChanges", changes);
			int before = lsp.notifications().size();
			lsp.notify("textDocument/didChange", change);
			sync(lsp, net);

			// the control: the edit IS seen by Top (its `n.b` no longer resolves) -- so the fix did not
			// simply skip the check. Wait for that diagnostic before closing.
			boolean topErrored = false;
			for (int i = 0; i < 300 && !topErrored; i++) {
				topErrored = lsp.notifications().stream().skip(before)
						.anyMatch(n -> isErrorOn(n, top, "b cannot be resolved"));
				if (!topErrored) {
					Thread.sleep(100);
				}
			}
			// the exception came on CLOSE: the server reloads Net.cg from disk (still `network`) and
			// re-indexes. workspace/symbol needs no open document and, like every request, runs after
			// the rebuild a notification queued -- so it is the sync point after each close.
			close(lsp, net);
			syncWorkspace(lsp);
			close(lsp, top);
			syncWorkspace(lsp);
			String err = new String(Files.readAllBytes(stderr), StandardCharsets.UTF_8);
			assertFalse("TRAPS T326: the server threw while re-indexing a network edited into a task:\n"
					+ err.lines().filter(l -> l.contains("ClassCast")).findFirst().orElse(""),
					err.contains("ClassCastException"));
			assertTrue("Top.cg must be revalidated against the task: no 'b cannot be resolved' error arrived",
					topErrored);
		} finally {
			if (lsp != null) {
				lsp.close();
			}
			deleteRecursive(dir);
			Files.deleteIfExists(stderr);
		}
	}

	private static boolean isErrorOn(JsonObject n, String uri, String text) {
		if (!"textDocument/publishDiagnostics".equals(n.get("method").getAsString())) {
			return false;
		}
		JsonObject params = n.getAsJsonObject("params");
		if (!uri.equals(params.get("uri").getAsString())) {
			return false;
		}
		for (JsonElement d : params.getAsJsonArray("diagnostics")) {
			if (d.getAsJsonObject().get("message").getAsString().contains(text)) {
				return true;
			}
		}
		return false;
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

	private static void close(LspClient lsp, String uri) throws Exception {
		JsonObject id = new JsonObject();
		id.addProperty("uri", uri);
		JsonObject p = new JsonObject();
		p.add("textDocument", id);
		lsp.notify("textDocument/didClose", p);
	}

	/** workspace/symbol: answered once the builds queued by earlier notifications are done. */
	private static void syncWorkspace(LspClient lsp) throws Exception {
		JsonObject p = new JsonObject();
		p.addProperty("query", "Net");
		lsp.request("workspace/symbol", p, 120);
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
