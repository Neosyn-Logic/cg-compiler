/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ARRAY_BRACE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_LITERAL_SUFFIX;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_AFTER_ELLIPSIS;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ELLIPSIS;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_STATEMENT_OUTSIDE_FUNCTION;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_MISSING_COMMA;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_AFTER_MISSING_COMMA;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_RESERVED_WORD;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_IMPORT_ORDER;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ARRAY_DIMS_HERE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_CONST_AFTER_TYPE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_DO_WHILE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ASSIGN_IN_CONDITION;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_FOREIGN_BLOCK;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_GENERIC_BRACKETS;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_CONST_NEEDS_TYPE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_EMPTY_ANGLE_BRACKETS;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_SIZEOF_TYPE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_SINGLE_QUOTE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_TOP_LEVEL_DECL;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_UNCLOSED_BODY;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.antlr.runtime.NoViableAltException;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.AbstractRule;
import org.eclipse.xtext.Keyword;
import org.eclipse.xtext.RuleCall;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.SyntaxErrorMessage;
import org.eclipse.xtext.GrammarUtil;
import org.eclipse.xtext.parser.antlr.SyntaxErrorMessageProvider;
import org.eclipse.xtext.IGrammarAccess;

import com.google.inject.Inject;

/**
 * This class provides custom messages for syntax error messages.
 * 
 */
public class CgSyntaxErrorMessageProvider extends SyntaxErrorMessageProvider {

	/**
	 * The offending token, as ANTLR quotes it in "mismatched input 'x'" and
	 * "no viable alternative at input 'x'".
	 */
	private static final Pattern OFFENDING_TOKEN = Pattern.compile("input '([^']*)'");

	/**
	 * Identifier-shaped, i.e. something a user could plausibly have MEANT as a name.
	 * Needed because Xtext counts every literal as a keyword, punctuation included, so
	 * "is a grammar keyword" alone would call `(` and `;` reserved words.
	 */
	private static final Pattern NAME_SHAPED = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	@Inject
	private IGrammarAccess grammarAccess;

	private Set<String> keywords;

	/** The keywords the grammar's `VarName` rule also accepts as names (Redesign #7). */
	private Set<String> contextualWords;

	/**
	 * Derived from the LIVE grammar rather than hard-coded, so the list cannot drift as
	 * keywords are added. There is no reserved-word list published anywhere the user can
	 * read, which is precisely why the bare token in the default message is not enough to
	 * act on.
	 */
	private boolean isReservedWord(String token) {
		if (token == null || !NAME_SHAPED.matcher(token).matches()) {
			return false;
		}
		if (keywords == null) {
			keywords = GrammarUtil.getAllKeywords(grammarAccess.getGrammar());
		}
		return keywords.contains(token);
	}

	/**
	 * A CONTEXTUAL keyword (Redesign #7): one the grammar also takes as a name -- `in`, `out`,
	 * `sync`, `ready`, `ack` -- read from the keyword alternatives of the LIVE `VarName` rule, like
	 * {@link #isReservedWord}, so the two cannot drift apart. Such a word failing to parse is NOT a
	 * reserved-word error, and "cannot be used as a name -- rename it" would be false.
	 */
	private boolean isContextualWord(String token) {
		if (token == null) {
			return false;
		}
		if (contextualWords == null) {
			Set<String> words = new HashSet<>();
			AbstractRule name = GrammarUtil.findRuleForName(grammarAccess.getGrammar(), "VarName");
			if (name != null) {
				for (Keyword k : GrammarUtil.containedKeywords(name)) {
					words.add(k.getValue());
				}
			}
			contextualWords = words;
		}
		return contextualWords.contains(token);
	}

	/** The token before the offending one, skipping whitespace and comments; null if unknown. */
	private static String previousToken(RecognitionException exc) {
		return previousToken(exc, 1);
	}

	/**
	 * The {@code n}th meaningful token before the offending one (1 = the one just before),
	 * skipping whitespace and comments; null if the stream does not say.
	 */
	private static String previousToken(RecognitionException exc, int n) {
		if (exc == null || !(exc.input instanceof TokenStream)) {
			return null;
		}
		TokenStream tokens = (TokenStream) exc.input;
		try {
			for (int i = exc.index - 1; i >= 0; i--) {
				String text = tokens.get(i).getText();
				String t = text == null ? "" : text.trim();
				if (!t.isEmpty() && !t.startsWith("//") && !t.startsWith("/*") && --n == 0) {
					return t;
				}
			}
		} catch (RuntimeException e) {
			// an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}


	/** The first meaningful token after the offending one, skipping whitespace and comments; null if the stream does not say. */
	private static String nextToken(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream)) {
			return null;
		}
		TokenStream tokens = (TokenStream) exc.input;
		try {
			for (int i = exc.index + 1; i < tokens.size(); i++) {
				String text = tokens.get(i).getText();
				String t = text == null ? "" : text.trim();
				if (!t.isEmpty() && !t.startsWith("//") && !t.startsWith("/*")) {
					return t;
				}
			}
		} catch (RuntimeException e) {
			// an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}

	/**
	 * A number immediately followed by a C/Java suffix (`123L`, `0xFFu`) in the statement
	 * around the error -- the same line as the offending token -- or null.
	 */
	private static String suffixedLiteral(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}
		TokenStream tokens = (TokenStream) exc.input;
		int line = exc.token.getLine();
		try {
			int from = Math.max(0, exc.index - 64);
			int to = Math.min(tokens.size() - 1, exc.index + 64);
			for (int i = from; i < to; i++) {
				Token number = tokens.get(i);
				Token next = tokens.get(i + 1);
				if (number.getLine() != line || next.getLine() != line || number.getText() == null
						|| next.getText() == null) {
					continue;
				}
				boolean adjacent = number.getCharPositionInLine() + number.getText().length()
						== next.getCharPositionInLine();
				if (adjacent && number.getText().matches("[0-9][0-9_]*|0[xX][0-9a-fA-F_]+")
						&& next.getText().matches("[lLuU]{1,3}")) {
					return number.getText() + next.getText();
				}
			}
		} catch (RuntimeException e) {
			// an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}

	/**
	 * The line of the `...` placeholder this syntax error belongs to, or -1: three or more dots
	 * written together (the lexer reads `..` + `.`) on the error's line, else the LAST one on an
	 * earlier line. A comment or a string is not on the default channel / is one token, so `// ...`
	 * and `"..."` do not count, nor does a `..` range. T264: a `...` before a `}` lets recovery eat
	 * that `}`, and the 1-2 errors that follow, lines later, are about the placeholder too.
	 */
	private static int ellipsisLine(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null || exc.token.getLine() <= 0) {
			return -1;
		}
		TokenStream tokens = (TokenStream) exc.input;
		int line = exc.token.getLine();
		int at = exc.token.getTokenIndex() >= 0 ? exc.token.getTokenIndex() : exc.index;
		int found = -1;
		try {
			int to = Math.min(tokens.size() - 1, at + 64);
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
				String text = t.getText();
				boolean dot = ".".equals(text) || "..".equals(text);
				boolean adjacent = last != null && last.getLine() == t.getLine()
						&& last.getCharPositionInLine() + last.getText().length() == t.getCharPositionInLine();
				dots = dot ? (adjacent && dots > 0 ? dots : 0) + text.length() : 0;
				if (dots >= 3) {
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
			// an index the stream does not hold: say nothing rather than guess
		}
		return found;
	}

	/** Statement keywords: one of them where a member is expected is a statement out of place (T263). */
	private static final java.util.Set<String> STATEMENT_KEYWORDS = new java.util.HashSet<>(java.util.Arrays.asList(
			"while", "for", "if", "return", "switch", "break", "continue", "fence", "idle"));

	/**
	 * "task" or "network" when the offending token stands DIRECTLY in that body (where members go,
	 * not inside a function or a block), else null. T263: found from the token stream -- back to the
	 * innermost unclosed `{`, then back from it to the `task`/`network` keyword of its header, with
	 * no `;`, `{`, `}`, `(` or `)` in between (a function, `if`, `for` or `while` body has `)` there).
	 */
	private static String enclosingBody(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}
		TokenStream tokens = (TokenStream) exc.input;
		int at = exc.token.getTokenIndex() >= 0 ? exc.token.getTokenIndex() : exc.index;
		try {
			int depth = 0;
			int open = -1;
			for (int i = at - 1; i >= 0; i--) {
				Token t = tokens.get(i);
				if (t.getChannel() != Token.DEFAULT_CHANNEL) {
					continue;
				}
				if ("}".equals(t.getText())) {
					depth++;
				} else if ("{".equals(t.getText())) {
					if (depth == 0) {
						open = i;
						break;
					}
					depth--;
				}
			}
			for (int i = open - 1; i >= 0 && i >= open - 40; i--) {
				Token t = tokens.get(i);
				if (t.getChannel() != Token.DEFAULT_CHANNEL) {
					continue;
				}
				String text = t.getText();
				if ("task".equals(text) || "network".equals(text)) {
					return text;
				}
				if (";".equals(text) || "{".equals(text) || "}".equals(text) || "(".equals(text) || ")".equals(text)
						|| "struct".equals(text) || "enum".equals(text) || "bundle".equals(text)
						|| "properties".equals(text)) {
					return null;
				}
			}
		} catch (RuntimeException e) {
			// an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}

	/** The meaningful token {@code n} places from the offending one (negative = before), or null. */
	private static String tokenAt(RecognitionException exc, int n) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}
		TokenStream tokens = (TokenStream) exc.input;
		int step = n < 0 ? -1 : 1;
		int left = Math.abs(n);
		try {
			for (int i = exc.token.getTokenIndex() + step; i >= 0 && i < tokens.size(); i += step) {
				Token t = tokens.get(i);
				if (t.getChannel() == Token.DEFAULT_CHANNEL && --left == 0) {
					return t.getText();
				}
			}
		} catch (RuntimeException e) {
			// an index the stream does not hold: say nothing rather than guess
		}
		return null;
	}

	/**
	 * T263: a STATEMENT written straight into a task or network body. Either a statement keyword
	 * at the start of a statement (`while (1) {`, `for (...)`, `return;`), or a bare `name = ...;`
	 * / `name.f(...);` whose name starts the statement (the error lands on the `=` / `.`).
	 */
	private static boolean statementAtMemberLevel(RecognitionException exc) {
		String token = exc == null || exc.token == null ? null : exc.token.getText();
		if (token == null) {
			return false;
		}
		// a statement starts after `;`, `{` or `}`; a keyword after a type is a declared name (`u8 while;`)
		if (STATEMENT_KEYWORDS.contains(token)) {
			return startsAStatement(tokenAt(exc, -1));
		}
		if ("=".equals(token) || ".".equals(token)) {
			String name = tokenAt(exc, -1);
			return name != null && name.matches("[A-Za-z_][A-Za-z0-9_]*") && startsAStatement(tokenAt(exc, -2));
		}
		return false;
	}

	/**
	 * T309: the reserved word that names an instance -- `<word> = new ...` standing directly in a
	 * network body -- or null. The parser stops either AT the word (`idle`, `fence`, `while`: words
	 * that can start a statement) or at the `=` after it (`push`, `stream`, `const` ...), so both
	 * positions are read. A contextual word (`in`, `ready` ...) is a legal instance name, never this.
	 */
	private String reservedInstanceName(RecognitionException exc) {
		String token = exc == null || exc.token == null ? null : exc.token.getText();
		if (token == null) {
			return null;
		}
		String word;
		if ("=".equals(token)) {
			word = tokenAt(exc, -1);
			if (!"new".equals(tokenAt(exc, 1)) || !startsAStatement(tokenAt(exc, -2))) {
				return null;
			}
		} else {
			word = token;
			if (!"=".equals(tokenAt(exc, 1)) || !"new".equals(tokenAt(exc, 2))
					|| !startsAStatement(tokenAt(exc, -1))) {
				return null;
			}
		}
		if (!isReservedWord(word) || isContextualWord(word) || !"network".equals(enclosingBody(exc))) {
			return null;
		}
		return word;
	}

	private static boolean startsAStatement(String before) {
		return ";".equals(before) || "{".equals(before) || "}".equals(before);
	}

	/** The next two tokens on the default channel after the offending one, or null. */
	private static Token[] nextTwo(RecognitionException exc) {
		if (exc == null || !(exc.input instanceof TokenStream) || exc.token == null) {
			return null;
		}
		TokenStream tokens = (TokenStream) exc.input;
		Token[] next = new Token[2];
		int n = 0;
		try {
			for (int i = exc.token.getTokenIndex() + 1; i < tokens.size() && n < 2; i++) {
				Token t = tokens.get(i);
				if (t.getChannel() == Token.DEFAULT_CHANNEL) {
					next[n++] = t;
				}
			}
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
		return n == 2 ? next : null;
	}

	/** {@code task|network|bundle Name {} where a member was expected: an unclosed body before it. */
	private static boolean startsADeclaration(RecognitionException exc, String token) {
		if (!"task".equals(token) && !"network".equals(token) && !"bundle".equals(token)) {
			return false;
		}
		Token[] next = nextTwo(exc);
		return next != null && next[0].getText() != null && next[0].getText().matches("[A-Za-z_][A-Za-z0-9_]*")
				&& "{".equals(next[1].getText());
	}

	private static String nextName(RecognitionException exc) {
		return nextTwo(exc)[0].getText();
	}

	/** A reserved word used where a name was expected: name the word and say to rename it (T1). */
	private static SyntaxErrorMessage reservedWordMessage(String token) {
		return new SyntaxErrorMessage(
				"Syntax error: `" + token + "` is a reserved word in C\u23DA and cannot "
						+ "be used as a name \u2014 rename it (for example `" + token
						+ "_` or a more descriptive name). Reserved words include the "
						+ "port protocols (`push`, `stream`, `confirm`, `framed`), the "
						+ "declaration keywords (`task`, `network`, `bundle`, `const`, "
						+ "`typedef`, `struct`, `enum`, `properties`) and the statement "
						+ "keywords (`if`, `for`, `while`, `idle`, `fence` ...); `in`, `out`, "
						+ "`sync`, `ack` and `ready` are not reserved and may be names. If `"
						+ token + "` is not meant "
						+ "as a name here, the word is out of place instead: check the order "
						+ "of the declarations, or fix the FIRST diagnostic and re-check.",
				SYNTAX_ERROR_RESERVED_WORD);
	}

	/**
	 * T141: the array initialiser the token at {@code at} stands in -- the token indexes of its
	 * OUTERMOST `{` (the one right after `=`) and of the `}` that closes it (the last token of the
	 * file if none does) -- or null. Read from the token stream, not from the parser's state: once
	 * a missing `,` has derailed the parser it has left the initialiser, but the braces have not
	 * moved. Every unclosed `{` between the token and the root must follow `{` or `,` (a row of a
	 * 2-D initialiser); an unclosed `(` or `[`, or a `{` after anything else (a body), is not this.
	 */
	private static int[] initialiser(TokenStream tokens, int at) {
		int root = -1;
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
					return null;
				}
				String before = null;
				for (int j = i - 1; j >= 0 && before == null; j--) {
					if (tokens.get(j).getChannel() == Token.DEFAULT_CHANNEL) {
						before = tokens.get(j).getText();
					}
				}
				if ("=".equals(before)) {
					root = i;
					break;
				}
				if (!"{".equals(before) && !",".equals(before)) {
					return null;
				}
			}
		}
		if (root < 0) {
			return null;
		}
		int close = tokens.size() - 1;
		depth = 0;
		for (int i = root; i < tokens.size(); i++) {
			Token t = tokens.get(i);
			if (t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}
			String text = t.getText();
			if ("{".equals(text) || "(".equals(text) || "[".equals(text)) {
				depth++;
			} else if (("}".equals(text) || ")".equals(text) || "]".equals(text)) && --depth == 0) {
				close = i;
				break;
			}
		}
		return new int[] { root, close };
	}

	private static boolean isLiteral(String text) {
		return text != null && !text.isEmpty() && (Character.isDigit(text.charAt(0)) || text.charAt(0) == '\''
				|| text.charAt(0) == '"');
	}

	/** A token that can END an initialiser element: a literal, a name, `true`/`false`, `]` or a row's `}`. */
	private boolean endsAnElement(String text) {
		return isLiteral(text) || "]".equals(text) || "}".equals(text) || "true".equals(text)
				|| "false".equals(text) || text != null && NAME_SHAPED.matcher(text).matches() && !isReservedWord(text);
	}

	/**
	 * A token that can START an initialiser element, right after {@code previous}. A `(` after a
	 * name is a call (`f(2)`) and a `-` a subtraction, both legal, so neither counts; nor does
	 * anything after a `)`, which ends a cast (`(u8) 3`).
	 */
	private boolean startsAnElement(String previous, String text) {
		if ("(".equals(text)) {
			return isLiteral(previous) || "}".equals(previous);
		}
		return isLiteral(text) || "{".equals(text) || "!".equals(text) || "~".equals(text) || "true".equals(text)
				|| "false".equals(text) || text != null && NAME_SHAPED.matcher(text).matches() && !isReservedWord(text);
	}

	/**
	 * T141: every place in the initialiser {@code init} where two elements stand side by side with
	 * no `,` between them, as {token before, token after}, in order. Only at the initialiser's own
	 * level (inside `{ }` rows, never inside `( )` or `[ ]`).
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
			if (nested == 0 && previous != null && endsAnElement(previous.getText())
					&& startsAnElement(previous.getText(), text)) {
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

	/** How many places a message names before it summarises the rest. */
	private static final int MISSING_COMMAS_LISTED = 5;

	/**
	 * T141: an array initialiser whose elements are not separated by `,` -- typically a generated
	 * table whose lines were joined with a newline instead of ",\n". The parser fails at the first
	 * place, then recovers badly and fails again on (nearly) every later line: 2445 diagnostic lines
	 * for one 52-line table, plus "The variable null must have an initial value" from the
	 * declarations its recovery invented. The FIRST error now names every place at once; each later
	 * error inside the same initialiser is marked as its cascade, and the listing drops it (the issue
	 * data carries the initialiser's first and last line for that). Null when this is not the case.
	 */
	private SyntaxErrorMessage missingComma(RecognitionException exc, String defaultMessage) {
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
		} catch (RuntimeException e) {
			return null; // an index the stream does not hold: say nothing rather than guess
		}
	}

	private static String offendingToken(String message) {
		Matcher m = OFFENDING_TOKEN.matcher(message);
		return m.find() ? m.group(1) : null;
	}

	@Override
	public SyntaxErrorMessage getSyntaxErrorMessage(IParserErrorContext context) {
		RecognitionException exc = context.getRecognitionException();

		String defaultMessage = context.getDefaultMessage();

		// A C/Java integer suffix: `6364136223846793005L`, `5u`. C⏚ literals take none, so the
		// lexer reads a number and then a NAME `L` -- and inside a cast the parser's lookahead
		// failed back at the cast's type, so the first error said "`uint` is a reserved word
		// ... rename it" (user report): advice to rename a type. Checked first: when the
		// statement holds such a literal, that is the mistake, whatever token derailed.
		String suffixed = suffixedLiteral(exc);
		if (suffixed != null) {
			String bare = suffixed.replaceAll("[lLuU]+$", "");
			return new SyntaxErrorMessage(
					"Syntax error: `" + suffixed + "` \u2014 a C\u23DA integer literal takes no suffix "
							+ "(`L`, `U`, `UL`): write `" + bare + "`. Its width comes from where it is "
							+ "used: the variable it is assigned to, or a cast such as `(uint<64>)`.",
					SYNTAX_ERROR_LITERAL_SUFFIX);
		}

		// `...` in place of code (S216 11-11): in the base-model re-measure, 23 of 37 failed attempts
		// had a `{ ... }`, `return ...;` or a bare `...` line in files presented as complete, mostly
		// in repair answers, and got "mismatched input '.' expecting '}'", which names neither the
		// placeholder nor the fix.
		int ellipsis = ellipsisLine(exc);
		if (ellipsis > 0 && ellipsis == exc.token.getLine()) {
			return new SyntaxErrorMessage(
					"Syntax error: `...` is a placeholder, not C⏚ code. Write the code it stands for: "
							+ "a file is compiled exactly as written, so an elided part is not filled in from "
							+ "an earlier version. When you send a fix, send each changed file complete.",
					SYNTAX_ERROR_ELLIPSIS);
		}
		if (ellipsis > 0) {
			// T264: the parser could not resume cleanly after the placeholder (recovery ate a `}`), so
			// this error, lines later, is most likely its consequence -- say so, keep the parser's text
			return new SyntaxErrorMessage(
					"Syntax error after the `...` at line " + ellipsis + ": `...` is a placeholder, not C⏚ "
							+ "code, and the parser could not resume cleanly after it, so this error is most "
							+ "likely a consequence. Write the code the placeholder stands for first. (Parser: "
							+ defaultMessage + ")",
					SYNTAX_ERROR_AFTER_ELLIPSIS);
		}

		// T141: a `,` missing between array-initialiser elements, and the cascade it starts.
		SyntaxErrorMessage comma = missingComma(exc, defaultMessage);
		if (comma != null) {
			return comma;
		}

		// M2 (model friendliness, 2026-09-30): shapes a model brings from other languages. The
		// default ANTLR text ("mismatched input '[' expecting '{'") names a token and no fix, and a
		// model that is not told the spelling rewrites the whole file instead of the line.
		String offending = exc != null && exc.token != null ? exc.token.getText() : null;
		String before2 = previousToken(exc, 2);
		if ("[".equals(offending) && ("task".equals(before2) || "network".equals(before2))) {
			String name = previousToken(exc);
			return new SyntaxErrorMessage(
					"Syntax error: C\u23DA declares parameters in ANGLE brackets, with `=` for the "
							+ "default: `" + before2 + " " + name + "<int W = 32> { ... }`, and each "
							+ "instance picks its value: `new " + name + "<64>()`. Inside, use them as "
							+ "constants and as widths (`uint<W>`).",
					SYNTAX_ERROR_GENERIC_BRACKETS);
		}
		// (The "C\u23DA has no `switch`" hint of TRAPS T171 is gone: `switch` parses since Redesign #4.)
		// `do` is not a keyword, so a signal may be NAMED `do` (data out): only `do {` is the loop.
		if ("do".equals(offending) && "{".equals(nextToken(exc))
				|| "do".equals(previousToken(exc)) && "{".equals(offending)) {
			return new SyntaxErrorMessage(
					"Syntax error: C\u23DA has no `do { ... } while (c);`. Write "
							+ "`while (true) { ...; if (!c) { break; } }` -- the body runs first, as in "
							+ "a do-while.",
					SYNTAX_ERROR_DO_WHILE);
		}
		// `if (v = 2)` (TRAPS T204 repair F8): the parser said "mismatched input '=' expecting ')'" and then
		// a type mismatch, neither naming the fix.
		String before3 = previousToken(exc, 3);
		if ("=".equals(offending) && "(".equals(before2) && ("if".equals(before3) || "while".equals(before3))
				&& previousToken(exc) != null && NAME_SHAPED.matcher(previousToken(exc)).matches()) {
			String name = previousToken(exc);
			return new SyntaxErrorMessage(
					"Syntax error: `" + before3 + " (" + name + " = ...)` assigns; a condition compares with `==`: "
							+ "write `" + before3 + " (" + name + " == ...)`.",
					SYNTAX_ERROR_ASSIGN_IN_CONDITION);
		}
		// `module X {` (TRAPS T204 repair F7): Verilog's / C++'s block keyword; the parser said
		// "no viable alternative at input 'X'".
		String foreign = previousToken(exc);
		if (offending != null && NAME_SHAPED.matcher(offending).matches() && "{".equals(nextToken(exc))
				&& ("module".equals(foreign) || "class".equals(foreign) || "entity".equals(foreign)
						|| "component".equals(foreign))) {
			return new SyntaxErrorMessage(
					"Syntax error: C\u23DA has no `" + foreign + "`: a hardware block is a `task` (one process "
							+ "with its ports, state and `loop()`) or a `network` (instances of tasks wired "
							+ "together): write `task " + offending + " { ... }` or `network " + offending
							+ " { ... }`.",
					SYNTAX_ERROR_FOREIGN_BLOCK);
		}
		// `sizeof(u8)` -- C's size of a TYPE (TRAPS T235). In C⏚ sizeof(x) is the number of bits to
		// represent the CONSTANT x; a type name there was "no viable alternative at input 'u8'".
		if ("sizeof".equals(before2) && "(".equals(previousToken(exc)) && offending != null
				&& NAME_SHAPED.matcher(offending).matches()) {
			return new SyntaxErrorMessage(
					"Syntax error: `sizeof(" + offending + ")` \u2014 sizeof needs a compile-time constant, not a "
							+ "type: sizeof(x) gives the number of bits to represent the constant x (sizeof(200) "
							+ "is 8); it is not C's size of a type. A type's width is written in the type: "
							+ "`uint<8>` is 8 bits.",
					SYNTAX_ERROR_SIZEOF_TYPE);
		}

		// `const` is a MODIFIER and the grammar puts it first -- both `VarDecl`
		// (`(constant ?= 'const')? (type | void) ...`) and `StatementVariable` read the
		// modifier before the type. Writing the type first is the C/Java habit, and it is
		// the shape a model reaches for, but it derails the parser at the `const` token:
		// the default message names the token and the two or three that follow are cascade,
		// so nothing on screen says "order".
		//
		// Worse, it is indistinguishable from the file-scope ORDERING error just below,
		// which the compiler explains well -- so the user is invited to look in exactly the
		// wrong place. Hedged the same way for the same reason: this message also resurfaces
		// as cascade damage once the parser has been derailed by something else.
		//
		// TWO parser messages, established by running each shape rather than assumed: a
		// MEMBER (`u16 const f()`, `u16 const K = 3`, and `const` used as a bare name) comes
		// out as "no viable alternative", while a LOCAL (`u8 const k = 2;` inside a body)
		// comes out as "extraneous input ... expecting RULE_ID". Same mistake, same remedy,
		// so both map here -- matching only the first left the local case, which is at least
		// as likely from a model, still reporting nothing about order.
		//
		// T1: `const` used AS A NAME (`in u8 const;`, `out push bool const;`) produces the same
		// parser message, and was told "`const` goes BEFORE the type" -- advice about a modifier
		// the user never wrote as one. The discriminator is the token AFTER `const`: the misordered
		// declaration always continues with its name (`u16 const twice(`, `u8 const X =`), while a
		// `const` that IS the name is followed by `;`, `,`, `=`, `[` ... Then it gets the
		// reserved-word message every other keyword gets as a port name. An unknown next token
		// keeps the order advice, which is what this branch said before.
		if (defaultMessage != null
				&& (defaultMessage.startsWith("no viable alternative at input 'const'")
						|| defaultMessage.startsWith("extraneous input 'const' expecting"))) {
			String after = exc != null && exc.token != null && "const".equals(exc.token.getText())
					? tokenAt(exc, 1) : null;
			if (after != null && !NAME_SHAPED.matcher(after).matches()) {
				return reservedWordMessage("const");
			}
			return new SyntaxErrorMessage(
					"Syntax error: `const` is a modifier and goes BEFORE the type \u2014 write "
							+ "`const u16 name`, not `u16 const name`. (It is also reserved, so "
							+ "it cannot be used as a name.) The order is the same for a member "
							+ "declaration and for a local variable. If the `const` named here "
							+ "is already written first, this is not the real error: the parser "
							+ "was derailed earlier, so fix the FIRST diagnostic and re-check.",
					SYNTAX_ERROR_CONST_AFTER_TYPE);
		}

		// T309: `idle = new T();` in a network body IS an instance declaration whose name is a reserved
		// word. The T263 branch below told the reader "a network body holds no code: only ports,
		// instances (`a = new A();`) ..." -- listing the very shape they wrote. Name the word instead.
		String instanceWord = reservedInstanceName(exc);
		if (instanceWord != null) {
			return new SyntaxErrorMessage(
					"Syntax error: `" + instanceWord + "` is a reserved word and cannot name an instance: "
							+ "rename it (e.g. `" + instanceWord + "_0`), here and where the instance is used.",
					SYNTAX_ERROR_RESERVED_WORD);
		}

		// T263: a statement where only declarations may stand. The model wrote a C-style body straight
		// into the task (`while (1) { ... }` at member level) and was told to RENAME `while`.
		String body = statementAtMemberLevel(exc) ? enclosingBody(exc) : null;
		if (body != null) {
			String what = STATEMENT_KEYWORDS.contains(offending) ? "`" + offending + "` starts a statement"
					: "=".equals(offending) ? "this assignment is a statement" : "this is a statement";
			// the kit's hint for this case (cg_mcp_server, "inline initialiser") gave the idiom; say it here
			String reset = "=".equals(offending) ? " To give a state variable its reset value, initialise it "
					+ "where it is declared (`u8 s = 5;`)." : "";
			return new SyntaxErrorMessage("task".equals(body)
					? "Syntax error: " + what + ", and a statement cannot stand directly in a task body, "
							+ "where only declarations go (ports, state variables, functions, `properties`)."
							+ reset + " Put it inside a function: the task's behaviour in `void loop() { ... }`, "
							+ "which runs again and again, and one-time initialisation in `void setup() { ... }`."
					: "Syntax error: " + what + ", and a network body holds no code: only ports, instances "
							+ "(`a = new A();`), connections (`a.reads(b.y);`) and `properties`. Put the code in a "
							+ "task, in its `void loop() { ... }`.",
					SYNTAX_ERROR_STATEMENT_OUTSIDE_FUNCTION);
		}

		// A KEYWORD where a name was expected. The default message names the token and
		// stops there -- `out push bool ack;` reported "mismatched input 'ack' expecting
		// RULE_ID", and a user cannot know from that why an ordinary-looking port name was
		// refused. This shape shipped in the public docs for months.
		//
		// Checked LAST of the token-based branches, so the two that give better, more
		// specific advice for their own keyword (`const` order, array dimensions) still win.
		//
		// The reserved-word test is against the LIVE grammar, so it cannot drift; the
		// name-shaped test is what keeps it honest, because Xtext counts punctuation as
		// keywords too and `(` is not something anyone meant as a name.
		if (defaultMessage != null
				&& (defaultMessage.startsWith("mismatched input ")
						|| defaultMessage.startsWith("no viable alternative at input "))) {
			String token = offendingToken(defaultMessage);
			// `import` is never meant as a name: it reaches here when it comes AFTER other
			// declarations (`properties` first in a network, T101), and "rename it to
			// `import_`" sent the user after a fix that cannot exist.
			if ("import".equals(token)) {
				return new SyntaxErrorMessage(
						"Syntax error: `import` is out of place \u2014 imports go first: at the top of "
								+ "the file, just after `package`, or first in a task or network body, "
								+ "before `properties` and every other declaration. Move this `import` up.",
						SYNTAX_ERROR_IMPORT_ORDER);
			}
			// `task M {` inside a body (T199): the body before it lacks its `}`. "Rename it" was the
			// only message, and the one thing it must not suggest.
			if (startsADeclaration(exc, token)) {
				return new SyntaxErrorMessage(
						"Syntax error: `" + token + " " + nextName(exc) + "` starts a new declaration, but the "
								+ "task or network before it is not closed \u2014 a `}` is missing above this "
								+ "line. Count the braces of the body that ends before it.",
						SYNTAX_ERROR_UNCLOSED_BODY);
			}
			// A contextual keyword (Redesign #7) IS a legal name in most positions, so "reserved word,
			// rename it" would be false. Say where it is and is not a name instead. `ready` is the one
			// with the narrower set: never after a `.`, where `x.ready` is the handshake test.
			if (isContextualWord(token)) {
				String where = "ready".equals(token)
						? "`ready` can name a state variable, a local, a parameter, a function or an "
								+ "instance, but not a port, a struct field or an enum literal: those are "
								+ "also reached after a `.`, where `x.ready` is the handshake test of port "
								+ "`x`. If it is meant as one of those, rename it (for example `rdy` or "
								+ "`isReady`)."
						: "`" + token + "` can be used as a name (a port, a variable, a field, an "
								+ "instance ...), but not as the name of a type, task, network, bundle, "
								+ "struct, enum or typedef.";
				return new SyntaxErrorMessage(
						"Syntax error: `" + token + "` is out of place here. " + where + " If `" + token
								+ "` is not meant as a name here, check the order of the words in this "
								+ "declaration, or fix the FIRST diagnostic and re-check.",
						SYNTAX_ERROR_RESERVED_WORD);
			}
			if (isReservedWord(token)) {
				return reservedWordMessage(token);
			}
		}

		// `[` where the declaration does not take dimensions. Array PORTS became legal on
		// 2026-09-09 (they fan out to one port per element), so this message no longer
		// covers them -- what remains is a struct field or a `typedef`.
		//
		// The message names every position rather than guessing at the user's intent: the
		// SAME parser message comes from a struct FIELD array and from a `typedef` array.
		// Established by running each position rather than inferred: dimensions ARE accepted
		// on a state variable, a local, a `const` (including at file scope) and a port, and
		// are NOT accepted on a struct field or a typedef. A stray `[` in an EXPRESSION is a
		// different message ("expecting ')'") and does not land here.
		if (defaultMessage != null
				&& defaultMessage.startsWith("mismatched input '[' expecting ';'")) {
			return new SyntaxErrorMessage(
					"Syntax error: array dimensions are not allowed in this declaration. "
							+ "`[...]` is accepted on a state variable, a local, a `const`, or "
							+ "a port \u2014 but not on a struct field or a `typedef`. If the "
							+ "`[` named here is in none of those places, this is not the real "
							+ "error: the parser was derailed earlier, so fix the FIRST "
							+ "diagnostic and re-check.",
					SYNTAX_ERROR_ARRAY_DIMS_HERE);
		}

		// "missing EOF at 'x'" is what the parser says when the file has already ended for it. Since
		// Redesign #5 a file-scope declaration may sit anywhere between entities, so this no longer
		// means "declaration in the wrong place": the module was closed early -- an extra `}`
		// above -- or the parser was derailed by an earlier error and this is cascade.
		if (defaultMessage != null && defaultMessage.startsWith("missing EOF at ")) {
			return new SyntaxErrorMessage(
					"Syntax error: the file already ended before this line for the parser -- usually "
							+ "an extra `}` above it closed a task or network early. Count the braces "
							+ "of the entity above. If the FIRST diagnostic is elsewhere, fix that one "
							+ "and re-check: this is cascade.",
					SYNTAX_ERROR_TOP_LEVEL_DECL);
		}

		// `<>` -- empty angle brackets. Established by running each shape: `new T<>()`,
		// `task T<> {` and `int<> x` all come out as "no viable alternative at input '>'",
		// while a malformed comparison or shift names a different token (`)` or `;`). The
		// default message gave a model nothing to act on (a model-authoring trial, 2026-09-24: it wrote
		// `new IntakeSum<>()` meaning "the defaults"). Only when the token before the `>` really
		// is `<`, so this cannot fire on some other derailment that happens to stop at a `>`.
		if (defaultMessage != null && defaultMessage.startsWith("no viable alternative at input '>'")
				&& "<".equals(previousToken(exc))) {
			return new SyntaxErrorMessage(
					"Syntax error: `<>` is empty \u2014 angle brackets must hold something. To "
							+ "instantiate with the default parameters, leave them out: `new T()`, "
							+ "not `new T<>()`; to set one, `new T<327680>()`. A task with no "
							+ "parameters is `task T {`. A width goes inside them: `int<32>`, "
							+ "`uint<8>`.",
					SYNTAX_ERROR_EMPTY_ANGLE_BRACKETS);
		}

		// `const NAME = value;` -- a const with no TYPE. Measured: at file scope and as a member
		// it is "no viable alternative at input '='", as a local "missing RULE_ID at '='", and
		// the name is then misread as a type ("Couldn't resolve reference to NamedType"). A model
		// that hit it at file scope moved the const into the task and concluded that file-scope
		// consts are not allowed -- they are; the type was what was missing (a model-authoring trial).
		if (defaultMessage != null
				&& (defaultMessage.startsWith("no viable alternative at input '='")
						|| defaultMessage.startsWith("missing RULE_ID at '='"))
				&& "const".equals(previousToken(exc, 2))) {
			String name = previousToken(exc, 1);
			return new SyntaxErrorMessage(
					"Syntax error: a `const` needs a type \u2014 write `const u32 " + name
							+ " = ...;` (or `int<N>`, `uint<N>`, `bool` ...), not `const " + name
							+ " = ...;`. A typed `const` is allowed at file scope, in a task, and as "
							+ "a local.",
					SYNTAX_ERROR_CONST_NEEDS_TYPE);
		}

		// (The "a body needs braces" message is gone: one-statement bodies parse since Redesign #4b.)

		if (exc == null) {
			// lexer error
			String msg = context.getDefaultMessage();
			if (msg.startsWith("mismatched character") && msg.endsWith("expecting '''")) {
				return new SyntaxErrorMessage(
						"Syntax error: expected one character surrounded by single quotes, for strings use double quotes",
						SYNTAX_ERROR_SINGLE_QUOTE);
			}
		} else if (exc instanceof NoViableAltException) {
			INode node = context.getCurrentNode();
			if (node != null) {
				EObject element = node.getGrammarElement();
				if (element != null && element instanceof RuleCall) {
					RuleCall call = (RuleCall) element;
					if ("Value".equals(call.getRule().getName())) {
						return new SyntaxErrorMessage(
								"Syntax error: expected curly braces { } for array",
								SYNTAX_ERROR_ARRAY_BRACE);
					}
				}
			}
		}

		return super.getSyntaxErrorMessage(context);
	}

}
