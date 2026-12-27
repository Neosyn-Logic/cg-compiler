/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_CONST_AFTER_TYPE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_IMPORT_ORDER;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_RESERVED_WORD;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_UNCLOSED_BODY;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.antlr.runtime.RecognitionException;
import org.eclipse.xtext.AbstractRule;
import org.eclipse.xtext.Grammar;
import org.eclipse.xtext.GrammarUtil;
import org.eclipse.xtext.Keyword;
import org.eclipse.xtext.nodemodel.SyntaxErrorMessage;

/**
 * The syntax-error rules about keywords: a reserved word used as a name, a `const` written after its
 * type, an instance named by a reserved word. Reserved and contextual words are read from the live
 * grammar, so the lists cannot drift as keywords are added.
 */
class ReservedWordRules {

	/**
	 * The offending token, as ANTLR quotes it in "mismatched input 'x'" and
	 * "no viable alternative at input 'x'".
	 */
	private static final Pattern OFFENDING_TOKEN = Pattern.compile("input '([^']*)'");

	private final Supplier<Grammar> grammar;

	private Set<String> keywords;

	/** The keywords the grammar's `VarName` rule also accepts as names. */
	private Set<String> contextualWords;

	/** Creates the rules; the grammar is asked for lazily, once it has been injected. */
	ReservedWordRules(Supplier<Grammar> grammar) {
		this.grammar = grammar;
	}

	/**
	 * Derived from the LIVE grammar rather than hard-coded, so the list cannot drift as keywords are
	 * added. There is no reserved-word list published anywhere the user can read, which is precisely why
	 * the bare token in the default message is not enough to act on.
	 */
	boolean isReservedWord(String token) {
		if (!SyntaxErrorTokens.isNameShaped(token)) {
			return false;
		}
		if (keywords == null) {
			keywords = GrammarUtil.getAllKeywords(grammar.get());
		}
		return keywords.contains(token);
	}

	/**
	 * A CONTEXTUAL keyword: one the grammar also takes as a name -- `in`, `out`, `sync`, `ready`, `ack`
	 * -- read from the keyword alternatives of the LIVE `VarName` rule, like {@link #isReservedWord}, so
	 * the two cannot drift apart. Such a word failing to parse is NOT a reserved-word error, and "cannot
	 * be used as a name -- rename it" would be false.
	 */
	private boolean isContextualWord(String token) {
		if (token == null) {
			return false;
		}
		if (contextualWords == null) {
			Set<String> words = new HashSet<>();
			AbstractRule name = GrammarUtil.findRuleForName(grammar.get(), "VarName");
			if (name != null) {
				for (Keyword k : GrammarUtil.containedKeywords(name)) {
					words.add(k.getValue());
				}
			}
			contextualWords = words;
		}
		return contextualWords.contains(token);
	}

	/**
	 * `const` is a MODIFIER and the grammar puts it first, both in a member declaration and in a local
	 * one. Writing the type first is the C/Java habit, but it derails the parser at the `const` token:
	 * the default message names the token and the two or three that follow are cascade, so nothing on
	 * screen says "order". It is also indistinguishable from the file-scope ORDERING error, which the
	 * compiler explains well, so the message is hedged: it also resurfaces as cascade damage once the
	 * parser has been derailed by something else.
	 *
	 * <p>Two parser messages, established by running each shape: a MEMBER (`u16 const f()`, `u16 const K
	 * = 3`, and `const` used as a bare name) comes out as "no viable alternative", while a LOCAL (`u8
	 * const k = 2;` inside a body) comes out as "extraneous input ... expecting RULE_ID". Same mistake,
	 * same remedy, so both map here.
	 *
	 * <p>`const` used AS A NAME (`in u8 const;`, `out push bool const;`) produces the same parser
	 * message, and "`const` goes BEFORE the type" would be advice about a modifier the user never wrote.
	 * The discriminator is the token AFTER `const`: the misordered declaration always continues with its
	 * name (`u16 const twice(`, `u8 const X =`), while a `const` that IS the name is followed by `;`,
	 * `,`, `=`, `[` ... Then it gets the reserved-word message every other keyword gets as a port name.
	 * An unknown next token keeps the order advice.
	 */
	SyntaxErrorMessage constAfterType(SyntaxErrorSite site) {
		boolean constRejected = site.saysStartsWith("no viable alternative at input 'const'")
				|| site.saysStartsWith("extraneous input 'const' expecting");
		if (!constRejected) {
			return null;
		}

		boolean offendingIsConst = "const".equals(site.offending);
		String after = offendingIsConst ? SyntaxErrorTokens.tokenAt(site.exc, 1) : null;
		if (after != null && !SyntaxErrorTokens.isNameShaped(after)) {
			return reservedWordMessage("const");
		}

		return new SyntaxErrorMessage(
				"Syntax error: `const` is a modifier and goes BEFORE the type — write "
						+ "`const u16 name`, not `u16 const name`. (It is also reserved, so "
						+ "it cannot be used as a name.) The order is the same for a member "
						+ "declaration and for a local variable. If the `const` named here "
						+ "is already written first, this is not the real error: the parser "
						+ "was derailed earlier, so fix the FIRST diagnostic and re-check.",
				SYNTAX_ERROR_CONST_AFTER_TYPE);
	}

	/**
	 * `idle = new T();` in a network body IS an instance declaration whose name is a reserved word.
	 * Without this rule the statement-outside-function text told the reader "a network body holds no
	 * code: only ports, instances (`a = new A();`) ...", listing the very shape they wrote. The rule
	 * names the word instead.
	 */
	SyntaxErrorMessage reservedInstanceName(SyntaxErrorSite site) {
		String instanceWord = reservedInstanceWord(site.exc);
		if (instanceWord == null) {
			return null;
		}

		return new SyntaxErrorMessage(
				"Syntax error: `" + instanceWord + "` is a reserved word and cannot name an instance: "
						+ "rename it (e.g. `" + instanceWord + "_0`), here and where the instance is used.",
				SYNTAX_ERROR_RESERVED_WORD);
	}

	/**
	 * The reserved word that names an instance -- `<word> = new ...` standing directly in a network
	 * body -- or null. The parser stops either AT the word (`idle`, `fence`, `while`: words that can
	 * start a statement) or at the `=` after it (`push`, `stream`, `const` ...), so both positions are
	 * read. A contextual word (`in`, `ready` ...) is a legal instance name, never this.
	 */
	private String reservedInstanceWord(RecognitionException exc) {
		String token = exc == null || exc.token == null ? null : exc.token.getText();
		if (token == null) {
			return null;
		}

		String word;
		if ("=".equals(token)) {
			word = SyntaxErrorTokens.tokenAt(exc, -1);
			boolean newFollows = "new".equals(SyntaxErrorTokens.tokenAt(exc, 1));
			if (!newFollows || !SyntaxErrorTokens.startsAStatement(SyntaxErrorTokens.tokenAt(exc, -2))) {
				return null;
			}
		} else {
			word = token;
			boolean assignNew = "=".equals(SyntaxErrorTokens.tokenAt(exc, 1))
					&& "new".equals(SyntaxErrorTokens.tokenAt(exc, 2));
			if (!assignNew || !SyntaxErrorTokens.startsAStatement(SyntaxErrorTokens.tokenAt(exc, -1))) {
				return null;
			}
		}

		boolean reservedNotContextual = isReservedWord(word) && !isContextualWord(word);
		if (!reservedNotContextual || !"network".equals(SyntaxErrorTokens.enclosingBody(exc))) {
			return null;
		}
		return word;
	}

	/**
	 * A KEYWORD where a name was expected. The default message names the token and stops there: `out
	 * push bool ack;` reported "mismatched input 'ack' expecting RULE_ID", and a user cannot know from
	 * that why an ordinary-looking port name was refused.
	 *
	 * <p>Checked LAST of the token-based rules, so the two that give better, more specific advice for
	 * their own keyword (`const` order, array dimensions) still win. The reserved-word test is against
	 * the LIVE grammar, so it cannot drift; the name-shaped test is what keeps it honest, because Xtext
	 * counts punctuation as keywords too and `(` is not something anyone meant as a name.
	 */
	SyntaxErrorMessage keywordAsName(SyntaxErrorSite site) {
		boolean nameExpected = site.saysStartsWith("mismatched input ")
				|| site.saysStartsWith("no viable alternative at input ");
		if (!nameExpected) {
			return null;
		}

		String token = offendingToken(site.defaultMessage);

		// `import` is never meant as a name: it reaches here when it comes AFTER other declarations
		// (`properties` first in a network), and "rename it to `import_`" sent the user after a fix that
		// cannot exist.
		if ("import".equals(token)) {
			return new SyntaxErrorMessage(
					"Syntax error: `import` is out of place — imports go first: at the top of "
							+ "the file, just after `package`, or first in a task or network body, "
							+ "before `properties` and every other declaration. Move this `import` up.",
					SYNTAX_ERROR_IMPORT_ORDER);
		}

		// `task M {` inside a body: the body before it lacks its `}`. "Rename it" was the only message,
		// and the one thing it must not suggest.
		if (SyntaxErrorTokens.startsADeclaration(site.exc, token)) {
			return new SyntaxErrorMessage(
					"Syntax error: `" + token + " " + SyntaxErrorTokens.nextName(site.exc) + "` starts a new "
							+ "declaration, but the task or network before it is not closed — a `}` is missing "
							+ "above this line. Count the braces of the body that ends before it.",
					SYNTAX_ERROR_UNCLOSED_BODY);
		}

		if (isContextualWord(token)) {
			return contextualWordMessage(token);
		}
		if (isReservedWord(token)) {
			return reservedWordMessage(token);
		}
		return null;
	}

	/**
	 * A contextual keyword IS a legal name in most positions, so "reserved word, rename it" would be
	 * false. Says where it is and is not a name instead. `ready` is the one with the narrower set:
	 * never after a `.`, where `x.ready` is the handshake test.
	 */
	private static SyntaxErrorMessage contextualWordMessage(String token) {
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

	/** A reserved word used where a name was expected: name the word and say to rename it. */
	private static SyntaxErrorMessage reservedWordMessage(String token) {
		return new SyntaxErrorMessage(
				"Syntax error: `" + token + "` is a reserved word in C⏚ and cannot "
						+ "be used as a name — rename it (for example `" + token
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

	private static String offendingToken(String message) {
		Matcher m = OFFENDING_TOKEN.matcher(message);
		return m.find() ? m.group(1) : null;
	}
}
