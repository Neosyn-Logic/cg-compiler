/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

/**
 * Keys a caller may put in the validation context (the map handed to the Diagnostician) to tell the
 * {@code @Check}s what only the caller knows. Absent, every check behaves as it always did.
 */
public final class ValidationContextKeys {

	private ValidationContextKeys() {
	}

	/**
	 * A {@code java.util.function.Predicate<org.eclipse.emf.common.util.URI>} answering true for a file the
	 * build does NOT compile: a stale copy outside a src-only project's {@code src/}, a file in a hidden
	 * folder. Only the editor sets it: it indexes every document the user opens, the CLI only the files it
	 * compiles. A definition in such a file does not clash with the compiled one ("also defined").
	 */
	public static final String NOT_COMPILED = "com.neosyn.cg.validation.notCompiled";
}
