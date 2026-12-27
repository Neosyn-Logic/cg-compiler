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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Finds the .cg files of the project a request belongs to. */
final class IrSources {

	private IrSources() {
		// Static helpers only.
	}

	/**
	 * Collect every {@code .cg} file URI in the project that owns {@code fileUri}
	 * (project root resolved via {@link ServerUtils#findProjectRoot}, falling
	 * back to the file's directory). Mirrors generateIR's discovery.
	 */
	static List<String> collectProjectCgUris(String fileUri) throws IOException {
		String filePath = ServerUtils.convertUriToPath(fileUri);
		if (filePath == null) {
			return new ArrayList<>();
		}
		Path searchPath = Paths.get(filePath);
		if (!Files.isDirectory(searchPath)) {
			searchPath = searchPath.getParent();
		}
		String projectRoot = ServerUtils.findProjectRoot(filePath);
		Path base = projectRoot != null ? Paths.get(projectRoot) : searchPath;
		if (base == null) {
			return new ArrayList<>();
		}
		return ServerUtils.walkCgUris(base);
	}

	/**
	 * A walk that began BELOW the project root (a loose file's folder, a sub-directory): the walked
	 * files inside the root, then every cg.deps root's files -- an `import` of a sibling project's
	 * package then resolves like an intra-project import.
	 */
	static List<String> subtreeAndDeps(List<String> walked, String projectRoot) {
		Path projectPath = Paths.get(projectRoot);
		List<String> uris = walked.stream()
				.filter(uri -> isInside(uri, projectPath))
				.collect(Collectors.toList());
		List<String> sourceRoots = ServerUtils.resolveSourceRoots(projectRoot);
		if (sourceRoots.size() > 1) {
			List<String> depRoots = new ArrayList<>(sourceRoots.subList(1, sourceRoots.size()));
			for (String depUri : ServerUtils.collectCgUris(depRoots)) {
				if (!uris.contains(depUri)) {
					uris.add(depUri);
				}
			}
			ServerUtils.debugLog("[IR] Added dependency roots: " + depRoots);
		}
		return uris;
	}

	/** Whether the file behind {@code uri} lies under {@code projectPath}. */
	private static boolean isInside(String uri, Path projectPath) {
		String uriPath = ServerUtils.convertUriToPath(uri);
		return uriPath != null && Paths.get(uriPath).startsWith(projectPath);
	}

	/**
	 * Where a FILE target's .cg walk starts: its project root, as generate does. It was the file's
	 * own directory, so a reference into a parent or sibling package never resolved -- 144 of 246
	 * core files failed `generate-ir <file>`, and every save in the editor refilled .ir from that
	 * subtree only. Only a root marked by `.project` or by the file's `src/` ancestor
	 * counts: the package-declaration fallback can name a directory far above a loose file (the
	 * kit's flat temp folder), and walking that is wrong.
	 */
	static Path projectOrParent(Path file) {
		Path parent = file.toAbsolutePath().normalize().getParent();
		String root = ServerUtils.findProjectRoot(file.toString());
		if (root != null) {
			Path projectPath = Paths.get(root).toAbsolutePath().normalize();
			if (Files.exists(projectPath.resolve(".project")) || parent.startsWith(projectPath.resolve("src"))) {
				return projectPath;
			}
		}
		return parent;
	}
}
