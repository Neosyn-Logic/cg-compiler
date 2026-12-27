/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * What the generated HDL needs from the tool that reads it (every file is listed, plus one note).
 *
 * <p>Verilog: a module {@code `include}s its constants file by bare name ({@code "MacPack.v"},
 * {@code "Lfsr_pkg.v"}), which often sits in another folder; without {@code -I <that folder>}
 * iverilog reports "Include file not found" and then a bogus "syntax error" on the line above.
 * VHDL: a unit {@code use}s {@code work.Helper_functions} and its packages, which must be
 * analysed first. Neither was said anywhere, and the files themselves were missing from the
 * "Generated N files" list.
 */
public final class HdlDependencies {

	private static final Pattern INCLUDE = Pattern.compile("^\\s*`include\\s+\"([^\"]+)\"", Pattern.MULTILINE);
	/** A package a VHDL unit uses, or an entity it instantiates: both must be analysed first. */
	private static final Pattern USE_WORK = Pattern.compile(
			"^\\s*use\\s+work\\.(\\w+)\\.all\\s*;|\\bentity\\s+work\\.(\\w+)",
			Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);

	/** The note lines; {@code generatedFiles} gains the needed files it did not list. */
	public static List<String> complete(String targetGenDir, boolean verilog, List<String> generatedFiles) {
		List<String> notes = new ArrayList<>();
		Path root = Paths.get(targetGenDir);
		if (!Files.isDirectory(root)) {
			return notes;
		}
		String ext = verilog ? ".v" : ".vhd";
		Map<String, Path> byName = indexByName(root, ext, verilog);
		if (byName == null) {
			return notes;
		}

		Set<Path> needed = findNeeded(generatedFiles, ext, verilog, byName);
		if (needed.isEmpty()) {
			return notes;
		}
		listMissing(needed, generatedFiles);

		if (verilog) {
			notes.add("Verilog: these modules `include " + names(needed) + " by file name: give your "
					+ "simulator or synthesis tool " + includeFlags(needed) + " (without it, iverilog reports the "
					+ "include missing and then a syntax error on the line above it).");
		} else {
			inAnalysisOrder(generatedFiles);
			notes.add("VHDL: the .vhd files are listed in analysis order (each after the packages it uses "
					+ "and the entities it instantiates): analyse them in that order, e.g. "
					+ "ghdl -a --std=08 <the files, in the order listed>.");
		}
		return notes;
	}

	/** Maps each HDL file name under {@code root} to its path; null when the folder cannot be read. */
	private static Map<String, Path> indexByName(Path root, String ext, boolean verilog) {
		Map<String, Path> byName = new HashMap<>();
		try (Stream<Path> walk = Files.walk(root)) {
			walk.filter(p -> p.toString().endsWith(ext) && Files.isRegularFile(p))
					.forEach(p -> byName.putIfAbsent(key(p.getFileName().toString(), verilog), p));
		} catch (IOException e) {
			return null;
		}
		return byName;
	}

	/** Follows the includes (Verilog) or {@code use work} clauses (VHDL) of the generated files, transitively. */
	private static Set<Path> findNeeded(List<String> generatedFiles, String ext, boolean verilog,
			Map<String, Path> byName) {
		Pattern pattern = verilog ? INCLUDE : USE_WORK;
		Set<Path> needed = new LinkedHashSet<>();
		List<Path> todo = new ArrayList<>();
		for (String file : generatedFiles) {
			if (file.endsWith(ext)) {
				todo.add(Paths.get(file));
			}
		}
		Set<Path> seen = new LinkedHashSet<>(todo);
		while (!todo.isEmpty()) {
			Path file = todo.remove(0);
			String text;
			try {
				text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
			} catch (IOException e) {
				continue;
			}
			Matcher matcher = pattern.matcher(text);
			while (matcher.find()) {
				String name = verilog ? Paths.get(matcher.group(1)).getFileName().toString()
						: vhdlUnit(matcher) + ".vhd";
				Path dep = byName.get(key(name, verilog));
				if (dep != null && needed.add(dep) && seen.add(dep)) {
					todo.add(dep); // a package may use another
				}
			}
		}
		return needed;
	}

	/** Adds the needed files that {@code generatedFiles} does not list yet. */
	private static void listMissing(Set<Path> needed, List<String> generatedFiles) {
		Set<String> listed = new LinkedHashSet<>();
		for (String file : generatedFiles) {
			listed.add(Paths.get(file).toAbsolutePath().normalize().toString());
		}
		for (Path dep : needed) {
			if (listed.add(dep.toAbsolutePath().normalize().toString())) {
				generatedFiles.add(dep.toString());
			}
		}
	}

	/** Returns the {@code -I <folder>} flags a Verilog tool needs to find the included files. */
	private static String includeFlags(Set<Path> needed) {
		Set<String> dirs = new TreeSet<>();
		for (Path dep : needed) {
			dirs.add(dep.getParent().toString());
		}
		StringBuilder flags = new StringBuilder();
		for (String dir : dirs) {
			flags.append(flags.length() == 0 ? "" : " ").append("-I ").append(dir);
		}
		return flags.toString();
	}

	private static String vhdlUnit(Matcher m) {
		return m.group(1) != null ? m.group(1) : m.group(2);
	}

	/**
	 * Reorders the .vhd entries of {@code files} so each comes after the files it depends on
	 * (ghdl stops at the first unit it does not know yet, and then blames the next);
	 * otherwise the order is kept. Other files (.sdc) follow, in their own order.
	 */
	private static void inAnalysisOrder(List<String> files) {
		Map<String, String> byUnit = new HashMap<>();
		List<String> vhd = new ArrayList<>();
		List<String> other = new ArrayList<>();
		for (String f : files) {
			if (f.endsWith(".vhd")) {
				vhd.add(f);
				String n = Paths.get(f).getFileName().toString();
				byUnit.putIfAbsent(n.substring(0, n.length() - 4).toLowerCase(Locale.ROOT), f);
			} else {
				other.add(f);
			}
		}
		Set<String> done = new LinkedHashSet<>();
		Set<String> visiting = new java.util.HashSet<>();
		for (String f : vhd) {
			visit(f, byUnit, done, visiting);
		}
		files.clear();
		files.addAll(done);
		files.addAll(other);
	}

	private static void visit(String f, Map<String, String> byUnit, Set<String> done, Set<String> visiting) {
		if (done.contains(f) || !visiting.add(f)) {
			return; // done, or a cycle (not legal VHDL): keep going rather than loop
		}
		try {
			Matcher m = USE_WORK.matcher(new String(Files.readAllBytes(Paths.get(f)), StandardCharsets.UTF_8));
			while (m.find()) {
				String dep = byUnit.get(vhdlUnit(m).toLowerCase(Locale.ROOT));
				if (dep != null && !dep.equals(f)) {
					visit(dep, byUnit, done, visiting);
				}
			}
		} catch (IOException e) {
			// unreadable: it keeps its place
		}
		visiting.remove(f);
		done.add(f);
	}

	private static String names(Set<Path> files) {
		Set<String> n = new TreeSet<>();
		for (Path p : files) {
			n.add(p.getFileName().toString());
		}
		return String.join(", ", n);
	}

	/** VHDL names are case-insensitive; a Verilog include names the file exactly. */
	private static String key(String fileName, boolean verilog) {
		return verilog ? fileName : fileName.toLowerCase(Locale.ROOT);
	}

	private HdlDependencies() {
	}
}
