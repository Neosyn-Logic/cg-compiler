/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Turns the marks found in printed HDL into regions: where each construct ends is read from the layout of the
 * lines (indentation, comments, closing keywords), see the class comment of {@link SourceMap}.
 */
final class HdlRegions {

	private HdlRegions() {
	}

	/** Regions from the placed marks; see the class comment for the three rules. */
	static List<SourceMap.Region> of(String[] lines, List<SourceMap.Placed> placed) {
		List<SourceMap.Region> regions = new ArrayList<>();
		for (int k = 0; k < placed.size(); k++) {
			SourceMap.Placed p = placed.get(k);
			int h = p.hdlLine;
			if (h < 1 || h > lines.length) {
				continue;
			}

			int to = SourceMap.KIND_BODY.equals(p.kind) ? bodyEnd(lines, h) : statementEnd(lines, placed, k);
			while (to > h && blank(lines[to - 1])) {
				to--;
			}
			regions.add(new SourceMap.Region(p.kind, h, to, p.cg));
		}
		return Collections.unmodifiableList(withoutDuplicates(regions));
	}

	/** A body region runs while the lines stay at the mark's indent or deeper (blank lines do not end it). */
	private static int bodyEnd(String[] lines, int h) {
		int indent = indent(lines[h - 1]);
		int to = h;
		for (int l = h + 1; l <= lines.length; l++) {
			if (blank(lines[l - 1])) {
				continue;
			}
			if (indent(lines[l - 1]) < indent) {
				break;
			}
			to = l;
		}
		return to;
	}

	/** The last line of a guard or statement region; a statement stops before the next mark below it. */
	private static int statementEnd(String[] lines, List<SourceMap.Placed> placed, int k) {
		SourceMap.Placed p = placed.get(k);
		int h = p.hdlLine;

		// a mark lands above the source comments printed before its statement: the region
		// starts there and its block is the statement's
		int s = h;
		while (s < lines.length && comment(lines[s - 1])) {
			s++;
		}
		int to = blockEnd(lines, s, indent(lines[s - 1]));

		if (SourceMap.KIND_STMT.equals(p.kind)) {
			int next = Integer.MAX_VALUE;
			for (int q = k + 1; q < placed.size(); q++) {
				if (placed.get(q).hdlLine > h) {
					next = placed.get(q).hdlLine;
					break;
				}
			}
			if (next != Integer.MAX_VALUE) {
				to = Math.min(to, next - 1);
			}
		}
		return to;
	}

	/** A statement printed twice on one line (one IR statement split in two) keeps one region. */
	private static List<SourceMap.Region> withoutDuplicates(List<SourceMap.Region> regions) {
		List<SourceMap.Region> unique = new ArrayList<>();
		for (SourceMap.Region r : regions) {
			boolean dup = false;
			for (SourceMap.Region u : unique) {
				if (u.kind.equals(r.kind) && u.from == r.from && u.to == r.to && Arrays.equals(u.cg, r.cg)) {
					dup = true;
					break;
				}
			}
			if (!dup) {
				unique.add(r);
			}
		}
		return unique;
	}

	/** The last line of the block opened on line h: deeper lines, then a closing `end` at h's indent. */
	private static int blockEnd(String[] lines, int h, int indent) {
		int to = h;
		int l = h + 1;
		for (; l <= lines.length; l++) {
			String s = lines[l - 1];
			if (blank(s)) {
				continue;
			}
			if (indent(s) <= indent) {
				break;
			}
			to = l;
		}
		if (l <= lines.length && indent(lines[l - 1]) == indent && SourceMap.closes(lines[l - 1].trim())) {
			to = l;
		}
		return to;
	}

	private static boolean comment(String s) {
		String t = s.trim();
		return t.startsWith("//") || t.startsWith("--");
	}

	private static boolean blank(String s) {
		return s.trim().isEmpty();
	}

	private static int indent(String s) {
		int i = 0;
		while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
			i++;
		}
		return i;
	}
}
