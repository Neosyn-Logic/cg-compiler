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
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * A generation uses the documents as they were when it was asked for: what is typed while it runs neither
 * fails it nor changes the HDL.
 */
public class LspEditDuringGenerateTests {

	/** Enough files for a generation to be still running when the edits arrive. */
	private static final int FILES = 60;

	private Path ws;

	private LspClient lsp;

	private int version = 1;

	/** A project of many tasks, one network using them all, and a server on it. */
	@Before
	public void startServer() throws Exception {
		ws = Files.createTempDirectory("lsp-gen-");
		Files.createDirectories(ws.resolve("src/t"));
		for (int i = 0; i < FILES; i++) {
			Files.writeString(file("T" + i), task(i));
		}
		StringBuilder top = new StringBuilder("package t;\nnetwork Top {\n");
		for (int i = 0; i < FILES; i++) {
			top.append("  out u16 y").append(i).append(";\n  t").append(i).append(" = new T").append(i)
					.append("({ STEP: ").append(i + 1).append(" });\n  t").append(i).append(".writes(y")
					.append(i).append(");\n");
		}
		Files.writeString(file("Top"), top.append("}\n").toString());
		lsp = new LspClient(requireLspJar(), ws);
		lsp.initialize(ws);
	}

	/** Stops the server and deletes the project. */
	@After
	public void stopServer() throws IOException {
		if (lsp != null) {
			lsp.close();
			deleteRecursive(ws);
		}
	}

	@Test
	public void editsDuringGenerate_doNotFailItNorChangeTheHdl() throws Exception {
		open("Top");
		open("T0");
		open("T" + (FILES - 1));
		FutureTask<JsonObject> running = new FutureTask<>(this::generate);
		new Thread(running).start();
		// The first generation of a server takes seconds; these arrive while it runs.
		for (int i = 0; i < 4; i++) {
			TimeUnit.MILLISECONDS.sleep(250);
			change("Top", "package t;\nnetwork Top {\n  half typed " + i);
			change("T0", task(0).replace("T0", "Renamed" + i));
			change("T" + (FILES - 1), "");
		}
		JsonObject edited = running.get(300, TimeUnit.SECONDS);
		assertTrue("generate while editing: " + edited, edited.get("success").getAsBoolean());
		final Map<String, String> whileEditing = hdl();

		change("Top", Files.readString(file("Top")));
		change("T0", task(0));
		change("T" + (FILES - 1), task(FILES - 1));
		JsonObject idle = generate();
		assertTrue("idle generate: " + idle, idle.get("success").getAsBoolean());

		assertTrue("HDL was written", whileEditing.size() > FILES);
		assertEquals(hdl(), whileEditing);
	}

	private static String task(int i) {
		return "package t;\ntask T" + i + " {\n  const u16 STEP = 1;\n  out u16 o;\n  u16 n;\n"
				+ "  void loop() { n += STEP; o.write(n); }\n}\n";
	}

	private Path file(String name) {
		return ws.resolve("src/t/" + name + ".cg");
	}

	private JsonObject document(String name) {
		JsonObject doc = new JsonObject();
		doc.addProperty("uri", file(name).toUri().toString());
		return doc;
	}

	private void open(String name) throws IOException {
		JsonObject doc = document(name);
		doc.addProperty("languageId", "cg");
		doc.addProperty("version", 1);
		doc.addProperty("text", Files.readString(file(name)));
		JsonObject params = new JsonObject();
		params.add("textDocument", doc);
		lsp.notify("textDocument/didOpen", params);
	}

	private void change(String name, String text) throws IOException {
		version++;
		JsonObject doc = document(name);
		doc.addProperty("version", version);
		JsonObject change = new JsonObject();
		change.addProperty("text", text);
		JsonArray changes = new JsonArray();
		changes.add(change);
		JsonObject params = new JsonObject();
		params.add("textDocument", doc);
		params.add("contentChanges", changes);
		lsp.notify("textDocument/didChange", params);
	}

	private JsonObject generate() throws Exception {
		JsonObject params = new JsonObject();
		params.addProperty("uri", file("Top").toUri().toString());
		params.addProperty("target", "verilog");
		return lsp.request("neosyn/generate", params, 240);
	}

	/** The generated Verilog, file name to text. */
	private Map<String, String> hdl() throws IOException {
		List<Path> paths;
		try (Stream<Path> walk = Files.walk(ws.resolve("verilog-gen"))) {
			paths = walk.filter(p -> p.toString().endsWith(".v")).toList();
		}
		Map<String, String> files = new TreeMap<>();
		for (Path path : paths) {
			files.put(ws.relativize(path).toString(), Files.readString(path));
		}
		return files;
	}
}
