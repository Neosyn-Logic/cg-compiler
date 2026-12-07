/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.URI;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.xtext.ide.server.MultiRootWorkspaceConfigFactory;
import org.eclipse.xtext.workspace.FileProjectConfig;
import org.eclipse.xtext.workspace.FileSourceFolder;
import org.eclipse.xtext.workspace.IProjectConfig;
import org.eclipse.xtext.workspace.IWorkspaceConfig;

/**
 * Workspace config factory that makes the EDITOR's Xtext linker resolve
 * cross-project imports declared via {@code cg.deps} — e.g. a SoC project that
 * {@code import}s {@code com.neosyn.intel8088.CPU} from a sibling project
 * directory. Without this the editor reports
 * "Couldn't resolve reference to Named 'com.neosyn.intel8088.CPU'" even though
 * the CLI build path (simulate/generate) already resolves it.
 *
 * <p>Each project's transitive {@code cg.deps} roots
 * ({@link ServerUtils#resolveSourceRoots(String)}) are added as extra SOURCE
 * FOLDERS of that SAME project (not as separate projects). One project means one
 * index container, so the dependency's {@code .cg} files are mutually visible to
 * the importing project's resources — matching what the flat CLI resource set
 * already does. Adding them as separate projects would NOT work: Xtext scopes
 * cross-resource visibility per project container, and {@code FileProjectConfig}
 * has no inter-project dependency declaration.</p>
 *
 * <p>Every source folder, the project's own and each dependency root, is a {@link CgSourceFolder}:
 * it indexes the files {@link ServerUtils#walkCgUris} gives the CLI for that folder, not every file
 * below it (Plane #250).</p>
 *
 * <p>Failure to augment leaves the stock (workspace-folders-only) config intact,
 * so this can never make base indexing worse than stock Xtext.</p>
 */
public class CgWorkspaceConfigFactory extends MultiRootWorkspaceConfigFactory {

	@Override
	public IWorkspaceConfig getWorkspaceConfig(List<WorkspaceFolder> workspaceFolders) {
		IWorkspaceConfig config = super.getWorkspaceConfig(workspaceFolders);
		try {
			for (IProjectConfig pc : config.getProjects()) {
				if (pc instanceof FileProjectConfig) {
					useCliFileSet((FileProjectConfig) pc);
					addDepSourceFolders((FileProjectConfig) pc);
				}
			}
		} catch (Exception | LinkageError e) {
			System.err.println("[CgLanguageServer] cg.deps editor indexing disabled (" + e + ")");
		}
		return config;
	}

	/**
	 * Replaces the project's stock source folders with {@link CgSourceFolder}s of the same names, so
	 * the editor indexes exactly the files the CLI compiles (Plane #250).
	 */
	private void useCliFileSet(FileProjectConfig project) {
		Set<FileSourceFolder> folders = project.getSourceFolders();
		List<String> names = new ArrayList<>();
		for (FileSourceFolder f : folders) {
			if (!(f instanceof CgSourceFolder)) {
				names.add(f.getName());
			}
		}
		folders.removeIf(f -> !(f instanceof CgSourceFolder));
		for (String name : names) {
			folders.add(new CgSourceFolder(project, name));
		}
	}

	/**
	 * Adds each transitive {@code cg.deps} dependency root of the given project as
	 * an extra absolute-path source folder of that project.
	 */
	private void addDepSourceFolders(FileProjectConfig project) {
		URI base = project.getPath();
		if (base == null || !base.isFile()) {
			return;
		}
		String root = base.toFileString();
		// resolveSourceRoots returns [primary, dep1, dep2, ...] (primary first);
		// the primary is already the project's own "." source folder.
		List<String> roots = ServerUtils.resolveSourceRoots(root);
		for (int i = 1; i < roots.size(); i++) {
			String dep = roots.get(i);
			// An absolute path resolves to itself against the project base, so the
			// source folder points at the sibling dependency project directory.
			project.getSourceFolders().add(new CgSourceFolder(project, dep));
			System.err.println("[CgLanguageServer] cg.deps: indexing dependency root "
					+ dep + " into project " + project.getName());
		}
	}
}
