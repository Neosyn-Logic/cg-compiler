/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import com.neosyn.cg.cg.CgEntity;
import org.eclipse.emf.common.util.URI;

/** Holds information about a Cx entity: its specialised name and the URI of the corresponding IR resource. */
public class EntityInfo {

	private final CgEntity cxEntity;

	private final String name;

	private final boolean specialized;

	private final URI uri;

	/**
	 * Creates the info.
	 *
	 * @param cxEntity
	 *            the source entity
	 * @param name
	 *            the name of the IR entity
	 * @param uri
	 *            the URI of the IR resource
	 * @param specialized
	 *            whether the entity is specialised for one instance
	 */
	public EntityInfo(CgEntity cxEntity, String name, URI uri, boolean specialized) {
		this.cxEntity = cxEntity;
		this.name = name;
		this.uri = uri;
		this.specialized = specialized;
	}

	/** Returns the source entity. */
	public CgEntity getCxEntity() {
		return cxEntity;
	}

	/** Returns the name of the IR entity. */
	public String getName() {
		return name;
	}

	/** Returns the URI of the IR resource; null for an unresolved proxy entity. */
	public URI getURI() {
		return uri;
	}

	/** Returns whether the entity is specialised for one instance. */
	public boolean isSpecialized() {
		return specialized;
	}

	@Override
	public String toString() {
		return name + " " + uri;
	}

}
