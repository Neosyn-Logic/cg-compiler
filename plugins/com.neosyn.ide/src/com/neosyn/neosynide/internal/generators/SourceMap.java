/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;

/**
 * Source map from a generated HDL file back to the C⏚ lines it came from (the VS Code "Show
 * Generated HDL for This Line" command reads it). Off unless a generator turns it on for one
 * module ({@link #start()} ... {@link #stop()}); off, every method here returns its input unchanged,
 * so the printers produce exactly what they produced before.
 *
 * <p>On, the printers drop a <em>mark</em> where a statement or an action starts. A mark is a run
 * of the control characters U+001C..U+001F: {@code \u001E}, the mark's id in binary ({@code \u001C}
 * = 0, {@code \u001D} = 1), {@code \u001F}. Java counts all four as whitespace -- {@link String#trim}
 * strips them and Xtend's {@code newLineIfNotEmpty} treats a line holding only marks as empty -- so
 * the template engine lays the text out exactly as it would without them. {@link #extract} then
 * removes every mark and records the HDL line it sat on. The HDL written is the stripped text.
 *
 * <p>Regions. A mark gives the line a construct STARTS on; where it ends comes from the
 * indentation, which every printer keeps:
 * <ul>
 * <li>{@code guard} (an action printed under its guard -- {@code if (...) begin}, {@code if ... then},
 * {@code elsif ... then}): the deeper-indented lines after it, plus a closing {@code end} /
 * {@code end if;} at its own indentation;</li>
 * <li>{@code body} (an action printed without a guard): every line at its indentation or deeper,
 * up to the first line indented less;</li>
 * <li>{@code stmt} (one IR statement): like a guard region, but it also stops before the next mark of
 * any kind, so the statements of a block do not swallow each other.</li>
 * </ul>
 */
public final class SourceMap {

	public static final String KIND_GUARD = "guard";
	public static final String KIND_BODY = "body";
	public static final String KIND_STMT = "stmt";

	static final char START = '\u001E';
	static final char END = '\u001F';
	static final char ZERO = '\u001C';
	static final char ONE = '\u001D';

	private static final ThreadLocal<SourceMap> CURRENT = new ThreadLocal<>();

	/** One mark as printed: its kind and the C⏚ lines (1-based, sorted, distinct) it stands for. */
	static final class Mark {
		final String kind;
		final int[] lines;

		Mark(String kind, int[] lines) {
			this.kind = kind;
			this.lines = lines;
		}
	}

	/** A mark found in the text: which one, and the 1-based HDL line it sat on. */
	public static final class Placed {
		public final String kind;
		public final int[] cg;
		public final int hdlLine;

		/** Creates a mark of the given kind, with its Cg source range and HDL line. */
		public Placed(String kind, int[] cg, int hdlLine) {
			this.kind = kind;
			this.cg = cg;
			this.hdlLine = hdlLine;
		}
	}

	/** A finished region: HDL lines [from, to] (1-based, inclusive) came from C⏚ lines {@code cg}. */
	public static final class Region {
		public final String kind;
		public final int from;
		public final int to;
		public final int[] cg;

		Region(String kind, int from, int to, int[] cg) {
			this.kind = kind;
			this.from = from;
			this.to = to;
			this.cg = cg;
		}
	}

	/** The HDL text with every mark removed, and the regions the marks delimit. */
	public static final class Extracted {
		public final String text;
		public final List<Region> regions;

		Extracted(String text, List<Region> regions) {
			this.text = text;
			this.regions = regions;
		}

		/** {@link SourceMap#collapseBlankLines} on the text, with every region moved to match. */
		public Extracted collapseBlankLines() {
			String collapsed = collapse(text);
			int[] map = keptLines(text);
			List<Region> moved = new ArrayList<>(regions.size());
			for (Region r : regions) {
				int from = at(map, r.from - 1) + 1;
				int to = at(map, r.to);
				moved.add(new Region(r.kind, from, Math.max(from, to), r.cg));
			}
			return new Extracted(collapsed, moved);
		}
	}

	/**
	 * Generated HDL with every run of blank lines cut to one, and no spaces left at a line's end: the printers
	 * leave a run wherever a section turned out empty (no wires, no state), and nobody writes four blank lines by hand.
	 */
	public static String collapseBlankLines(CharSequence text) {
		return text == null ? null : collapse(text.toString());
	}

	private static boolean isBlank(String text, int from, int to) {
		for (int i = from; i < to; i++) {
			char c = text.charAt(i);
			if (c != ' ' && c != '\t' && c != '\r') {
				return false;
			}
		}
		return true;
	}

	private static String collapse(String text) {
		StringBuilder out = new StringBuilder(text.length());
		boolean lastBlank = false;
		int start = 0;
		while (start <= text.length()) {
			int nl = text.indexOf('\n', start);
			int end = nl < 0 ? text.length() : nl;
			boolean blank = isBlank(text, start, end);
			if (nl < 0) {
				appendTrimmed(out, text, start, end);
				break;
			}
			if (!(blank && lastBlank)) {
				appendTrimmed(out, text, start, end);
				out.append('\n');
			}
			lastBlank = blank;
			start = nl + 1;
		}
		return out.toString();
	}

	/** The line without the spaces and tabs at its end (a line break's own '\r' is kept). */
	private static void appendTrimmed(StringBuilder out, String text, int from, int to) {
		boolean cr = to > from && text.charAt(to - 1) == '\r';
		int end = cr ? to - 1 : to;
		while (end > from && (text.charAt(end - 1) == ' ' || text.charAt(end - 1) == '\t')) {
			end--;
		}
		out.append(text, from, end);
		if (cr) {
			out.append('\r');
		}
	}

	/** Returns how many lines of 1..k survive {@link #collapse} at index k (index 0 = 0). */
	private static int[] keptLines(String text) {
		List<Integer> kept = new ArrayList<>();
		kept.add(0);
		boolean lastBlank = false;
		int start = 0;
		int count = 0;
		while (true) {
			int nl = text.indexOf('\n', start);
			int end = nl < 0 ? text.length() : nl;
			boolean blank = isBlank(text, start, end);
			if (!(blank && lastBlank) || nl < 0) {
				count++;
			}
			kept.add(count);
			if (nl < 0) {
				break;
			}
			lastBlank = blank;
			start = nl + 1;
		}
		int[] map = new int[kept.size()];
		for (int i = 0; i < map.length; i++) {
			map[i] = kept.get(i);
		}
		return map;
	}

	private static int at(int[] map, int line) {
		return map[Math.max(0, Math.min(line, map.length - 1))];
	}

	private final List<Mark> marks = new ArrayList<>();

	private SourceMap() {
	}

	/** Turns marking on for this thread until {@link #stop()}. */
	public static SourceMap start() {
		SourceMap map = new SourceMap();
		CURRENT.set(map);
		return map;
	}

	/** Ends the recording that {@link #start} began on this thread. */
	public static void stop() {
		CURRENT.remove();
	}

	/** Returns whether a recording is running on this thread. */
	public static boolean active() {
		return CURRENT.get() != null;
	}

	/**
	 * {@code text} with a statement mark in front when marking is on and {@code obj} is a statement
	 * with a source line; else {@code text} itself.
	 */
	public static CharSequence stmt(EObject obj, CharSequence text) {
		SourceMap map = CURRENT.get();
		if (map == null || text == null) {
			return text;
		}
		int line = lineOf(obj);
		if (line <= 0) {
			return text;
		}
		return map.mark(KIND_STMT, new int[] { line }) + text;
	}

	/** A mark for an action printed under its guard; "" when marking is off or it has no line. */
	public static String guard(Action action) {
		return action(KIND_GUARD, action);
	}

	/** {@link #guard(Action)} for the action that holds {@code procedure}; "" when none does. */
	public static String guard(Procedure procedure) {
		return procedure != null && procedure.eContainer() instanceof Action
				? guard((Action) procedure.eContainer()) : "";
	}

	/** A mark for an action printed without a guard; "" when marking is off or it has no line. */
	public static String body(Action action) {
		return action(KIND_BODY, action);
	}

	/** {@link #body(Action)} for the action that holds {@code procedure}; "" when none does. */
	public static String body(Procedure procedure) {
		return procedure != null && procedure.eContainer() instanceof Action
				? body((Action) procedure.eContainer()) : "";
	}

	private static String action(String kind, Action action) {
		SourceMap map = CURRENT.get();
		if (map == null || action == null) {
			return "";
		}
		int[] lines = linesOf(action);
		return lines.length == 0 ? "" : map.mark(kind, lines);
	}

	private String mark(String kind, int[] lines) {
		int id = marks.size();
		marks.add(new Mark(kind, lines));
		StringBuilder sb = new StringBuilder();
		sb.append(START);
		String bits = Integer.toBinaryString(id);
		for (int i = 0; i < bits.length(); i++) {
			sb.append(bits.charAt(i) == '0' ? ZERO : ONE);
		}
		sb.append(END);
		return sb.toString();
	}

	private static int lineOf(EObject obj) {
		if (obj instanceof Instruction) {
			return ((Instruction) obj).getLineNumber();
		} else if (obj instanceof BlockIf) {
			return ((BlockIf) obj).getLineNumber();
		} else if (obj instanceof BlockWhile) {
			return ((BlockWhile) obj).getLineNumber();
		}
		return 0;
	}

	/**
	 * Every source line an action stands for: the lines the front end recorded on its transition
	 * (reads in the guard included), the first line of its body, and the line of every statement
	 * left in its procedures after the passes.
	 */
	static int[] linesOf(Action action) {
		Set<Integer> lines = new TreeSet<>(transitionLines(action));

		for (Procedure p : new Procedure[] { action.getBody(), action.getCombinational(),
				action.getScheduler() }) {
			if (p == null) {
				continue;
			}
			if (p != action.getScheduler() && p.getLineNumber() > 0) {
				lines.add(p.getLineNumber());
			}
			for (TreeIterator<EObject> it = p.eAllContents(); it.hasNext();) {
				int line = lineOf(it.next());
				if (line > 0) {
					lines.add(line);
				}
			}
		}
		lines.remove(0);

		int[] result = new int[lines.size()];
		int i = 0;
		for (int l : lines) {
			if (l > 0) {
				result[i] = l;
				i++;
			}
		}
		return i == result.length ? result : Arrays.copyOf(result, i);
	}

	/** The lines the front end recorded on the transitions of the action. */
	private static Set<Integer> transitionLines(Action action) {
		Set<Integer> lines = new TreeSet<>();
		EObject container = action.eContainer();
		if (!(container instanceof Actor)) {
			return lines;
		}

		FSM fsm = ((Actor) container).getFsm();
		if (fsm != null) {
			for (Transition t : fsm.getTransitions()) {
				if (t.getAction() == action) {
					lines.addAll(t.getLines());
				}
			}
		}
		return lines;
	}

	/** The index of the END that closes the mark opened at {@code start}, or -1 when it is not well formed. */
	private static int markEnd(CharSequence text, int start) {
		int n = text.length();
		int j = start + 1;
		while (j < n && text.charAt(j) != END) {
			char d = text.charAt(j);
			if (d != ZERO && d != ONE) {
				return -1;
			}
			j++;
		}
		return j < n && j > start + 1 ? j : -1;
	}

	/** The number a mark spells in binary between {@code from} (inclusive) and {@code to} (exclusive). */
	private static int markId(CharSequence text, int from, int to) {
		int id = 0;
		for (int j = from; j < to; j++) {
			id = id * 2 + (text.charAt(j) == ONE ? 1 : 0);
		}
		return id;
	}

	/**
	 * Removes every mark from {@code text} and returns the stripped text with its regions. A run of
	 * mark characters that is not a well-formed mark of this map is removed too, so no control
	 * character can reach a written file.
	 */
	public Extracted extract(CharSequence text) {
		StringBuilder out = new StringBuilder(text.length());
		List<Placed> placed = new ArrayList<>();
		int line = 1;
		int n = text.length();
		for (int i = 0; i < n; i++) {
			char c = text.charAt(i);
			if (c == START) {
				// a stray START (no well-formed mark after it) is dropped
				int end = markEnd(text, i);
				int id = end < 0 ? -1 : markId(text, i + 1, end);
				if (end >= 0 && id < marks.size()) {
					Mark m = marks.get(id);
					placed.add(new Placed(m.kind, m.lines, line));
					i = end; // skip through END
				}
				continue;
			}
			if (c == END || c == ZERO || c == ONE) {
				continue;
			}
			if (c == '\n') {
				line++;
			}
			out.append(c);
		}
		String stripped = out.toString();
		return new Extracted(stripped, regions(stripped.split("\n", -1), placed));
	}

	/** Regions from the placed marks; see the class comment for the three rules. */
	public static List<Region> regions(String[] lines, List<Placed> placed) {
		return HdlRegions.of(lines, placed);
	}

	/** A line that only closes a block: `end`, `end if;`, `end loop;`, `endcase`, `end case;`. */
	public static boolean closes(String trimmed) {
		return trimmed.matches("(end|endcase|endfunction|end\\s+(if|loop|case|process)\\b[^;]*;|end;)\\s*(//.*|--.*)?");
	}

	/**
	 * The sidecar JSON for one HDL file: {@code language}, the {@code hdl} file name and its SHA-256
	 * (so a reader can tell the map from a file edited or regenerated since), the {@code entity}, the
	 * C⏚ {@code source} file and line it starts on, and the regions ({@code hdl}: [from, to],
	 * 1-based, inclusive; {@code cg}: lines).
	 */
	public static String toJson(String language, String hdlFileName, String hdlText, Entity entity,
			List<Region> regions) {
		JsonObject root = new JsonObject();
		root.addProperty("version", 1);
		root.addProperty("language", language);
		root.addProperty("hdl", hdlFileName);
		root.addProperty("hdlSha256", sha256(hdlText));
		root.addProperty("entity", entity.getName());
		root.addProperty("source", entity.getFileName());
		root.addProperty("entityLine", entity.getLineNumber());
		JsonArray array = new JsonArray();
		for (Region r : regions) {
			JsonObject o = new JsonObject();
			o.addProperty("kind", r.kind);
			JsonArray hdl = new JsonArray();
			hdl.add(r.from);
			hdl.add(r.to);
			o.add("hdl", hdl);
			JsonArray cg = new JsonArray();
			for (int l : r.cg) {
				cg.add(l);
			}
			o.add("cg", cg);
			array.add(o);
		}
		root.add("regions", array);
		Gson gson = new GsonBuilder().disableHtmlEscaping().create();
		return gson.toJson(root) + "\n";
	}

	static String sha256(String text) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
			StringBuilder sb = new StringBuilder();
			for (byte b : digest) {
				sb.append(String.format("%02x", b));
			}
			return sb.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Where the map of {@code hdlPath} (relative to the output folder, `verilog-gen/a/B.v`) goes. */
	public static String mapPath(String language, String hdlRelativeToGen) {
		return HDLMAP_FOLDER + "/" + language + "/" + hdlRelativeToGen + ".map.json";
	}

	/** Names the folder under the output folder where sidecar maps live, outside the {@code <lang>-gen} tree. */
	public static final String HDLMAP_FOLDER = ".hdlmap";
}
