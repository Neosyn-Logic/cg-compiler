/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import java.util.Set;
import java.util.regex.Pattern;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;

/**
 * Reads the token stream around a parser error: the tokens before and after it, and the shape of the
 * statement it sits in. Every method answers null (or -1, or false) when the stream does not say,
 * because a syntax-error hint must say nothing rather than guess.
 */
final class SyntaxErrorTokens {

	/**
	 * Identifier-shaped, i.e. something a user could plausibly have MEANT as a name. Needed because
	 * Xtext counts every literal as a keyword, punctuation included, so "is a grammar keyword" alone
	 * would call `(` and `;` reserved words.
	 */
	private static final Pattern NAME_SHAPED = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	/** Statement keywords: one of them where a member is expected is a statement out of place. */
	private static final Set<String> STATEMENT_KEYWORDS = Set.of("while", "for", "if", "return", "switch", "break",
			"continue", "fence", "idle");

	/** How far from the error a placeholder or a suffixed literal is still looked for. */
	private static final int SCAN_RADIUS = 64;

	/** How far back from a body's `{` its `task` or `network` header is looked for. */
	private static final int HEADER_RADIUS = 40;

	/** Fewest consecutive dots that make a `...` placeholder. */
	private static final int PLACEHOLDER_DOTS = 3;

	private SyntaxErrorTokens() {
	}

	/** True when the text looks like a name (letters, digits and underscores, not starting with a digit). */
	static boolean isNameShaped(String text) {
		return text != null && NAME_SHAPED.matcher(text).matches();
	}

	/** True when a statement can start after this token: `;`, `{` or `}`. */
	static boolean startsAStatement(String before) {
		return ";".equals(before) || "{".equals(before) || "}".equals(before);
	}

	/** The token before the offending one, skipping whitespace and comments; null if unknown. */
	static String previousToken(RecognitionException exc) {
		return previousToken(exc, 1);
	}

	/**
	 * The {@code n}th meaningful token before the offending one (1 = the one just before), skipping
	 * whitespace and comments; null if the stream does not say.
	 */
	static String previousToken(RecognitionException exc, int n) {
		if (exc == null || !(exc.input instanceof TokenStream)) {
			return null;
		}

		TokenStream tokens = (TokenStream) exc.input;
		int left = n;
		try {
			for (int i = exc.index - 1; i >= 0; i--) {
				String trimmed = trimmedText(tokens.get(i));
				if (isMeaningful(trimmed)) {
					left--;
					if (left == 0) {
						return trimmed;
					}
				}
			}
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}

	/** The first meaningful token after the offending one, skipping whitespace and comments; null if unknown. */
	static String nextToken(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream)) {
			return null;
		}

		TokenStream tokens = (TokenStream) exc.input;
		try {
			for (int i = exc.index + 1; i < tokens.size(); i++) {
				String trimmed = trimmedText(tokens.get(i));
				if (isMeaningful(trimmed)) {
					return trimmed;
				}
			}
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}

	private static String trimmedText(Token token) {
		String text = token.getText();
		return text == null ? "" : text.trim();
	}

	private static boolean isMeaningful(String trimmed) {
		return !trimmed.isEmpty() && !trimmed.startsWith("//") && !trimmed.startsWith("/*");
	}

	/** The meaningful token {@code n} places from the offending one (negative = before), or null. */
	static String tokenAt(RecognitionException exc, int n) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}

		TokenStream tokens = (TokenStream) exc.input;
		int step = n < 0 ? -1 : 1;
		int left = Math.abs(n);
		try {
			for (int i = exc.token.getTokenIndex() + step; i >= 0 && i < tokens.size(); i += step) {
				Token t = tokens.get(i);
				if (t.getChannel() == Token.DEFAULT_CHANNEL) {
					left--;
					if (left == 0) {
						return t.getText();
					}
				}
			}
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}

	/** The next two tokens on the default channel after the offending one, or null. */
	private static Token[] nextTwo(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}

		TokenStream tokens = (TokenStream) exc.input;
		Token[] next = new Token[2];
		int found = 0;
		try {
			for (int i = exc.token.getTokenIndex() + 1; i < tokens.size() && found < next.length; i++) {
				Token t = tokens.get(i);
				if (t.getChannel() == Token.DEFAULT_CHANNEL) {
					next[found] = t;
					found++;
				}
			}
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
		return found == next.length ? next : null;
	}

	/** {@code task|network|bundle Name {} where a member was expected: an unclosed body before it. */
	static boolean startsADeclaration(RecognitionException exc, String token) {
		if (!"task".equals(token) && !"network".equals(token) && !"bundle".equals(token)) {
			return false;
		}

		Token[] next = nextTwo(exc);
		return next != null && isNameShaped(next[0].getText()) && "{".equals(next[1].getText());
	}

	/** The name of the declaration found by {@link #startsADeclaration}. */
	static String nextName(RecognitionException exc) {
		return nextTwo(exc)[0].getText();
	}

	/**
	 * A number immediately followed by a C/Java suffix (`123L`, `0xFFu`) in the statement around the
	 * error -- the same line as the offending token -- or null.
	 */
	static String suffixedLiteral(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}

		TokenStream tokens = (TokenStream) exc.input;
		int line = exc.token.getLine();
		try {
			int from = Math.max(0, exc.index - SCAN_RADIUS);
			int to = Math.min(tokens.size() - 1, exc.index + SCAN_RADIUS);
			for (int i = from; i < to; i++) {
				Token number = tokens.get(i);
				Token next = tokens.get(i + 1);
				if (isSuffixedNumber(number, next, line)) {
					return number.getText() + next.getText();
				}
			}
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}

	private static boolean isSuffixedNumber(Token number, Token next, int line) {
		boolean onLine = number.getLine() == line && next.getLine() == line;
		if (!onLine || number.getText() == null || next.getText() == null) {
			return false;
		}

		boolean adjacent = number.getCharPositionInLine() + number.getText().length() == next.getCharPositionInLine();
		return adjacent && number.getText().matches("[0-9][0-9_]*|0[xX][0-9a-fA-F_]+")
				&& next.getText().matches("[lLuU]{1,3}");
	}

	/**
	 * The line of the `...` placeholder this syntax error belongs to, or -1: three or more dots written
	 * together (the lexer reads `..` + `.`) on the error's line, else the LAST one on an earlier line. A
	 * comment or a string is not on the default channel / is one token, so `// ...` and `"..."` do not
	 * count, nor does a `..` range. A `...` before a `}` lets recovery eat that `}`, and the 1-2 errors
	 * that follow, lines later, are about the placeholder too.
	 */
	static int ellipsisLine(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null || exc.token.getLine() <= 0) {
			return -1;
		}

		TokenStream tokens = (TokenStream) exc.input;
		int line = exc.token.getLine();
		int at = exc.token.getTokenIndex() >= 0 ? exc.token.getTokenIndex() : exc.index;
		int found = -1;
		try {
			int to = Math.min(tokens.size() - 1, at + SCAN_RADIUS);
			int dots = 0;
			Token last = null;
			for (int i = 0; i <= to; i++) {
				Token t = tokens.get(i);
				if (t.getChannel() != Token.DEFAULT_CHANNEL) {
					continue;
				}
				if (t.getLine() > line) {
					break;
				}

				dots = runOfDots(t, last, dots);
				if (dots >= PLACEHOLDER_DOTS) {
					if (t.getLine() == line) {
						return line; // on the error's own line: that placeholder, whatever came before
					}
					if (i <= at) {
						found = t.getLine();
					}
				}
				last = t;
			}
		} catch (RuntimeException e) {
			return found; // an index the stream does not hold: say nothing rather than guess
		}
		return found;
	}

	/** The length of the run of adjacent dots that ends at {@code t}; 0 when {@code t} is not dots. */
	private static int runOfDots(Token t, Token last, int dotsBefore) {
		String text = t.getText();
		boolean dot = ".".equals(text) || "..".equals(text);
		if (!dot) {
			return 0;
		}

		boolean adjacent = last != null && last.getLine() == t.getLine()
				&& last.getCharPositionInLine() + last.getText().length() == t.getCharPositionInLine();
		return (adjacent && dotsBefore > 0 ? dotsBefore : 0) + text.length();
	}

	/**
	 * "task" or "network" when the offending token stands DIRECTLY in that body (where members go, not
	 * inside a function or a block), else null. Found from the token stream: back to the innermost
	 * unclosed `{`, then back from it to the `task`/`network` keyword of its header, with no `;`, `{`,
	 * `}`, `(` or `)` in between (a function, `if`, `for` or `while` body has `)` there).
	 */
	static String enclosingBody(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}

		TokenStream tokens = (TokenStream) exc.input;
		int at = exc.token.getTokenIndex() >= 0 ? exc.token.getTokenIndex() : exc.index;
		try {
			int open = innermostUnclosedBrace(tokens, at);
			return headerKeyword(tokens, open);
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
	}

	/** The index of the innermost `{` still open at {@code at}, or -1. */
	private static int innermostUnclosedBrace(TokenStream tokens, int at) {
		int depth = 0;
		for (int i = at - 1; i >= 0; i--) {
			Token t = tokens.get(i);
			if (t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}
			if ("}".equals(t.getText())) {
				depth++;
			} else if ("{".equals(t.getText())) {
				if (depth == 0) {
					return i;
				}
				depth--;
			}
		}
		return -1;
	}

	/** "task" or "network" when it opens the body whose `{` is at {@code open}; null when something else does. */
	private static String headerKeyword(TokenStream tokens, int open) {
		for (int i = open - 1; i >= 0 && i >= open - HEADER_RADIUS; i--) {
			Token t = tokens.get(i);
			if (t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}
			String text = t.getText();
			if ("task".equals(text) || "network".equals(text)) {
				return text;
			}
			if (isHeaderBreaker(text)) {
				return null;
			}
		}
		return null;
	}

	/** A token that cannot sit between a body's header keyword and its `{`. */
	private static boolean isHeaderBreaker(String text) {
		return ";".equals(text) || "{".equals(text) || "}".equals(text) || "(".equals(text) || ")".equals(text)
				|| "struct".equals(text) || "enum".equals(text) || "bundle".equals(text)
				|| "properties".equals(text);
	}

	/**
	 * A STATEMENT written straight into a task or network body. Either a statement keyword at the start
	 * of a statement (`while (1) {`, `for (...)`, `return;`), or a bare `name = ...;` / `name.f(...);`
	 * whose name starts the statement (the error lands on the `=` / `.`).
	 */
	static boolean statementAtMemberLevel(RecognitionException exc) {
		String token = exc == null || exc.token == null ? null : exc.token.getText();
		if (token == null) {
			return false;
		}

		// A statement starts after `;`, `{` or `}`; a keyword after a type is a declared name (`u8 while;`).
		if (STATEMENT_KEYWORDS.contains(token)) {
			return startsAStatement(tokenAt(exc, -1));
		}
		if ("=".equals(token) || ".".equals(token)) {
			String name = tokenAt(exc, -1);
			return isNameShaped(name) && startsAStatement(tokenAt(exc, -2));
		}
		return false;
	}

	/** True for a statement keyword such as {@code while} or {@code return}. */
	static boolean isStatementKeyword(String token) {
		return STATEMENT_KEYWORDS.contains(token);
	}

	/**
	 * `int<32>[N] A = ...;` / `i32[4] A;`: the array size written after the TYPE, as in Java or C#. C⏚
	 * puts it after the NAME (`int<32> A[N]`, in a bundle too). The parser stops at the `[` with the
	 * bare "no viable alternative at input '['". Returns the corrected declaration (`int<32> A[N]`), or
	 * null when the shape is not exactly type, `[..]`, name, then `=` / `;` / `,`.
	 */
	static String sizeAfterType(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}

		TokenStream tokens = (TokenStream) exc.input;
		try {
			int at = exc.token.getTokenIndex();
			String type = typeBefore(tokens, at);
			if (type == null) {
				return null;
			}

			Dimensions dims = dimensionsFrom(tokens, at);
			if (dims == null) {
				return null;
			}

			String name = null;
			String after = null;
			for (int k = dims.next(); k < tokens.size() && (name == null || after == null); k++) {
				Token t = tokens.get(k);
				if (t.getChannel() != Token.DEFAULT_CHANNEL) {
					continue;
				}
				if (name == null) {
					name = t.getText();
				} else {
					after = t.getText();
				}
			}

			boolean endsDeclaration = "=".equals(after) || ";".equals(after) || ",".equals(after);
			if (!isNameShaped(name) || !endsDeclaration) {
				return null;
			}
			return type + " " + name + dims.text();
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
	}

	/** The `[N][M]` after the offending `[`, and the index of the token after its closing `]`. */
	private record Dimensions(String text, int next) {
	}

	/** The type written just before the `[`, as text, or null when it is not a type. */
	private static String typeBefore(TokenStream tokens, int at) {
		int i = at - 1;
		while (i >= 0 && tokens.get(i).getChannel() != Token.DEFAULT_CHANNEL) {
			i--;
		}
		if (i < 0) {
			return null;
		}

		String last = tokens.get(i).getText();
		if (">".equals(last)) {
			return genericType(tokens, i);
		}
		if (last.matches("[iu][1-9][0-9]*|int|uint|char|uchar|short|ushort|long|ulong|bool|float")) {
			return last;
		}
		return null;
	}

	/** {@code int<32>} and its signed/unsigned variants, ending at the `>` at index {@code close}. */
	private static String genericType(TokenStream tokens, int close) {
		int open = close;
		while (open >= 0 && !"<".equals(tokens.get(open).getText())) {
			open--;
		}
		if (open < 1) {
			return null;
		}

		String word = tokens.get(open - 1).getText();
		if (!word.matches("int|uint|signed|unsigned")) {
			return null;
		}

		StringBuilder type = new StringBuilder();
		for (int k = open - 1; k <= close; k++) {
			if (tokens.get(k).getChannel() == Token.DEFAULT_CHANNEL) {
				type.append(tokens.get(k).getText());
			}
		}
		return type.toString();
	}

	/** Reads the bracketed dimensions starting at {@code at}; null when a `;` or `=` comes first. */
	private static Dimensions dimensionsFrom(TokenStream tokens, int at) {
		StringBuilder dims = new StringBuilder();
		int depth = 0;
		int k = at;
		for (; k < tokens.size(); k++) {
			Token t = tokens.get(k);
			if (t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}
			dims.append(t.getText());
			if ("[".equals(t.getText())) {
				depth++;
			} else if ("]".equals(t.getText())) {
				depth--;
				if (depth == 0) {
					break;
				}
			} else if (";".equals(t.getText()) || "=".equals(t.getText())) {
				return null;
			}
		}
		return new Dimensions(dims.toString(), k + 1);
	}
}
