/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation.properties;

import com.google.gson.JsonElement;

/** Reports errors and warnings caused by a JSON element. */
public interface IJsonErrorHandler {

	/**
	 * Adds an error message caused by the given JSON element.
	 *
	 * @param element
	 *            the JSON element
	 * @param message
	 *            a message
	 */
	void addError(JsonElement element, String message);

	/**
	 * Adds an error carrying an issue code, so that it can block a build (see
	 * {@code ValidationHelper.BLOCKING_ISSUE_CODES}).
	 */
	default void addError(JsonElement element, String message, String code) {
		addError(element, message);
	}

	/**
	 * Adds a warning caused by the given JSON element: it never blocks, and is a warning to every reader,
	 * including one that validates the resource directly.
	 */
	default void addWarning(JsonElement element, String message) {
		addError(element, message);
	}

	/** Adds a warning that carries an issue code, so a tool can match it. */
	default void addWarning(JsonElement element, String message, String code) {
		addWarning(element, message);
	}

}
