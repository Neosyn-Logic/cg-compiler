/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.neosyn.cg.cg.Module;
import java.util.List;
import org.eclipse.emf.ecore.resource.Resource.Diagnostic;
import org.eclipse.xtext.testing.util.ParseHelper;

/** Shared fixture and assertions of the syntax-error test classes, which all read messages the same way. */
final class SyntaxErrorChecks {

	/** A task whose loop body is the {@code BODY} marker, to be replaced by the statement under test. */
	static final String TASK = "task T {\n    in stream u8 a;\n    out stream u8 b;\n"
			+ "    void loop() {\n        u8 v = a.read();\n        BODY\n        b.write(v);\n    }\n}\n";

	private SyntaxErrorChecks() {
	}

	/** The messages of all diagnostics, in one string, each followed by a separator. */
	static String messagesOf(List<Diagnostic> errors) {
		StringBuilder sb = new StringBuilder();
		for (Diagnostic d : errors) {
			sb.append(d.getMessage()).append(" | ");
		}
		return sb.toString();
	}

	/** Asserts that parsing {@code source} reports every fragment in its error messages. */
	static void assertMessage(ParseHelper<Module> parseHelper, String source, String... fragments)
			throws Exception {
		String messages = messagesOf(parseHelper.parse(source).eResource().getErrors());
		for (String fragment : fragments) {
			assertTrue("expected `" + fragment + "` in: " + messages, messages.contains(fragment));
		}
	}

	/** Asserts that {@code source} is a syntax error whose messages do not contain the fragment. */
	static void assertNotMessage(ParseHelper<Module> parseHelper, String source, String fragment)
			throws Exception {
		String messages = messagesOf(parseHelper.parse(source).eResource().getErrors());
		assertFalse("fixture sanity: it is a syntax error", messages.isEmpty());
		assertFalse("`" + fragment + "` must not appear in: " + messages, messages.contains(fragment));
	}
}
