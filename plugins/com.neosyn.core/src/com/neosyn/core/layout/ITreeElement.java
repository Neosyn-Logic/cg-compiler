/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.core.layout;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IAdaptable;

/**
 * This interface defines an element of a project tree.
 * 
 */
public interface ITreeElement extends IAdaptable {

	/**
	 * Returns the name shown in the tree.
	 *
	 * @return the name
	 */
	String getName();

	/**
	 * Returns the resource behind this element.
	 *
	 * @return the resource
	 */
	IResource getResource();

	/**
	 * Returns whether this element is a package.
	 *
	 * @return {@code true} for a package
	 */
	boolean isPackage();

	/**
	 * Returns whether this element is a source folder.
	 *
	 * @return {@code true} for a source folder
	 */
	boolean isSourceFolder();

}
