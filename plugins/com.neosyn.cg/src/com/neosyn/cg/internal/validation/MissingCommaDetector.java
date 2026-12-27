/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_AFTER_MISSING_COMMA;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_MISSING_COMMA;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;
import org.eclipse.xtext.nodemodel.SyntaxErrorMessage;

/**
 * Recognises an array initialiser whose elements are not separated by `,` -- typically a generated
 * table whose lines were joined with a newline instead of ",\n". The parser fails at the first place,
 * then recovers badly and fails again on (nearly) every later line: 2445 diagnostic lines for one
 * 52-line table, plus "The variable null must have an initial value" from the declarations its
 * recovery invented. The FIRST error now names every place at once; each later error inside the same
 * initialiser is marked as its cascade, and the listing drops it (the issue data carries the
 * initialiser's first and last line for that).
 */
class MissingCommaDetector {

	/** How many places a message names before it summarises the rest. */
	private static final int MISSING_COMMAS_LISTED = 5;

	private final Predicate<String> isReservedWord;

	/**
	 * Creates a detector.
	 *
	 * @param isReservedWord tells whether a word is a grammar keyword (so it cannot be a name in an element)
	 */
	MissingCommaDetector(Predicate<String> isReservedWord) {
		this.isReservedWord = isReservedWord;
	}

	/** The message for the error at {@code exc}, or null when this error is not about a missing `,`. */
	SyntaxErrorMessage detect(RecognitionException exc, String defaultMessage) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}

		TokenStream tokens = (TokenStream) exc.input;
		int at = exc.token.getTokenIndex() >= 0 ? exc.token.getTokenIndex() : exc.index;
		try {
			if (at < 0 || at >= tokens.size()) {
				return null;
			}

			int[] init = initialiser(tokens, at);
			if (init == null || at > init[1]) {
				return null;
			}

			List<Token[]> commas = missingCommas(tokens, init);
			if (commas.isEmpty() || commas.get(0)[1].getTokenIndex() > at) {
				return null; // no missing `,` up to here: this error is something else
			}

			String[] lines = { String.valueOf(tokens.get(init[0]).getLine()),
					String.valueOf(tokens.get(init[1]).getLine()) };
			if (commas.get(0)[1].getTokenIndex() < at) {
				return new SyntaxErrorMessage("Syntax error: this follows from the missing `,` "
						+ where(commas.get(0)) + " -- add the `,` and re-check. (Parser: " + defaultMessage + ")",
						SYNTAX_ERROR_AFTER_MISSING_COMMA, lines);
			}
			return firstErrorMessage(commas, lines);
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
	}

	/** The error at the first missing `,`: it names every place at once. */
	private static SyntaxErrorMessage firstErrorMessage(List<Token[]> commas, String[] lines) {
		StringBuilder places = new StringBuilder();
		for (int i = 0; i < commas.size() && i < MISSING_COMMAS_LISTED; i++) {
			places.append(i == 0 ? "" : "; ").append(where(commas.get(i)));
		}
		if (commas.size() > MISSING_COMMAS_LISTED) {
			places.append("; and ").append(commas.size() - MISSING_COMMAS_LISTED)
					.append(" more, the last on line ").append(commas.get(commas.size() - 1)[0].getLine());
		}

		String count = commas.size() == 1 ? "" : " in " + commas.size() + " places";
		return new SyntaxErrorMessage("Syntax error: a `,` is missing between the elements of this array "
				+ "initialiser" + count + ": " + places + ". Separate every two elements with a `,`, at the end "
				+ "of a line too (`1, 2, 3, 4,` then the next line); the last element takes none.",
				SYNTAX_ERROR_MISSING_COMMA, lines);
	}

	/**
	 * The array initialiser the token at {@code at} stands in -- the token indexes of its OUTERMOST `{`
	 * (the one right after `=`) and of the `}` that closes it (the last token of the file if none does)
	 * -- or null. Read from the token stream, not from the parser's state: once a missing `,` has
	 * derailed the parser it has left the initialiser, but the braces have not moved. Every unclosed `{`
	 * between the token and the root must follow `{` or `,` (a row of a 2-D initialiser); an unclosed
	 * `(` or `[`, or a `{` after anything else (a body), is not this.
	 */
	private static int[] initialiser(TokenStream tokens, int at) {
		int root = outermostOpenBrace(tokens, at);
		if (root < 0) {
			return null;
		}
		return new int[] { root, closingIndex(tokens, root) };
	}

	/** The index of the `{` right after `=` that encloses {@code at}, or -1 when it is not in an initialiser. */
	private static int outermostOpenBrace(TokenStream tokens, int at) {
		int depth = 0;
		for (int i = at - 1; i >= 0; i--) {
			Token t = tokens.get(i);
			if (t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}

			String text = t.getText();
			if ("}".equals(text) || ")".equals(text) || "]".equals(text)) {
				depth++;
			} else if ("{".equals(text) || "(".equals(text) || "[".equals(text)) {
				if (depth > 0) {
					depth--;
					continue;
				}
				if (!"{".equals(text)) {
					return -1;
				}

				String before = tokenBefore(tokens, i);
				if ("=".equals(before)) {
					return i;
				}
				if (!"{".equals(before) && !",".equals(before)) {
					return -1;
				}
			}
		}
		return -1;
	}

	/** The text of the default-channel token before index {@code i}, or null. */
	private static String tokenBefore(TokenStream tokens, int i) {
		for (int j = i - 1; j >= 0; j--) {
			if (tokens.get(j).getChannel() == Token.DEFAULT_CHANNEL) {
				return tokens.get(j).getText();
			}
		}
		return null;
	}

	/** The index of the bracket that closes the one opened at {@code root}, or the last token. */
	private static int closingIndex(TokenStream tokens, int root) {
		int depth = 0;
		for (int i = root; i < tokens.size(); i++) {
			Token t = tokens.get(i);
			if (t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}

			String text = t.getText();
			if ("{".equals(text) || "(".equals(text) || "[".equals(text)) {
				depth++;
			} else if ("}".equals(text) || ")".equals(text) || "]".equals(text)) {
				depth--;
				if (depth == 0) {
					return i;
				}
			}
		}
		return tokens.size() - 1;
	}

	private static boolean isLiteral(String text) {
		return text != null && !text.isEmpty() && (Character.isDigit(text.charAt(0)) || text.charAt(0) == '\''
				|| text.charAt(0) == '"');
	}

	private boolean isUnreservedName(String text) {
		return SyntaxErrorTokens.isNameShaped(text) && !isReservedWord.test(text);
	}

	/** A token that can END an initialiser element: a literal, a name, `true`/`false`, `]` or a row's `}`. */
	private boolean endsAnElement(String text) {
		return isLiteral(text) || "]".equals(text) || "}".equals(text) || "true".equals(text)
				|| "false".equals(text) || isUnreservedName(text);
	}

	/**
	 * A token that can START an initialiser element, right after {@code previous}. A `(` after a name
	 * is a call (`f(2)`) and a `-` a subtraction, both legal, so neither counts; nor does anything after
	 * a `)`, which ends a cast (`(u8) 3`).
	 */
	private boolean startsAnElement(String previous, String text) {
		if ("(".equals(text)) {
			return isLiteral(previous) || "}".equals(previous);
		}
		return isLiteral(text) || "{".equals(text) || "!".equals(text) || "~".equals(text) || "true".equals(text)
				|| "false".equals(text) || isUnreservedName(text);
	}

	/**
	 * Every place in the initialiser {@code init} where two elements stand side by side with no `,`
	 * between them, as {token before, token after}, in order. Only at the initialiser's own level
	 * (inside `{ }` rows, never inside `( )` or `[ ]`).
	 */
	private List<Token[]> missingCommas(TokenStream tokens, int[] init) {
		List<Token[]> found = new ArrayList<>();
		Token previous = null;
		int nested = 0;
		for (int i = init[0] + 1; i < init[1]; i++) {
			Token t = tokens.get(i);
			if (t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}

			String text = t.getText();
			boolean sideBySide = nested == 0 && previous != null && endsAnElement(previous.getText())
					&& startsAnElement(previous.getText(), text);
			if (sideBySide) {
				found.add(new Token[] { previous, t });
			}

			if ("(".equals(text) || "[".equals(text)) {
				nested++;
			} else if ((")".equals(text) || "]".equals(text)) && nested > 0) {
				nested--;
			}
			previous = t;
		}
		return found;
	}

	/** "after `4` at the end of line 10" / "between `2` and `3` on line 2". */
	private static String where(Token[] pair) {
		if (pair[0].getLine() != pair[1].getLine()) {
			return "after `" + pair[0].getText() + "` at the end of line " + pair[0].getLine();
		}
		return "between `" + pair[0].getText() + "` and `" + pair[1].getText() + "` on line " + pair[0].getLine();
	}
}
