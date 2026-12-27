/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal;

import org.eclipse.emf.common.notify.Adapter;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.ecore.EObject;

/**
 * This class defines an adapter that records the original object from which a copy is made.
 */
public class CopyOf extends AdapterImpl implements Adapter {

	/**
	 * If the given object is a copy of an original object (it has a CopyOf adapter), returns the
	 * original object. Otherwise, returns the given object.
	 * 
	 * @param object
	 *            an EObject
	 * @return another EObject if the one given was a copy, or <code>object</code> itself otherwise
	 */
	public static final <T extends EObject> T getOriginal(T object) {
		for (Adapter adapter : object.eAdapters()) {
			if (adapter instanceof CopyOf) {
				CopyOf copyOf = (CopyOf) adapter;

				@SuppressWarnings("unchecked")
				T original = (T) copyOf.getOriginal();
				return original;
			}
		}
		return object;
	}

	private final EObject original;

	/**
	 * Records the original of {@code object}. The object is often a copy itself, so the original is looked up
	 * first: that avoids a long chain of copies and keeps {@link #getOriginal(EObject)} from recursing.
	 *
	 * @param object the object a copy is made of
	 */
	public CopyOf(EObject object) {
		this.original = getOriginal(object);
	}

	/**
	 * Returns the original object.
	 *
	 * @return the object the copy was made from
	 */
	public EObject getOriginal() {
		return original;
	}

}
