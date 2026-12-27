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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/**
 * TRAPS T31 in the editor (decision 12-06): the request/reply refusal also comes back from
 * {@code neosyn/generateIR} -- what the extension runs on save -- as an ERROR on the read's line with a
 * quick fix that inserts {@code fence;} after the write. Applying the fix's edit to the file must make
 * the refusal go away. Drives the real language-server jar.
 */
public class LspRequestReplyQuickFixTests {

	private static final String PKG = "src/com/neosyn/test/reqrep/";

	/** {@code body}: seq's setup lines between `c.write(1);` and the end (the read is in them). */
	private static String design(String setup) {
		return "package com.neosyn.test.reqrep;\n"
				+ "network R_HandshakeLoop {\n"
				+ "    properties { test: { terminate: \"seq.finished\" } }\n"
				+ "    dut = new task {\n"
				+ "        in stream u8 c;  out push u8 r;\n"
				+ "        void loop() { r.write((u8) (c.read() + 1)); }\n"
				+ "    };\n"
				+ "    seq = new task {\n"
				+ "        out stream u8 c;  in push u8 r;\n"
				+ "        bool finished = false;\n"
				+ "        void setup() {\n"
				+ setup
				+ "            print(\"v=\", v, \"\\n\");\n"
				+ "            finished = true;\n"
				+ "        }\n"
				+ "    };\n"
				+ "    dut.reads(seq.c);\n"
				+ "    seq.reads(dut.r);\n"
				+ "}\n";
	}

	@Test
	public void writeAndReadOnTwoLines_errorWithAFenceOnANewLine() throws Exception {
		String source = design("            c.write(1);\n" + "            u8 v = r.read();\n");
		JsonObject w = t31(generateIr(source));
		assertNotNull("TRAPS T31: generateIR must return the refusal as an editor error", w);
		assertEquals("error", w.get("severity").getAsString());
		assertEquals("the error sits on the read's line", 13, w.get("line").getAsInt());
		assertTrue(w.get("message").getAsString(), w.get("message").getAsString().contains("never completes"));
		JsonObject e = onlyEdit(w);
		// `            c.write(1);` is line 12 (0-based 11), 23 characters: insert after it
		assertEquals(11, e.get("startLine").getAsInt());
		assertEquals(23, e.get("startChar").getAsInt());
		assertEquals("\n            fence;", e.get("newText").getAsString());

		String fixed = apply(source, e);
		assertTrue(fixed, fixed.contains("            c.write(1);\n            fence;\n            u8 v = r.read();\n"));
		JsonObject after = generateIr(fixed);
		assertNull("after the quick fix, no T31 error:\n" + after, t31(after));
		assertTrue("after the quick fix, generateIR succeeds:\n" + after, after.get("success").getAsBoolean());
	}

	@Test
	public void writeAndReadOnOneLine_fenceRightAfterTheWrite() throws Exception {
		String source = design("            c.write(1); u8 v = r.read();\n");
		JsonObject w = t31(generateIr(source));
		assertNotNull("TRAPS T31: generateIR must return the refusal as an editor error", w);
		assertEquals(12, w.get("line").getAsInt());
		JsonObject e = onlyEdit(w);
		assertEquals(11, e.get("startLine").getAsInt());
		assertEquals(23, e.get("startChar").getAsInt());
		assertEquals(" fence;", e.get("newText").getAsString());

		String fixed = apply(source, e);
		assertTrue(fixed, fixed.contains("            c.write(1); fence; u8 v = r.read();\n"));
		JsonObject after = generateIr(fixed);
		assertNull("after the quick fix, no T31 error:\n" + after, t31(after));
		assertTrue("after the quick fix, generateIR succeeds:\n" + after, after.get("success").getAsBoolean());
	}

	@Test
	public void aFencedDesign_hasNoT31Error() throws Exception {
		JsonObject r = generateIr(design("            c.write(1);\n            fence;\n            u8 v = r.read();\n"));
		assertNull("a fenced request/reply must not be flagged:\n" + r, t31(r));
	}

	/**
	 * TRAPS T327: a std.math.Multiply as the peer -- both operands and the product in one cycle. The
	 * editor path needs nothing of its own: the same error and quick fix, the fence going after the
	 * LATER operand write (after the first one, `mb.write` would still share the read's cycle).
	 */
	@Test
	public void aMultiplyPeer_errorWithAFenceAfterTheLastOperand() throws Exception {
		String mbWrite = "            mb.write(-3);";
		String source = "package com.neosyn.test.reqrep;\n"
				+ "network R_HandshakeLoop {\n"
				+ "    properties { test: { terminate: \"seq.finished\" } }\n"
				+ "    mul = new std.math.Multiply();\n"
				+ "    seq = new task {\n"
				+ "        out stream int<32> ma;  out stream int<32> mb;  in stream int<64> mp;\n"
				+ "        bool finished = false;\n"
				+ "        void setup() {\n"
				+ "            ma.write(7);\n"
				+ mbWrite + "\n"
				+ "            int<64> v = mp.read();\n"
				+ "            print(\"v=\", v, \"\\n\");\n"
				+ "            finished = true;\n"
				+ "        }\n"
				+ "    };\n"
				+ "    mul.reads(seq.ma, seq.mb);\n"
				+ "    seq.mp.reads(mul.p);\n"
				+ "}\n";
		JsonObject w = t31(generateIr(source));
		assertNotNull("TRAPS T327: generateIR must return the Multiply deadlock as an editor error", w);
		assertEquals("error", w.get("severity").getAsString());
		assertEquals("the error sits on the read's line", 11, w.get("line").getAsInt());
		JsonObject e = onlyEdit(w);
		assertEquals("after `mb.write(-3);` (line 10, 0-based 9)", 9, e.get("startLine").getAsInt());
		assertEquals(mbWrite.length(), e.get("startChar").getAsInt());
		assertEquals("\n            fence;", e.get("newText").getAsString());

		String fixed = apply(source, e);
		assertTrue(fixed, fixed.contains(mbWrite + "\n            fence;\n            int<64> v = mp.read();\n"));
		JsonObject after = generateIr(fixed);
		assertNull("after the quick fix, no T31 error:\n" + after, t31(after));
		assertTrue("after the quick fix, generateIR succeeds:\n" + after, after.get("success").getAsBoolean());
	}

	/**
	 * TRAPS T31 (V5_MultiCycle): the peer reads the request, then answers a cycle later (`fence;`). No
	 * single action of it both reads and writes, so only the FSM walk ({@code firstOutputNeedsInput}: no
	 * path from the initial state to the reply that skips reading the request) sees that the reply needs
	 * the request. Without that walk this design is accepted and hangs in every simulator.
	 */
	@Test
	public void aPeerThatAnswersACycleLater_errorWithAFenceAfterTheWrite() throws Exception {
		String source = "package com.neosyn.test.reqrep;\n"
				+ "network R_HandshakeLoop {\n"
				+ "    properties { test: { terminate: \"seq.finished\" } }\n"
				+ "    dut = new task {\n"
				+ "        in stream u8 c;  out push u8 r;\n"
				+ "        void loop() { u8 x = c.read(); fence; r.write((u8) (x + 1)); }\n"
				+ "    };\n"
				+ "    seq = new task {\n"
				+ "        out stream u8 c;  in push u8 r;\n"
				+ "        bool finished = false;\n"
				+ "        void setup() {\n"
				+ "            c.write(1);\n"
				+ "            u8 v = r.read();\n"
				+ "            print(\"v=\", v, \"\\n\");\n"
				+ "            finished = true;\n"
				+ "        }\n"
				+ "    };\n"
				+ "    dut.reads(seq.c);\n"
				+ "    seq.reads(dut.r);\n"
				+ "}\n";
		JsonObject w = t31(generateIr(source));
		assertNotNull("TRAPS T31: a peer that answers a cycle later still deadlocks, generateIR must refuse it", w);
		assertEquals("error", w.get("severity").getAsString());
		assertEquals("the error sits on the read's line", 13, w.get("line").getAsInt());
		JsonObject e = onlyEdit(w);
		assertEquals(11, e.get("startLine").getAsInt());
		assertEquals("\n            fence;", e.get("newText").getAsString());
		JsonObject after = generateIr(apply(source, e));
		assertNull("after the quick fix, no T31 error:\n" + after, t31(after));
		assertTrue("after the quick fix, generateIR succeeds:\n" + after, after.get("success").getAsBoolean());
	}

	private static JsonObject onlyEdit(JsonObject w) {
		assertTrue("the error carries a quick fix:\n" + w, w.has("fixTitle") && !w.get("fixTitle").isJsonNull());
		assertTrue(w.get("fixTitle").getAsString(), w.get("fixTitle").getAsString().contains("fence;"));
		JsonArray edits = w.getAsJsonArray("edits");
		assertEquals("one insertion:\n" + w, 1, edits.size());
		JsonObject e = edits.get(0).getAsJsonObject();
		assertEquals("an insertion, not a replacement", e.get("startLine").getAsInt(), e.get("endLine").getAsInt());
		assertEquals("an insertion, not a replacement", e.get("startChar").getAsInt(), e.get("endChar").getAsInt());
		return e;
	}

	/** The source with the insertion {@code e} (0-based line/char) applied. */
	private static String apply(String source, JsonObject e) {
		int line = e.get("startLine").getAsInt();
		int offset = 0;
		for (int i = 0; i < line; i++) {
			offset = source.indexOf('\n', offset) + 1;
		}
		offset += e.get("startChar").getAsInt();
		return source.substring(0, offset) + e.get("newText").getAsString() + source.substring(offset);
	}

	private static JsonObject t31(JsonObject result) {
		JsonArray ws = result.has("irWarnings") ? result.getAsJsonArray("irWarnings") : new JsonArray();
		for (JsonElement el : ws) {
			JsonObject w = el.getAsJsonObject();
			if ("T31".equals(w.get("code").getAsString())) {
				return w;
			}
		}
		return null;
	}

	/** generateIR on R_HandshakeLoop.cg as the extension does on save: a fresh server per call. */
	private static JsonObject generateIr(String source) throws Exception {
		Path jar = requireLspJar();
		Path dir = Files.createTempDirectory("lsp-t31-");
		LspClient lsp = null;
		try {
			Path pkg = Files.createDirectories(dir.resolve(PKG));
			writeUtf8(dir.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
					+ "<projectDescription><name>lsp-t31</name></projectDescription>\n");
			Path file = pkg.resolve("R_HandshakeLoop.cg");
			writeUtf8(file, source);
			lsp = new LspClient(jar, dir);
			JsonObject init = new JsonObject();
			init.add("processId", JsonNull.INSTANCE);
			init.addProperty("rootUri", dir.toUri().toString());
			init.add("capabilities", new JsonObject());
			lsp.request("initialize", init, 180);
			lsp.notify("initialized", new JsonObject());
			JsonObject p = new JsonObject();
			p.addProperty("uri", file.toUri().toString());
			return lsp.request("neosyn/generateIR", p, 300);
		} finally {
			if (lsp != null) {
				lsp.close();
			}
			deleteRecursive(dir);
		}
	}
}
