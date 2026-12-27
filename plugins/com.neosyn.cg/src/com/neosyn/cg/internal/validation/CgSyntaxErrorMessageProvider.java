/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_AFTER_ELLIPSIS;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ARRAY_BRACE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ARRAY_DIMS_HERE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ARRAY_SIZE_AFTER_TYPE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ASSIGN_IN_CONDITION;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_CONST_NEEDS_TYPE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_DO_WHILE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_ELLIPSIS;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_EMPTY_ANGLE_BRACKETS;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_FOREIGN_BLOCK;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_GENERIC_BRACKETS;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_LITERAL_SUFFIX;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_SINGLE_QUOTE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_SIZEOF_TYPE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_STATEMENT_OUTSIDE_FUNCTION;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_TASK_CREATES_INSTANCE;
import static com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_TOP_LEVEL_DECL;

import com.google.inject.Inject;
import java.util.List;
import org.antlr.runtime.NoViableAltException;
import org.eclipse.xtext.IGrammarAccess;
import org.eclipse.xtext.RuleCall;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.SyntaxErrorMessage;
import org.eclipse.xtext.parser.antlr.SyntaxErrorMessageProvider;

/**
 * Provides custom messages for syntax errors: where the parser's own text names a token and no fix, a
 * rule recognises the shape the user (or a model) wrote and says what to write instead.
 *
 * <p>The rules run in order and the first one that recognises the error wins; the order matters, because
 * a specific rule (a `const` written after its type) must win over a general one (a keyword used as a
 * name).
 */
public class CgSyntaxErrorMessageProvider extends SyntaxErrorMessageProvider {

	@Inject
	private IGrammarAccess grammarAccess;

	private final ReservedWordRules reservedWords = new ReservedWordRules(() -> grammarAccess.getGrammar());

	private final MissingCommaDetector missingCommas = new MissingCommaDetector(reservedWords::isReservedWord);

	/** A rule that answers a message, or null when it does not recognise the error. */
	private interface Rule {
		SyntaxErrorMessage apply(SyntaxErrorSite site);
	}

	/** The rules, most specific first. */
	private final List<Rule> rules = List.of(
			this::literalSuffix,
			this::ellipsisPlaceholder,
			site -> missingCommas.detect(site.exc, site.defaultMessage),
			this::genericBrackets,
			this::doWhile,
			this::assignInCondition,
			this::foreignBlock,
			this::sizeofType,
			reservedWords::constAfterType,
			reservedWords::reservedInstanceName,
			this::taskCreatesInstance,
			this::statementOutsideFunction,
			reservedWords::keywordAsName,
			this::arrayDimensionsHere,
			this::missingEof,
			this::emptyAngleBrackets,
			this::arraySizeAfterType,
			this::constNeedsType,
			this::lexerOrArrayBrace);

	@Override
	public SyntaxErrorMessage getSyntaxErrorMessage(IParserErrorContext context) {
		SyntaxErrorSite site = new SyntaxErrorSite(context);
		for (Rule rule : rules) {
			SyntaxErrorMessage message = rule.apply(site);
			if (message != null) {
				return message;
			}
		}
		return super.getSyntaxErrorMessage(context);
	}

	/**
	 * A C/Java integer suffix: `6364136223846793005L`, `5u`. C⏚ literals take none, so the lexer reads a
	 * number and then a NAME `L`, and inside a cast the parser's lookahead failed back at the cast's
	 * type, so the first error said "`uint` is a reserved word ... rename it": advice to rename a type.
	 * Checked first: when the statement holds such a literal, that is the mistake, whatever token
	 * derailed.
	 */
	private SyntaxErrorMessage literalSuffix(SyntaxErrorSite site) {
		String suffixed = SyntaxErrorTokens.suffixedLiteral(site.exc);
		if (suffixed == null) {
			return null;
		}

		String bare = suffixed.replaceAll("[lLuU]+$", "");
		return new SyntaxErrorMessage(
				"Syntax error: `" + suffixed + "` — a C⏚ integer literal takes no suffix "
						+ "(`L`, `U`, `UL`): write `" + bare + "`. Its width comes from where it is "
						+ "used: the variable it is assigned to, or a cast such as `(uint<64>)`.",
				SYNTAX_ERROR_LITERAL_SUFFIX);
	}

	/**
	 * `...` in place of code: in files presented as complete, mostly in repair answers, `{ ... }`,
	 * `return ...;` or a bare `...` line got "mismatched input '.' expecting '}'", which names neither
	 * the placeholder nor the fix.
	 */
	private SyntaxErrorMessage ellipsisPlaceholder(SyntaxErrorSite site) {
		int ellipsis = SyntaxErrorTokens.ellipsisLine(site.exc);
		if (ellipsis <= 0) {
			return null;
		}

		if (ellipsis == site.exc.token.getLine()) {
			return new SyntaxErrorMessage(
					"Syntax error: `...` is a placeholder, not C⏚ code. Write the code it stands for: "
							+ "a file is compiled exactly as written, so an elided part is not filled in from "
							+ "an earlier version. When you send a fix, send each changed file complete.",
					SYNTAX_ERROR_ELLIPSIS);
		}

		// The parser could not resume cleanly after the placeholder (recovery ate a `}`), so this error,
		// lines later, is most likely its consequence: say so, and keep the parser's text.
		return new SyntaxErrorMessage(
				"Syntax error after the `...` at line " + ellipsis + ": `...` is a placeholder, not C⏚ "
						+ "code, and the parser could not resume cleanly after it, so this error is most "
						+ "likely a consequence. Write the code the placeholder stands for first. (Parser: "
						+ site.defaultMessage + ")",
				SYNTAX_ERROR_AFTER_ELLIPSIS);
	}

	/**
	 * Shapes a model brings from other languages. The default ANTLR text ("mismatched input '['
	 * expecting '{'") names a token and no fix, and a model that is not told the spelling rewrites the
	 * whole file instead of the line. Here: `task T[...]` where C⏚ writes angle brackets.
	 */
	private SyntaxErrorMessage genericBrackets(SyntaxErrorSite site) {
		String before2 = SyntaxErrorTokens.previousToken(site.exc, 2);
		boolean afterHeader = "task".equals(before2) || "network".equals(before2);
		if (!"[".equals(site.offending) || !afterHeader) {
			return null;
		}

		String name = SyntaxErrorTokens.previousToken(site.exc);
		return new SyntaxErrorMessage(
				"Syntax error: C⏚ declares parameters in ANGLE brackets, with `=` for the "
						+ "default: `" + before2 + " " + name + "<int W = 32> { ... }`, and each "
						+ "instance picks its value: `new " + name + "<64>()`. Inside, use them as "
						+ "constants and as widths (`uint<W>`).",
				SYNTAX_ERROR_GENERIC_BRACKETS);
	}

	/** `do` is not a keyword, so a signal may be NAMED `do` (data out): only `do {` is the loop. */
	private SyntaxErrorMessage doWhile(SyntaxErrorSite site) {
		boolean offendingDo = "do".equals(site.offending) && "{".equals(SyntaxErrorTokens.nextToken(site.exc));
		boolean braceAfterDo = "do".equals(SyntaxErrorTokens.previousToken(site.exc)) && "{".equals(site.offending);
		if (!offendingDo && !braceAfterDo) {
			return null;
		}

		return new SyntaxErrorMessage(
				"Syntax error: C⏚ has no `do { ... } while (c);`. Write "
						+ "`while (true) { ...; if (!c) { break; } }` -- the body runs first, as in "
						+ "a do-while.",
				SYNTAX_ERROR_DO_WHILE);
	}

	/** `if (v = 2)`: the parser said "mismatched input '=' expecting ')'" and then a type mismatch, neither naming the fix. */
	private SyntaxErrorMessage assignInCondition(SyntaxErrorSite site) {
		String before2 = SyntaxErrorTokens.previousToken(site.exc, 2);
		String before3 = SyntaxErrorTokens.previousToken(site.exc, 3);
		String name = SyntaxErrorTokens.previousToken(site.exc);
		boolean inCondition = "(".equals(before2) && ("if".equals(before3) || "while".equals(before3));
		if (!"=".equals(site.offending) || !inCondition || !SyntaxErrorTokens.isNameShaped(name)) {
			return null;
		}

		return new SyntaxErrorMessage(
				"Syntax error: `" + before3 + " (" + name + " = ...)` assigns; a condition compares with `==`: "
						+ "write `" + before3 + " (" + name + " == ...)`.",
				SYNTAX_ERROR_ASSIGN_IN_CONDITION);
	}

	/** `module X {`: Verilog's / C++'s block keyword; the parser said "no viable alternative at input 'X'". */
	private SyntaxErrorMessage foreignBlock(SyntaxErrorSite site) {
		String foreign = SyntaxErrorTokens.previousToken(site.exc);
		boolean foreignKeyword = "module".equals(foreign) || "class".equals(foreign) || "entity".equals(foreign)
				|| "component".equals(foreign);
		boolean namedBlock = SyntaxErrorTokens.isNameShaped(site.offending)
				&& "{".equals(SyntaxErrorTokens.nextToken(site.exc));
		if (!namedBlock || !foreignKeyword) {
			return null;
		}

		return new SyntaxErrorMessage(
				"Syntax error: C⏚ has no `" + foreign + "`: a hardware block is a `task` (one process "
						+ "with its ports, state and `loop()`) or a `network` (instances of tasks wired "
						+ "together): write `task " + site.offending + " { ... }` or `network " + site.offending
						+ " { ... }`.",
				SYNTAX_ERROR_FOREIGN_BLOCK);
	}

	/**
	 * `sizeof(u8)`: C's size of a TYPE. In C⏚ sizeof(x) is the number of bits to represent the CONSTANT
	 * x; a type name there was "no viable alternative at input 'u8'".
	 */
	private SyntaxErrorMessage sizeofType(SyntaxErrorSite site) {
		boolean insideSizeof = "sizeof".equals(SyntaxErrorTokens.previousToken(site.exc, 2))
				&& "(".equals(SyntaxErrorTokens.previousToken(site.exc));
		if (!insideSizeof || !SyntaxErrorTokens.isNameShaped(site.offending)) {
			return null;
		}

		return new SyntaxErrorMessage(
				"Syntax error: `sizeof(" + site.offending + ")` — sizeof needs a compile-time constant, not a "
						+ "type: sizeof(x) gives the number of bits to represent the constant x (sizeof(200) "
						+ "is 8); it is not C's size of a type. A type's width is written in the type: "
						+ "`uint<8>` is 8 bits.",
				SYNTAX_ERROR_SIZEOF_TYPE);
	}

	/**
	 * `d = new task {...};` / `d = new Foo();` directly in a TASK body. Only a network instantiates; the
	 * statement-outside-function text called this "an assignment" and sent the reader to loop().
	 */
	private SyntaxErrorMessage taskCreatesInstance(SyntaxErrorSite site) {
		boolean newInTask = "=".equals(site.offending) && "new".equals(SyntaxErrorTokens.tokenAt(site.exc, 1))
				&& "task".equals(SyntaxErrorTokens.enclosingBody(site.exc));
		if (!newInTask) {
			return null;
		}

		String name = SyntaxErrorTokens.tokenAt(site.exc, -1);
		String target = SyntaxErrorTokens.tokenAt(site.exc, 2);
		String form = "task".equals(target) ? "new task {...}" : "new " + target + "(...)";
		return new SyntaxErrorMessage("Syntax error: a task cannot create instances: move `" + name
				+ " = " + form + ";` into the network that holds this task (only a network instantiates)",
				SYNTAX_ERROR_TASK_CREATES_INSTANCE);
	}

	/**
	 * A statement where only declarations may stand. The model wrote a C-style body straight into the
	 * task (`while (1) { ... }` at member level) and was told to RENAME `while`.
	 */
	private SyntaxErrorMessage statementOutsideFunction(SyntaxErrorSite site) {
		String body = SyntaxErrorTokens.statementAtMemberLevel(site.exc) ? SyntaxErrorTokens.enclosingBody(site.exc)
				: null;
		if (body == null) {
			return null;
		}

		String what = describeStatement(site.offending);
		if ("task".equals(body)) {
			// For an assignment, also give the idiom for a state variable's reset value.
			String reset = "=".equals(site.offending) ? " To give a state variable its reset value, initialise it "
					+ "where it is declared (`u8 s = 5;`)." : "";
			return new SyntaxErrorMessage(
					"Syntax error: " + what + ", and a statement cannot stand directly in a task body, "
							+ "where only declarations go (ports, state variables, functions, `properties`)."
							+ reset + " Put it inside a function: the task's behaviour in `void loop() { ... }`, "
							+ "which runs again and again, and one-time initialisation in `void setup() { ... }`.",
					SYNTAX_ERROR_STATEMENT_OUTSIDE_FUNCTION);
		}
		return new SyntaxErrorMessage(
				"Syntax error: " + what + ", and a network body holds no code: only ports, instances "
						+ "(`a = new A();`), connections (`a.reads(b.y);`) and `properties`. Put the code in a "
						+ "task, in its `void loop() { ... }`.",
				SYNTAX_ERROR_STATEMENT_OUTSIDE_FUNCTION);
	}

	private static String describeStatement(String offending) {
		if (SyntaxErrorTokens.isStatementKeyword(offending)) {
			return "`" + offending + "` starts a statement";
		}
		return "=".equals(offending) ? "this assignment is a statement" : "this is a statement";
	}

	/**
	 * `[` where the declaration does not take dimensions. Array PORTS are legal (they fan out to one
	 * port per element), so what remains is a struct field or a `typedef`.
	 *
	 * <p>The message names every position rather than guessing at the user's intent: the SAME parser
	 * message comes from a struct FIELD array and from a `typedef` array. Dimensions ARE accepted on a
	 * state variable, a local, a `const` (including at file scope) and a port, and are NOT accepted on a
	 * struct field or a typedef. A stray `[` in an EXPRESSION is a different message ("expecting ')'")
	 * and does not land here.
	 */
	private SyntaxErrorMessage arrayDimensionsHere(SyntaxErrorSite site) {
		if (!site.saysStartsWith("mismatched input '[' expecting ';'")) {
			return null;
		}

		return new SyntaxErrorMessage(
				"Syntax error: array dimensions are not allowed in this declaration. "
						+ "`[...]` is accepted on a state variable, a local, a `const`, or "
						+ "a port — but not on a struct field or a `typedef`. If the "
						+ "`[` named here is in none of those places, this is not the real "
						+ "error: the parser was derailed earlier, so fix the FIRST "
						+ "diagnostic and re-check.",
				SYNTAX_ERROR_ARRAY_DIMS_HERE);
	}

	/**
	 * "missing EOF at 'x'" is what the parser says when the file has already ended for it. A file-scope
	 * declaration may sit anywhere between entities, so this does not mean "declaration in the wrong
	 * place": the module was closed early -- an extra `}` above -- or the parser was derailed by an
	 * earlier error and this is cascade.
	 */
	private SyntaxErrorMessage missingEof(SyntaxErrorSite site) {
		if (!site.saysStartsWith("missing EOF at ")) {
			return null;
		}

		return new SyntaxErrorMessage(
				"Syntax error: the file already ended before this line for the parser -- usually "
						+ "an extra `}` above it closed a task or network early. Count the braces "
						+ "of the entity above. If the FIRST diagnostic is elsewhere, fix that one "
						+ "and re-check: this is cascade.",
				SYNTAX_ERROR_TOP_LEVEL_DECL);
	}

	/**
	 * `<>`: empty angle brackets. Established by running each shape: `new T<>()`, `task T<> {` and
	 * `int<> x` all come out as "no viable alternative at input '>'", while a malformed comparison or
	 * shift names a different token (`)` or `;`). The default message gave a model nothing to act on
	 * (it wrote `new IntakeSum<>()` meaning "the defaults"). Only when the token before the `>` really
	 * is `<`, so this cannot fire on some other derailment that happens to stop at a `>`.
	 */
	private SyntaxErrorMessage emptyAngleBrackets(SyntaxErrorSite site) {
		boolean emptyBrackets = site.saysStartsWith("no viable alternative at input '>'")
				&& "<".equals(SyntaxErrorTokens.previousToken(site.exc));
		if (!emptyBrackets) {
			return null;
		}

		return new SyntaxErrorMessage(
				"Syntax error: `<>` is empty — angle brackets must hold something. To "
						+ "instantiate with the default parameters, leave them out: `new T()`, "
						+ "not `new T<>()`; to set one, `new T<327680>()`. A task with no "
						+ "parameters is `task T {`. A width goes inside them: `int<32>`, "
						+ "`uint<8>`.",
				SYNTAX_ERROR_EMPTY_ANGLE_BRACKETS);
	}

	/** Array size written after the type (`int<32>[N] A`); see {@link SyntaxErrorTokens#sizeAfterType}. */
	private SyntaxErrorMessage arraySizeAfterType(SyntaxErrorSite site) {
		if (!site.saysStartsWith("no viable alternative at input '['")) {
			return null;
		}

		String fixed = SyntaxErrorTokens.sizeAfterType(site.exc);
		if (fixed == null) {
			return null;
		}
		return new SyntaxErrorMessage(
				"Syntax error: the array size goes after the NAME, not after the type "
						+ "— write `" + fixed + "`. This holds in a bundle too; both `int<32> A[N]` "
						+ "and `i32 A[N]` are accepted there.",
				SYNTAX_ERROR_ARRAY_SIZE_AFTER_TYPE);
	}

	/**
	 * `const NAME = value;`: a const with no TYPE. At file scope and as a member it is "no viable
	 * alternative at input '='", as a local "missing RULE_ID at '='", and the name is then misread as a
	 * type ("Couldn't resolve reference to NamedType"). A model that hit it at file scope moved the
	 * const into the task and concluded that file-scope consts are not allowed -- they are; the type was
	 * what was missing.
	 */
	private SyntaxErrorMessage constNeedsType(SyntaxErrorSite site) {
		boolean assignAfterConst = (site.saysStartsWith("no viable alternative at input '='")
				|| site.saysStartsWith("missing RULE_ID at '='"))
				&& "const".equals(SyntaxErrorTokens.previousToken(site.exc, 2));
		if (!assignAfterConst) {
			return null;
		}

		String name = SyntaxErrorTokens.previousToken(site.exc, 1);
		return new SyntaxErrorMessage(
				"Syntax error: a `const` needs a type — write `const u32 " + name
						+ " = ...;` (or `int<N>`, `uint<N>`, `bool` ...), not `const " + name
						+ " = ...;`. A typed `const` is allowed at file scope, in a task, and as "
						+ "a local.",
				SYNTAX_ERROR_CONST_NEEDS_TYPE);
	}

	/** A lexer error about a single-quoted string, and an array value written without curly braces. */
	private SyntaxErrorMessage lexerOrArrayBrace(SyntaxErrorSite site) {
		if (site.exc == null) {
			String msg = site.context.getDefaultMessage();
			if (msg.startsWith("mismatched character") && msg.endsWith("expecting '''")) {
				return new SyntaxErrorMessage(
						"Syntax error: expected one character surrounded by single quotes, for strings use double quotes",
						SYNTAX_ERROR_SINGLE_QUOTE);
			}
			return null;
		}

		if (site.exc instanceof NoViableAltException && isValueRule(site.context.getCurrentNode())) {
			return new SyntaxErrorMessage("Syntax error: expected curly braces { } for array",
					SYNTAX_ERROR_ARRAY_BRACE);
		}
		return null;
	}

	/** True when the parser stopped on a call of the grammar's {@code Value} rule. */
	private static boolean isValueRule(INode node) {
		if (node == null || !(node.getGrammarElement() instanceof RuleCall)) {
			return false;
		}
		RuleCall call = (RuleCall) node.getGrammarElement();
		return "Value".equals(call.getRule().getName());
	}
}
