/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import com.google.inject.Inject;
import com.neosyn.cg.instantiation.IInstantiator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.ide.server.BuildManager;
import org.eclipse.xtext.ide.server.WorkspaceManager;
import org.eclipse.xtext.naming.QualifiedName;
import org.eclipse.xtext.resource.IEObjectDescription;
import org.eclipse.xtext.resource.IResourceDescription;
import org.eclipse.xtext.resource.IResourceDescriptions;
import org.eclipse.xtext.util.CancelIndicator;

/**
 * Starts every build of the editor from an empty instantiator, so its diagnostics are those of a fresh
 * server on the same text.
 *
 * <p>The instantiator brings itself up to date one module at a time and never forgets: the networks
 * since deleted or closed stayed, and it finds the old version of an entity by URI and position. A task
 * then got only the instances of a test bench that was gone, and lost its warnings. Once per build,
 * not per validated file: one edit can re-validate dozens of files.
 *
 * <p>A file that no longer names a task, in an open file, also rebuilds that open file: the warnings that
 * instantiating it silenced or changed come back at once, not at its next edit.
 *
 * <p>This is the editor's own instantiator. Generate, simulate and the views use another one (see
 * {@link CgLanguageServerImpl}), so a build neither waits for them nor changes what they read.
 */
public class CgBuildManager extends BuildManager {

	@Inject
	private IInstantiator instantiator;

	private WorkspaceManager workspaceManager;

	@Override
	public void setWorkspaceManager(WorkspaceManager manager) {
		super.setWorkspaceManager(manager);
		this.workspaceManager = manager;
	}

	@Override
	protected List<IResourceDescription.Delta> internalBuild(CancelIndicator cancelIndicator) {
		instantiator.clearData();
		List<IResourceDescription.Delta> deltas = super.internalBuild(cancelIndicator);
		List<URI> released = releasedFiles(deltas);
		if (released.isEmpty()) {
			return deltas;
		}
		submit(released, List.of());
		instantiator.clearData();
		List<IResourceDescription.Delta> all = new ArrayList<>(deltas);
		all.addAll(super.internalBuild(cancelIndicator));
		return all;
	}

	/** The open files, not just built, that define a name one of the built files has stopped using. */
	private List<URI> releasedFiles(List<IResourceDescription.Delta> deltas) {
		Set<QualifiedName> dropped = droppedNames(deltas);
		List<URI> released = new ArrayList<>();
		if (dropped.isEmpty() || !(workspaceManager instanceof CgWorkspaceManager manager)) {
			return released;
		}
		Set<URI> built = new HashSet<>();
		deltas.forEach(delta -> built.add(delta.getUri()));
		IResourceDescriptions index = manager.getIndex();
		for (URI uri : manager.openTexts().keySet()) {
			IResourceDescription description = built.contains(uri) ? null : index.getResourceDescription(uri);
			if (description != null && exportsOneOf(description, dropped)) {
				released.add(uri);
			}
		}
		return released;
	}

	private static Set<QualifiedName> droppedNames(List<IResourceDescription.Delta> deltas) {
		Set<QualifiedName> dropped = new HashSet<>();
		for (IResourceDescription.Delta delta : deltas) {
			if (delta.getOld() != null) {
				Set<QualifiedName> names = importedNames(delta.getOld());
				if (delta.getNew() != null) {
					names.removeAll(importedNames(delta.getNew()));
				}
				dropped.addAll(names);
			}
		}
		return dropped;
	}

	private static Set<QualifiedName> importedNames(IResourceDescription description) {
		Set<QualifiedName> names = new HashSet<>();
		description.getImportedNames().forEach(name -> names.add(name.toLowerCase()));
		return names;
	}

	private static boolean exportsOneOf(IResourceDescription description, Set<QualifiedName> names) {
		for (IEObjectDescription exported : description.getExportedObjects()) {
			if (names.contains(exported.getQualifiedName().toLowerCase())) {
				return true;
			}
		}
		return false;
	}

}
