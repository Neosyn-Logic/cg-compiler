/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import org.antlr.runtime.RecognitionException;
import org.eclipse.xtext.parser.antlr.ISyntaxErrorMessageProvider.IParserErrorContext;

/** One syntax error under analysis: the parser's exception, its default text, and the offending token. */
final class SyntaxErrorSite {
	final IParserErrorContext context;
	final RecognitionException exc;
	final String defaultMessage;
	final String offending;

	SyntaxErrorSite(IParserErrorContext context) {
		this.context = context;
		this.exc = context.getRecognitionException();
		this.defaultMessage = context.getDefaultMessage();
		this.offending = exc != null && exc.token != null ? exc.token.getText() : null;
	}

	/** True when the parser's own text starts with {@code prefix}. */
	boolean saysStartsWith(String prefix) {
		return defaultMessage != null && defaultMessage.startsWith(prefix);
	}
}
