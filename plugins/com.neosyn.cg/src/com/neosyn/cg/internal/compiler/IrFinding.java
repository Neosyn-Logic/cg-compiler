/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

/**
 * A warning from a check {@link com.neosyn.cg.internal.compiler.passes.IrPassChain} runs on the
 * scheduled actor, with what the editor needs to show it in place: the 1-based line, a code naming
 * the check (its check number), and an optional quick fix. {@link #text} is the line every other
 * reader (CLI, output channel, agent kit) gets: {@code File.cg:line: message}.
 */
public final class IrFinding {

	public final String text;
	public final int line;
	public final String code;
	public final PushWriteOnceFix.Fix fix;

	/**
	 * Creates a finding whose {@link #line} is read from the {@code file:line:} prefix of {@code text}.
	 */
	public IrFinding(String text, String code, PushWriteOnceFix.Fix fix) {
		this.text = text;
		this.code = code;
		this.fix = fix;
		this.line = lineOf(text);
	}

	/** The line of a {@code File.cg:line: message} text, or 1 when it carries none. */
	static int lineOf(String text) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("^[^:\\s]+\\.cg:(\\d+):").matcher(text);
		return m.find() ? Math.max(1, Integer.parseInt(m.group(1))) : 1;
	}

	/** The message without its {@code File.cg:line: } prefix. */
	public String message() {
		return text.replaceFirst("^[^:\\s]+\\.cg:\\d+:\\s*", "");
	}
}
