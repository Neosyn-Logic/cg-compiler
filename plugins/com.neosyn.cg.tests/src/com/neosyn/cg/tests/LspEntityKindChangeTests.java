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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/**
 * Editing a file so that an indexed {@code network} becomes a {@code task} threw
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
			Path pkg = writeProject(dir);
			lsp = new LspClient(jar, dir, stderr);
			lsp.initialize(dir);

			String top = pkg.resolve("Top.cg").toUri().toString();
			String net = pkg.resolve("Net.cg").toUri().toString();
			open(lsp, top, TOP);
			open(lsp, net, NET);
			// a request in the same queue as the notifications: answered once they are processed
			sync(lsp, net);

			int before = lsp.notifications().size();
			replaceWholeText(lsp, net, NET_AS_TASK);
			sync(lsp, net);

			// the control: the edit IS seen by Top (its `n.b` no longer resolves) -- so the fix did not
			// simply skip the check. Wait for that diagnostic before closing.
			boolean topErrored = waitForErrorOn(lsp, before, top, "b cannot be resolved");

			// the exception came on CLOSE: the server reloads Net.cg from disk (still `network`) and
			// re-indexes. workspace/symbol needs no open document and, like every request, runs after
			// the rebuild a notification queued -- so it is the sync point after each close.
			closeAndSync(lsp, net, top);
			assertNoClassCastInServerLog(stderr);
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

	/** Closes the documents one after the other, waiting for the server's rebuild after each close. */
	private static void closeAndSync(LspClient lsp, String... uris) throws Exception {
		for (String uri : uris) {
			close(lsp, uri);
			syncWorkspace(lsp);
		}
	}

	private static void assertNoClassCastInServerLog(Path stderr) throws IOException {
		String err = new String(Files.readAllBytes(stderr), StandardCharsets.UTF_8);
		assertFalse("TRAPS T326: the server threw while re-indexing a network edited into a task:\n"
				+ err.lines().filter(l -> l.contains("ClassCast")).findFirst().orElse(""),
				err.contains("ClassCastException"));
	}

	/** Writes the project file and the two source files; returns the package folder. */
	private static Path writeProject(Path dir) throws IOException {
		Path pkg = Files.createDirectories(dir.resolve(PKG));
		writeUtf8(dir.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<projectDescription><name>lsp-t326</name></projectDescription>\n");
		writeUtf8(pkg.resolve("Net.cg"), NET);
		writeUtf8(pkg.resolve("Top.cg"), TOP);
		return pkg;
	}

	/** Sends a full-document change that replaces the whole text of the open document. */
	private static void replaceWholeText(LspClient lsp, String uri, String text) throws IOException {
		JsonObject change = new JsonObject();
		JsonObject id = new JsonObject();
		id.addProperty("uri", uri);
		id.addProperty("version", 2);
		change.add("textDocument", id);
		JsonArray changes = new JsonArray();
		JsonObject whole = new JsonObject();
		whole.addProperty("text", text);
		changes.add(whole);
		change.add("contentChanges", changes);
		lsp.notify("textDocument/didChange", change);
	}

	/** Polls, for up to 30 s, for a diagnostic containing {@code text} on {@code uri}, after the first {@code skip}. */
	private static boolean waitForErrorOn(LspClient lsp, int skip, String uri, String text) throws Exception {
		for (int i = 0; i < 300; i++) {
			boolean seen = lsp.notifications().stream().skip(skip).anyMatch(n -> isErrorOn(n, uri, text));
			if (seen) {
				return true;
			}
			Thread.sleep(100);
		}
		return false;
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

	/** Sends a workspace/symbol request, answered once the builds queued by earlier notifications are done. */
	private static void syncWorkspace(LspClient lsp) throws Exception {
		JsonObject p = new JsonObject();
		p.addProperty("query", "Net");
		lsp.request("workspace/symbol", p, 120);
	}

	/** Sends documentSymbol for {@code uri}; its answer means the notifications sent before it were handled. */
	private static void sync(LspClient lsp, String uri) throws Exception {
		JsonObject id = new JsonObject();
		id.addProperty("uri", uri);
		JsonObject p = new JsonObject();
		p.add("textDocument", id);
		lsp.request("textDocument/documentSymbol", p, 120);
	}
}
