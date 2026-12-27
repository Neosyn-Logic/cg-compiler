/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * Where the checks split out of {@link CgValidator} send their messages: the validator's own
 * {@code error} and {@code warning}, so de-duplication and {@code cg-allow} apply to them too.
 */
interface CheckReporter {

	/** Reports an error on {@code source}. */
	void error(String message, EObject source, EStructuralFeature feature, int index, String code);

	/** Reports a warning on {@code source}. */
	void warning(String message, EObject source, EStructuralFeature feature, int index, String code);
}
