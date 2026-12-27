/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Deletes the generated files that nothing uses: unused standard-library modules, or all but one top's tree. */
final class HdlPruner {

	private HdlPruner() {
		// Static helpers only.
	}

	/**
	 * Removes the standard-library files (under {@code <target>-gen/std/}) that the design does
	 * not use. Every entity loaded into the project is printed, the built-in library declarations
	 * included, and printing a built-in copies its RTL -- so every output carried SIX std/ files
	 * even for a design that used none: (c) Neosyn files the customer did not need and could
	 * redistribute by accident (a user report), and noise in every file list.
	 *
	 * <p>A std/ file is kept when its module name appears, as a whole word, in a design file, a
	 * testbench, or another kept std/ file (a FIFO pulls in its RAM). A mention in a comment is ignored; any
	 * other mention KEEPS the file, so a real reference can never be missed.
	 *
	 * <p>A removed file also leaves {@code generatedFiles}: "Success! Generated N files." and the
	 * list under it are read by people and by scripts, and they used to name std/ files that were
	 * no longer on disk.
	 */
	static void pruneUnusedStdFiles(String targetGenDir, String testbenchDir, List<String> generatedFiles) {
		Path gen = Paths.get(targetGenDir);
		Path std = gen.resolve("std");
		if (!Files.isDirectory(std)) {
			return;
		}
		try {
			List<Path> libs = new ArrayList<>();
			List<Path> roots = new ArrayList<>();
			try (Stream<Path> all = Files.walk(gen)) {
				all.filter(Files::isRegularFile).forEach(f -> (f.startsWith(std) ? libs : roots).add(f));
			}
			Path tb = Paths.get(testbenchDir);
			if (Files.isDirectory(tb)) {
				try (Stream<Path> all = Files.walk(tb)) {
					all.filter(Files::isRegularFile).forEach(roots::add);
				}
			}
			Set<Path> kept = referenced(roots, libs);
			for (Path f : libs) {
				if (!kept.contains(f)) {
					Files.deleteIfExists(f);
					Path removed = f.toAbsolutePath().normalize();
					generatedFiles.removeIf(s -> Paths.get(s).toAbsolutePath().normalize().equals(removed));
					ServerUtils.debugLog("[HDL] Unused standard-library file removed: " + f);
				}
			}
			removeEmptyDirs(std, true);
		} catch (IOException e) {
			ServerUtils.debugLog("[HDL] std pruning skipped: " + e.getMessage());
		}
	}

	/**
	 * {@code --top}: keeps the top entity's file and what it uses, as {@link #pruneUnusedStdFiles}
	 * does for std/, and removes every other file THIS run wrote -- never a file it did not write,
	 * since the output directory defaults to the project root. A testbench stays when its entity
	 * does. The dropped files also leave {@code generatedFiles}.
	 */
	static void pruneToTop(String targetGenDir, String extension, String topName, List<String> written,
			List<String> generatedFiles) {
		Path gen = Paths.get(targetGenDir);
		try {
			List<Path> candidates = new ArrayList<>();
			for (String name : written) {
				Path f = gen.resolve(name.replace('.', File.separatorChar) + "." + extension);
				if (Files.isRegularFile(f)) {
					candidates.add(f);
				}
			}
			Path std = gen.resolve("std");
			if (Files.isDirectory(std)) {
				try (Stream<Path> all = Files.walk(std)) {
					all.filter(Files::isRegularFile).filter(f -> !candidates.contains(f)).forEach(candidates::add);
				}
			}
			Path top = gen.resolve(topName.replace('.', File.separatorChar) + "." + extension);
			Set<Path> kept = referenced(Collections.singletonList(top), candidates);
			kept.add(top);
			Set<String> keptModules = new HashSet<>();
			for (Path f : kept) {
				keptModules.add(moduleName(f));
			}
			for (Path f : candidates) {
				if (!kept.contains(f)) {
					Files.deleteIfExists(f);
				}
			}
			// testbenches (<Entity>.tb.<ext>) follow their entity
			for (Iterator<String> it = generatedFiles.iterator(); it.hasNext();) {
				Path f = Paths.get(it.next());
				String module = moduleName(f);
				if (module.endsWith(".tb")) {
					module = module.substring(0, module.length() - 3);
				}
				if (!keptModules.contains(module)) {
					Files.deleteIfExists(f);
					it.remove();
				}
			}
			removeEmptyDirs(gen, false);
		} catch (IOException e) {
			ServerUtils.debugLog("[HDL] top pruning skipped: " + e.getMessage());
		}
	}

	/**
	 * The candidates whose module name appears as a whole word in a root or in another referenced
	 * candidate (a FIFO pulls in its RAM). A mention in a comment is ignored; any other
	 * mention KEEPS the file, so a real reference is never missed. Module name = file name, as both back ends emit it.
	 */
	private static Set<Path> referenced(List<Path> roots, List<Path> candidates) throws IOException {
		Map<String, List<Path>> byModule = new HashMap<>();
		for (Path f : candidates) {
			byModule.computeIfAbsent(moduleName(f), k -> new ArrayList<>()).add(f);
		}
		Set<Path> kept = new HashSet<>();
		Set<String> seen = new HashSet<>();
		Deque<Path> todo = new ArrayDeque<>(roots);
		while (!todo.isEmpty()) {
			Path next = todo.pop();
			if (!Files.isRegularFile(next)) {
				continue;
			}
			String text = stripComments(new String(Files.readAllBytes(next), StandardCharsets.UTF_8),
					next.getFileName().toString());
			for (Map.Entry<String, List<Path>> e : byModule.entrySet()) {
				if (!seen.contains(e.getKey())
						&& Pattern.compile("\\b" + Pattern.quote(e.getKey()) + "\\b")
								.matcher(text).find()) {
					seen.add(e.getKey());
					kept.addAll(e.getValue());
					todo.addAll(e.getValue());          // a kept file may need others
				}
			}
		}
		return kept;
	}

	/**
	 * The HDL text without its comments (Verilog {@code //} and block comments, VHDL {@code --}), so a header
	 * line such as {@code Source : Inc.cg} does not keep the file Inc. Anything that is not a comment
	 * stays, so a real reference is still found.
	 */
	static String stripComments(String text, String fileName) {
		boolean vhdl = fileName.endsWith(".vhd") || fileName.endsWith(".vhdl");
		return text.replaceAll(vhdl ? "--[^\\r\\n]*" : "(?s)/\\*.*?\\*/|//[^\\r\\n]*", " ");
	}

	private static String moduleName(Path f) {
		return f.getFileName().toString().replaceFirst("\\.[^.]+$", "");
	}

	/** Deletes the directory when nothing is in it; a directory that cannot be read or deleted is left. */
	private static void deleteIfEmpty(Path directory) {
		try (Stream<Path> inside = Files.list(directory)) {
			if (!inside.findAny().isPresent()) {
				Files.delete(directory);
			}
		} catch (IOException ignored) {
			// leave it
		}
	}

	/** Drops now-empty directories under the given one, deepest first, and itself if asked. */
	private static void removeEmptyDirs(Path root, boolean itself) throws IOException {
		try (Stream<Path> dirs = Files.walk(root)) {
			dirs.filter(Files::isDirectory).filter(d -> itself || !d.equals(root))
					.sorted(Comparator.reverseOrder())
					.forEach(HdlPruner::deleteIfEmpty);
		}
	}
}
