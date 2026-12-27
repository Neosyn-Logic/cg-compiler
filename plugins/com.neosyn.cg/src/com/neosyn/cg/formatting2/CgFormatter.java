/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.formatting2;

import org.eclipse.xtext.formatting2.AbstractFormatter2;
import org.eclipse.xtext.formatting2.IFormattableDocument;

/**
 * Formatting description for the language: nothing is formatted yet.
 *
 * <p>See <a href="http://www.eclipse.org/Xtext/documentation/latest/xtext.html#formatting">the Xtext
 * documentation</a> on how and when to use it.
 */
public class CgFormatter extends AbstractFormatter2 {

	@Override
	public void format(Object obj, IFormattableDocument document) {
		// Left as is: the editor formats through the default whitespace rules.
	}
}
