/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.neosynide.NeosynIdeModule.VHDL;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.inject.Inject;
import com.google.inject.name.Named;
import com.neosyn.cg.cg.Module;
import com.neosyn.core.ICodeGenerator;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;
import com.neosyn.neosynide.internal.generators.SourceMap;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.xtext.generator.IGenerator;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the source map written beside the generated HDL: each line of generated Verilog and VHDL maps back to
 * the C⏚ source lines it comes from.
 */
@InjectWith(CustomCgInjectorProvider.class)
@RunWith(XtextRunner.class)
public class HdlSourceMapTest extends AbstractVerilogCodegenTest {

	@Inject
	@Named(VHDL)
	private ICodeGenerator vhdlGenerator;

	private static final String FIXTURE = "com/neosyn/test/codegen/NoiseFree";

	// ---- the region rules, on text alone ----------------------------------------------------

	@Test
	public void aGuardRegionRunsToItsEnd() {
		String[] lines = {
				"      readData: begin",
				"        if (din_valid) begin // line 32",
				"          data <= din;",
				"          FSM <= startBit;",
				"        end",
				"      end" };
		List<SourceMap.Region> r = SourceMap.regions(lines, Arrays.asList(
				new SourceMap.Placed(SourceMap.KIND_GUARD, new int[] { 32 }, 2),
				new SourceMap.Placed(SourceMap.KIND_STMT, new int[] { 32 }, 3)));
		assertEquals(2, r.size());
		assertEquals("guard from", 2, r.get(0).from);
		assertEquals("guard to: through its `end`, not the state's", 5, r.get(0).to);
		assertEquals("stmt from", 3, r.get(1).from);
		assertEquals("stmt to: the unmarked FSM update after it is NOT claimed (it is the action's)", 3, r.get(1).to);
	}

	@Test
	public void aStatementStopsAtTheNextMark() {
		String[] lines = {
				"if (a) begin",
				"  x <= 1;",
				"  y <= 2;",
				"end" };
		List<SourceMap.Region> r = SourceMap.regions(lines, Arrays.asList(
				new SourceMap.Placed(SourceMap.KIND_STMT, new int[] { 10 }, 1),
				new SourceMap.Placed(SourceMap.KIND_STMT, new int[] { 11 }, 2),
				new SourceMap.Placed(SourceMap.KIND_STMT, new int[] { 12 }, 3)));
		assertEquals("the `if` keeps its own line only: its body has marks", 1, r.get(0).to);
		assertEquals(2, r.get(1).from);
		assertEquals(2, r.get(1).to);
		assertEquals("the last statement does not take the `end`", 3, r.get(2).to);
	}

	/** The mark sits above the source comment printed before the statement: the statement is in. */
	@Test
	public void aStatementRegionTakesItsCommentAndItsLine() {
		String[] lines = {
				"if (valid) begin // line 73",
				"  // Read the buffer once.",
				"  data <= din;",
				"  FSM <= startBit;",
				"end" };
		List<SourceMap.Region> r = SourceMap.regions(lines, Arrays.asList(
				new SourceMap.Placed(SourceMap.KIND_STMT, new int[] { 73 }, 2)));
		assertEquals(2, r.get(0).from);
		assertEquals("through `data <= din;`, not the unmarked FSM update after it", 3, r.get(0).to);
	}

	@Test
	public void aBodyRegionRunsUntilTheIndentDrops() {
		String[] lines = {
				"    when s_a =>",
				"      -- line 28",
				"      tx <= '1';",
				"      FSM <= s_b;",
				"",
				"    when s_b =>" };
		List<SourceMap.Region> r = SourceMap.regions(lines, Arrays.asList(
				new SourceMap.Placed(SourceMap.KIND_BODY, new int[] { 28 }, 2)));
		assertEquals(2, r.get(0).from);
		assertEquals("through the FSM update, not the blank line", 4, r.get(0).to);
	}

	@Test
	public void closersAreRecognised() {
		for (String s : new String[] { "end", "endcase", "end if;", "end loop;", "end case;", "end // x" }) {
			assertTrue(s, SourceMap.closes(s));
		}
		for (String s : new String[] { "end else begin", "end else if (x) begin", "else", "elsif a then" }) {
			assertFalse(s, SourceMap.closes(s));
		}
	}

	// ---- the generated files ------------------------------------------------------------------

	/**
	 * Verilog: every module of the fixture is byte-identical with the map on; `tx.write(data[0])`
	 * (38) maps to its own line. `data >>= 1` (39) has lost its line in the passes
	 * (StoreOnceTransformation), so its HDL maps to the whole loop action, 36..39 --
	 * the map says less, never something wrong.
	 */
	@Test
	public void verilogIsUnchangedAndMapsStatements() throws Exception {
		Map<String, String[]> both = printTwice(verilogGenerator, "verilog", "v");
		String task = FIXTURE + "_txTask.v";
		String v = both.get(task)[0];
		JsonObject map = JsonParser.parseString(both.get(task)[1]).getAsJsonObject();

		assertEquals("verilog", map.get("language").getAsString());
		assertTrue("the source is the fixture: " + map.get("source"),
				map.get("source").getAsString().endsWith("NoiseFree.cg"));
		assertEquals("the map hashes the HDL written", sha256(v), map.get("hdlSha256").getAsString());

		assertCovers(map, lineOf(v, "data >> 1"), new int[] { 36, 37, 38, 39 }, v);
		int bit = lineOf(v, "data[0]");
		assertCovers(map, bit, new int[] { 38 }, v);
		int setup = lineOf(v, "tx <= 1'b1");
		assertCovers(map, setup, new int[] { 28 }, v);
	}

	@Test
	public void vhdlIsUnchangedAndMapsStatements() throws Exception {
		Map<String, String[]> both = printTwice(vhdlGenerator, "vhdl", "vhd");
		String task = FIXTURE + "_txTask.vhd";
		String h = both.get(task)[0];
		JsonObject map = JsonParser.parseString(both.get(task)[1]).getAsJsonObject();

		assertEquals("vhdl", map.get("language").getAsString());
		assertEquals(sha256(h), map.get("hdlSha256").getAsString());
		assertCovers(map, lineOf(h, "shift_right(data, 1)"), new int[] { 36, 37, 38, 39 }, h);
		assertCovers(map, lineOf(h, "data(0)"), new int[] { 38 }, h);
	}

	/**
	 * Compiles the fixture once, transforms each entity once, prints it with the map off and then
	 * on, and asserts the HDL is identical. Returns, per HDL path, {hdl, map json}.
	 */
	private Map<String, String[]> printTwice(ICodeGenerator gen, String lang, String ext) throws Exception {
		Module module = getModule(FIXTURE + ".cg");
		assertOk(module);
		getInjector().getInstance(IGenerator.class).doGenerate(module.eResource(), access);
		Resource ir = resourceSet.getResource(access.getURI(FIXTURE + ".ir"), true);
		Entity top = (Entity) ir.getContents().get(0);
		gen.setOutputFolder(outputPath);
		gen.prepare(top);
		List<Entity> entities = new ArrayList<Entity>();
		for (Entity e : DpnFactory.eINSTANCE.collectEntities(top)) {
			entities.add(e);
		}
		for (Entity e : entities) {
			gen.transform(e);
		}

		Map<String, String[]> result = new LinkedHashMap<>();
		for (Entity e : entities) {
			// the output folder outlives a run: a map left by an earlier one must not pass for a new one
			Files.deleteIfExists(Paths.get(outputPath, SourceMap.mapPath(lang, e.getName().replace('.', '/') + "."
					+ ext)));
		}
		try {
			gen.setSourceMaps(false);
			for (Entity e : entities) {
				gen.print(e);
			}
			Map<String, String> off = new LinkedHashMap<>();
			for (Entity e : entities) {
				String rel = e.getName().replace('.', '/') + "." + ext;
				off.put(rel, read(lang + "-gen/" + rel));
				assertFalse("no map without asking: " + rel,
						Files.exists(Paths.get(outputPath, SourceMap.mapPath(lang, rel))));
			}

			gen.setSourceMaps(true);
			for (Entity e : entities) {
				gen.print(e);
			}
			for (Map.Entry<String, String> o : off.entrySet()) {
				String on = read(lang + "-gen/" + o.getKey());
				assertEquals("HDL changed with the source map on: " + o.getKey(), o.getValue(), on);
				for (char c = '\u001C'; c <= '\u001F'; c++) {
					assertEquals("a mark left in " + o.getKey(), -1, on.indexOf(c));
				}
				String json = read(SourceMap.mapPath(lang, o.getKey()));
				result.put(o.getKey(), new String[] { on, json });
			}
		} finally {
			gen.setSourceMaps(false);
		}
		assertTrue("fixture sanity: the task was printed", result.containsKey(FIXTURE + "_txTask." + ext));
		return result;
	}

	/** The innermost region holding HDL line {@code hdl} names exactly C⏚ lines {@code cg}. */
	private static void assertCovers(JsonObject map, int hdl, int[] cg, String text) {
		JsonObject best = null;
		for (JsonElement el : map.getAsJsonArray("regions")) {
			JsonObject r = el.getAsJsonObject();
			JsonArray span = r.getAsJsonArray("hdl");
			int from = span.get(0).getAsInt();
			int to = span.get(1).getAsInt();
			if (from <= hdl && hdl <= to) {
				if (best == null || to - from < best.getAsJsonArray("hdl").get(1).getAsInt()
						- best.getAsJsonArray("hdl").get(0).getAsInt()) {
					best = r;
				}
			}
		}
		assertNotNull("no region holds HDL line " + hdl + "\n" + map + "\n" + text, best);
		List<Integer> lines = new ArrayList<>();
		best.getAsJsonArray("cg").forEach(e -> lines.add(e.getAsInt()));
		assertEquals("HDL line " + hdl + " maps to " + lines + ", not " + Arrays.toString(cg) + "\n" + map + "\n"
				+ text,
				Arrays.toString(cg), lines.toString());
	}

	private static int lineOf(String text, String needle) {
		String[] lines = text.split("\n", -1);
		for (int i = 0; i < lines.length; i++) {
			if (lines[i].contains(needle)) {
				return i + 1;
			}
		}
		throw new AssertionError("fixture sanity: no line holds `" + needle + "`:\n" + text);
	}

	private String read(String relative) throws Exception {
		return new String(Files.readAllBytes(Paths.get(outputPath, relative)), StandardCharsets.UTF_8);
	}

	private static String sha256(String text) throws Exception {
		byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
		StringBuilder sb = new StringBuilder();
		for (byte b : d) {
			sb.append(String.format("%02x", b));
		}
		return sb.toString();
	}
}
