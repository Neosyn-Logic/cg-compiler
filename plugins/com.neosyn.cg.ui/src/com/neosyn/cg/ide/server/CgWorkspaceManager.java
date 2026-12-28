/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.ide.server.Document;
import org.eclipse.xtext.ide.server.WorkspaceManager;

/** The workspace manager, able to copy the texts of the open documents from any thread. */
public class CgWorkspaceManager extends WorkspaceManager {

	@Override
	protected Map<URI, Document> createOpenDocuments() {
		return new ConcurrentHashMap<>();
	}

	/** The text of every open document, as it is now. */
	public Map<URI, String> openTexts() {
		Map<URI, String> texts = new HashMap<>();
		getOpenDocuments().forEach((uri, document) -> texts.put(uri, document.getContents()));
		return texts;
	}
}
