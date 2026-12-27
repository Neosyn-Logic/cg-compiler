/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.core;

import com.google.common.collect.ImmutableSet;
import java.util.Locale;
import java.util.Set;

/**
 * The reserved words of the two HDL targets, in ONE place: the backends' Namer renames a name
 * found here (a port {@code edge} becomes {@code edge_v} in Verilog), and the validator warns
 * about a PORT found here, so the warning can never disagree with the rename.
 * Verilog is case-sensitive; VHDL is not ({@link #isVhdl(String)} folds case, as the Namer does).
 */
public final class HdlKeywords {

	/** Verilog-2001 (+ SystemVerilog) reserved words, case-sensitive. */
	public static final Set<String> VERILOG = ImmutableSet.of("always", "and", "assign", "automatic",
			"begin", "bit", "buf", "bufif0", "bufif1", "byte", "case", "casex", "casez", "cell",
			"cmos", "config", "deassign", "default", "defparam", "design", "disable", "edge",
			"else", "end", "endcase", "endconfig", "endfunction", "endgenerate", "endmodule",
			"endprimitive", "endspecify", "endtable", "endtask", "event", "for", "force", "forever",
			"fork", "function", "generate", "genvar", "highz0", "highz1", "if", "ifnone", "initial",
			"instance", "inout", "input", "integer", "join", "large", "liblist", "localparam",
			"macromodule", "medium", "module", "nand", "negedge", "nmos", "nor", "not",
			"noshowcancelled", "notif0", "notif1", "or", "output", "parameter", "pmos", "posedge",
			"primitive", "pull0", "pull1", "pulldown", "pullup", "pulsestyle_onevent",
			"pulsestyle_ondetect", "rcmos", "real", "realtime", "reg", "release", "repeat", "rnmos",
			"rpmos", "rtran", "rtranif0", "rtranif1", "scalared", "signed", "showcancelled",
			"small", "specify", "specparam", "strength", "strong0", "strong1", "supply0", "supply1",
			"table", "task", "time", "tran", "tranif0", "tranif1", "tri", "tri0", "tri1", "triand",
			"trior", "trireg", "type", "unsigned", "use", "vectored", "wait", "wand", "weak0",
			"weak1", "while", "wire", "wor", "xnor", "xor",
			// SystemVerilog reserved keywords (commonly used as identifiers that cause conflicts)
			"assert", "assume", "before", "bind", "bins", "binsof", "break", "chandle", "checker",
			"class", "clocking", "constraint", "context", "continue", "cover", "covergroup",
			"coverpoint", "cross", "dist", "do", "endchecker", "endclass", "endclocking",
			"endgroup", "endinterface", "endpackage", "endprogram", "endproperty", "endsequence",
			"enum", "eventually", "expect", "export", "extends", "extern", "final", "first_match",
			"foreach", "forkjoin", "global", "iff", "ignore_bins", "illegal_bins", "implements",
			"implies", "import", "inside", "interface", "intersect", "join_any", "join_none",
			"let", "local", "logic", "longint", "matches", "modport", "new", "nexttime", "null",
			"package", "packed", "priority", "program", "property", "protected", "pure", "rand",
			"randc", "randcase", "randsequence", "ref", "reject_on", "return", "s_always",
			"s_eventually", "s_nexttime", "s_until", "s_until_with", "sequence", "shortint",
			"shortreal", "solve", "static", "string", "strong", "struct", "super", "sync_accept_on",
			"sync_reject_on", "tagged", "this", "throughout", "timeprecision", "timeunit", "typedef",
			"union", "unique", "unique0", "until", "until_with", "untyped", "var", "virtual", "void",
			"wait_order", "weak", "wildcard", "with", "within");

	/**
	 * VHDL-2008 reserved words (IEEE 1076-2008 15.10), lower case (VHDL is case-insensitive). The backend writes
	 * VHDL-2008, which adds the PSL words and a few more to VHDL-93's list: without them a state array
	 * {@code sequence} would become {@code signal sequence} and a port {@code release} would keep its name,
	 * and GHDL --std=08 would refuse both files ("an identifier is expected instead of 'sequence'").
	 */
	public static final Set<String> VHDL = ImmutableSet.of("abs", "access", "after", "alias", "all",
			"and", "architecture", "array", "assert", "attribute", "begin", "block", "body",
			"buffer", "bus", "case", "component", "configuration", "constant", "disconnect",
			"downto", "else", "elsif", "end", "entity", "exit", "file", "for", "function",
			"generate", "generic", "group", "guarded", "if", "impure", "in", "inertial", "inout",
			"is", "label", "library", "linkage", "literal", "loop", "map", "mod", "nand", "new",
			"next", "nor", "not", "null", "of", "on", "open", "or", "others", "out", "package",
			"port", "postponed", "procedure", "process", "pure", "range", "record", "register",
			"reject", "rem", "report", "resize", "return", "rol", "ror", "select", "severity",
			"signal", "shared", "sla", "sll", "sra", "srl", "subtype", "then", "to", "transport",
			"type", "unaffected", "units", "until", "use", "variable", "wait", "when", "while",
			"with", "xnor", "xor",
			// VHDL-2008 additions (PSL and the rest); GHDL --std=08 refuses all but three of them
			// as a name (assume_guarantee, fairness, strong), the standard reserves them all
			"assume", "assume_guarantee", "context", "cover", "default", "fairness", "force",
			"parameter", "property", "protected", "release", "restrict", "restrict_guarantee",
			"sequence", "strong", "vmode", "vprop", "vunit");

	private HdlKeywords() {
	}

	/** Whether {@code name} is a Verilog keyword (case-sensitive, like Verilog). */
	public static boolean isVerilog(String name) {
		return name != null && VERILOG.contains(name);
	}

	/** Whether {@code name} is a VHDL keyword, in any case (VHDL folds case). */
	public static boolean isVhdl(String name) {
		return name != null && VHDL.contains(name.toLowerCase(Locale.ROOT));
	}
}
