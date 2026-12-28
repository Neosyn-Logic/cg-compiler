/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.URIHandlerImpl;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.resource.XtextResourceSet;

/**
 * The sources of one generation, simulation or view: a resource set of its own, which reads a file that
 * was open in the editor from the text it had when the request arrived, and any other file from disk. The
 * editor's edits change the editor's resources only, so they cannot reach a running compile.
 */
final class CompileSnapshot {

	private CompileSnapshot() {
	}

	/** Returns a new resource set over {@code openTexts}, parsing C⏚ with {@code factory}. */
	static XtextResourceSet resourceSet(XtextResourceSet resourceSet, IResourceFactory factory,
			Map<URI, String> openTexts) {
		Map<String, byte[]> texts = new HashMap<>();
		openTexts.forEach((uri, text) -> texts.put(key(uri), text.getBytes(Charset.defaultCharset())));
		resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap().put("cg", factory);
		resourceSet.addLoadOption(XtextResource.OPTION_RESOLVE_ALL, Boolean.TRUE);
		resourceSet.getURIConverter().getURIHandlers().add(0, new URIHandlerImpl() {
			@Override
			public boolean canHandle(URI uri) {
				return texts.containsKey(key(uri));
			}

			@Override
			public InputStream createInputStream(URI uri, Map<?, ?> options) throws IOException {
				return new ByteArrayInputStream(texts.get(key(uri)));
			}

			@Override
			public boolean exists(URI uri, Map<?, ?> options) {
				return true;
			}
		});
		return resourceSet;
	}

	/** One name per file, however its URI was written. */
	private static String key(URI uri) {
		return uri.isFile() ? new File(uri.toFileString()).getAbsoluteFile().toPath().normalize().toString()
				: uri.toString();
	}
}
