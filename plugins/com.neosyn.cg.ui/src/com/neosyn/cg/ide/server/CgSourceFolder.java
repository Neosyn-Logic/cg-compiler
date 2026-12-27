/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.util.IFileSystemScanner;
import org.eclipse.xtext.workspace.FileProjectConfig;
import org.eclipse.xtext.workspace.FileSourceFolder;

/**
 * An editor source folder that indexes exactly the {@code .cg} files the CLI compiles for the same
 * folder: {@link ServerUtils#walkCgUris}, the one walk generate, generate-ir and simulate share
 * Xtext's stock folder indexed every file below it, so the editor reported errors in
 * files the CLI never compiles: stale copies outside a {@code src/}-marked root's {@code src/}
 * (the {@code build/} copies of a project, shown as "also defined" on the copy AND on the original), and
 * files in hidden folders.
 *
 * <p>{@link #contains} is unchanged, so a stray file the user opens still belongs to its project.
 * If the walk fails, the stock scan is used, so indexing is never worse than stock Xtext.</p>
 */
public class CgSourceFolder extends FileSourceFolder {

	/** Creates the source folder {@code name} of the project {@code parent}. */
	public CgSourceFolder(FileProjectConfig parent, String name) {
		super(parent, name);
	}

	@Override
	public List<URI> getAllResources(IFileSystemScanner scanner) {
		URI folder = getPath();
		try {
			Path base = Paths.get(folder.toFileString());
			Path real = CgSourceSet.realPath(base.toString());
			List<URI> uris = new ArrayList<>();
			// The folder's URI ends in '/' (an empty last segment); appending after it would give
			// .../UART//src/..., a second spelling of every file, so the opened document became a
			// second resource beside its indexed copy.
			URI dir = folder.hasTrailingPathSeparator() ? folder.trimSegments(1) : folder;
			for (String uri : ServerUtils.walkCgUris(base)) {
				// Keep Xtext's URI spelling for this folder (the walk answers with real paths):
				// the folder's URI plus the file's path below the folder.
				Path file = Paths.get(java.net.URI.create(uri));
				Path rel = real.relativize(file);
				String[] segs = new String[rel.getNameCount()];
				for (int i = 0; i < segs.length; i++) {
					segs[i] = URI.encodeSegment(rel.getName(i).toString(), false);
				}
				URI u = dir.appendSegments(segs);
				uris.add(u);
			}
			return uris;
		} catch (Exception | LinkageError e) {
			System.err.println("[CgLanguageServer] " + folder + ": the CLI file walk failed (" + e
					+ "); indexing every file below it");
			return super.getAllResources(scanner);
		}
	}
}
