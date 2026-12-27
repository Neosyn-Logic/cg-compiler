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
import static org.junit.Assert.assertNotNull;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * The properties checker's messages must reach the editor (Problems panel), not only the CLI.
 *
 * <p>Measured 12-07 on main 0310f485: {@code generate-ir} printed "missing test values for port" and
 * T330's "this test checks nothing" for a task whose {@code test:} lists no output, but the editor showed
 * NOTHING for the whole file -- not even an unrelated error elsewhere in it. The cause: "missing test
 * values" is an ERROR without an issue code, and the editor's demotion of non-blocking errors asked
 * {@code BlockingIssueCodes.CODES} ({@code Set.of}) whether it contains {@code null}, which throws; the
 * catch then dropped every @Check issue of the file. Here: one file holding such a task, a design with
 * no output (T330 alone), and a coded blocking error (T244), each on its own line with its severity.
 * Drives the real language-server jar.
 */
public class LspCheckerDiagnosticsTests {

	private static final String SOURCE = "package com.neosyn.chk;\n" // line 1
			+ "\n"
			+ "task NoCheck {\n" // 3
			+ "  properties { test: { a: [ 5, 6, 7 ] } }\n" // 4: missing values for o + checks nothing
			+ "  in push u8 a; out push u8 o;\n"
			+ "  void loop() { if (a.available()) { o.write(a.read()); } }\n"
			+ "}\n"
			+ "\n"
			+ "task Sink {\n" // 9
			+ "  properties { test: { a: [ 5, 6, 7 ] } }\n" // 10: no output port -> checks nothing
			+ "  in push u8 a;\n"
			+ "  u8 sum;\n"
			+ "  void loop() { if (a.available()) { sum += a.read(); } }\n"
			+ "}\n"
			+ "\n"
			+ "task BadClock {\n" // 16
			+ "  properties { clocks: [ \"9clk\" ] }\n" // 17: T244, a coded blocking error
			+ "  in u8 a; out u8 o;\n"
			+ "  void loop() { o.write(a.read()); }\n"
			+ "}\n";

	@Test
	public void checkerMessages_reachTheEditor_withTheirSeverity() throws Exception {
		Path jar = requireLspJar();
		Path ws = Files.createTempDirectory("lsp-checker-");
		LspClient lsp = null;
		try {
			Path pkg = Files.createDirectories(ws.resolve("Core/src/com/neosyn/chk"));
			writeUtf8(pkg.resolve("Chk.cg"), SOURCE);
			String uri = pkg.resolve("Chk.cg").toUri().toString();

			lsp = start(jar, ws);
			open(lsp, uri, SOURCE);

			// the coded blocking error, which the editor has to show red
			JsonObject clock = await(lsp, uri, "clock name \"9clk\" is not an identifier");
			assertNotNull("the T244 error (clock 9clk) is not in the editor -- the file's @Check pass was dropped",
					clock);
			assertEquals("T244 clock-name error severity", 1, severity(clock));
			assertEquals("T244 clock-name error line", 17, line(clock));

			// the uncoded checker error: shown as a warning, as the CLI prints it
			JsonObject missing = await(lsp, uri, "missing test values for port \"o\"");
			assertNotNull("\"missing test values for port\" is printed by the CLI but not in the editor", missing);
			assertEquals("missing-values severity (the CLI prints it as a warning)", 2, severity(missing));
			assertEquals("missing-values line", 4, line(missing));

			// Beside it on the same task, and alone on a design with no output
			List<Integer> nothing = new ArrayList<>();
			for (JsonObject d : all(lsp, uri)) {
				if (message(d).startsWith("this test checks nothing: ")) {
					assertEquals("T330 warning severity", 2, severity(d));
					nothing.add(line(d));
				}
			}
			java.util.Collections.sort(nothing);
			assertEquals("T330 'this test checks nothing' warnings (lines)", List.of(4, 10), nothing);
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

	/** Polls (up to 30 s) the LAST diagnostics published for {@code uri} for one containing {@code text}. */
	private static JsonObject await(LspClient lsp, String uri, String text) throws InterruptedException {
		for (int i = 0; i < 300; i++) {
			for (JsonObject d : all(lsp, uri)) {
				if (message(d).contains(text)) {
					return d;
				}
			}
			Thread.sleep(100);
		}
		return null;
	}

	/** The LAST diagnostics published for {@code uri}: what the Problems panel shows. */
	private static List<JsonObject> all(LspClient lsp, String uri) {
		JsonArray last = null;
		for (JsonObject n : lsp.notifications()) {
			if ("textDocument/publishDiagnostics".equals(n.get("method").getAsString())) {
				JsonObject p = n.getAsJsonObject("params");
				if (uri.equals(p.get("uri").getAsString())) {
					last = p.getAsJsonArray("diagnostics");
				}
			}
		}
		List<JsonObject> out = new ArrayList<>();
		if (last != null) {
			for (JsonElement e : last) {
				out.add(e.getAsJsonObject());
			}
		}
		return out;
	}

	private static int severity(JsonObject d) {
		return d.has("severity") ? d.get("severity").getAsInt() : 1;
	}

	/** 1-based line of the diagnostic's start. */
	private static int line(JsonObject d) {
		return d.getAsJsonObject("range").getAsJsonObject("start").get("line").getAsInt() + 1;
	}

	private static String message(JsonObject d) {
		return d.get("message").getAsString();
	}
}
