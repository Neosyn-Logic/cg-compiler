/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.tests.SyntaxErrorChecks.TASK;
import static com.neosyn.cg.tests.SyntaxErrorChecks.messagesOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.neosyn.cg.cg.Module;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.resource.Resource.Diagnostic;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the wording of the targeted syntax-error messages: empty angle brackets, a {@code const} without a
 * type, shapes from other languages, statements outside a function, {@code ...} in place of code and the
 * modifier order.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class CgSyntaxMessageTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	private void assertMessage(String source, String... fragments) throws Exception {
		SyntaxErrorChecks.assertMessage(parseHelper, source, fragments);
	}

	private void assertNotMessage(String source, String fragment) throws Exception {
		SyntaxErrorChecks.assertNotMessage(parseHelper, source, fragment);
	}

	// ==================== EMPTY ANGLE BRACKETS (`<>`) ====================

	private static final String EMPTY_ANGLE = "`<>` is empty";

	/**
	 * `new T<>()` meaning "the defaults" must not report only
	 * "no viable alternative at input '>'". The same message comes from `task T<>` and
	 * `int<>`, and from nothing else measured, so all three name the fix.
	 */
	@Test
	public void testEmptyAngleBracketsOnInstantiationNamesTheFix() throws Exception {
		assertEmptyAngle(
				"package test;\n"
				+ "task T<int N = 4> { void loop() { } }\n"
				+ "network W {\n"
				+ "    t = new T<>();\n"
				+ "}\n");
	}

	@Test
	public void testEmptyAngleBracketsWithSpaceAndOnTaskAndType() throws Exception {
		assertEmptyAngle("package test;\ntask T<int N = 4> { void loop() { } }\n"
				+ "network W {\n    t = new T< >();\n}\n");
		assertEmptyAngle("package test;\ntask T<> {\n    void loop() { }\n}\n");
		assertEmptyAngle("package test;\ntask T {\n    void loop() { int<> x = 0; }\n}\n");
	}

	/** The control: a malformed comparison is a different error and must not get this advice. */
	@Test
	public void testMalformedComparisonIsNotAnEmptyAngle() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task T {\n"
				+ "    in stream u8 a;\n"
				+ "    void loop() { u8 v = a.read(); if (v > ) { } }\n"
				+ "}\n");
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("fixture sanity: it is a syntax error", errors.isEmpty());
		assertFalse("a comparison error is not an empty `<>`: " + messagesOf(errors),
				messagesOf(errors).contains(EMPTY_ANGLE));
	}

	private void assertEmptyAngle(String source) throws Exception {
		Module result = parseHelper.parse(source);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertTrue("the diagnostic must name the empty brackets and the fix: " + messagesOf(errors),
				messagesOf(errors).contains(EMPTY_ANGLE) && messagesOf(errors).contains("`new T()`"));
	}

	// ==================== `const` WITHOUT A TYPE ====================

	private static final String CONST_TYPE = "a `const` needs a type";

	private static final String BODY_BRACES = "a body needs braces";

	/**
	 * `const FRAME = 32768;` must say the TYPE is missing: a model otherwise concludes that
	 * file-scope consts are not allowed and moves it into the task. They are allowed.
	 */
	@Test
	public void testConstWithoutTypeNamesTheType() throws Exception {
		assertMessage("package test;\nconst FRAME = 32768;\n" + TASK.replace("BODY", ""), CONST_TYPE,
				"`const u32 FRAME = ...;`");
		assertMessage("package test;\n" + TASK.replace("in stream u8 a;", "const K = 3;\n    in stream u8 a;")
				.replace("BODY", ""), CONST_TYPE, "`const u32 K = ...;`");
		assertMessage("package test;\n" + TASK.replace("BODY", "const K = 3;"), CONST_TYPE,
				"`const u32 K = ...;`");
	}

	/** The control, and the fact the message states: a TYPED const is fine at file scope. */
	@Test
	public void testTypedFileScopeConstParses() throws Exception {
		Module result = parseHelper.parse(
				"package test;\nconst u32 FRAME = 32768;\n" + TASK.replace("BODY", "u32 f = FRAME;"));
		assertTrue("a typed file-scope const must parse: " + messagesOf(result.eResource().getErrors()),
				result.eResource().getErrors().isEmpty());
	}

	/** One-statement bodies parse; they are not refused with "a body needs braces". */
	@Test
	public void testBracelessBodiesParse() throws Exception {
		for (String body : new String[] { "for (u8 i = 0; i < 4; i++) v = v + 1;",
				"while (v > 3) v = v - 1;", "if (v > 3) v = 0;", "if (v > 3) { v = 0; } else v = 1;",
				"if (v > 3) v = 0; else if (v > 1) v = 1; else v = 2;" }) {
			Module m = parseHelper.parse("package test;\n" + TASK.replace("BODY", body));
			assertTrue(body + " must parse: " + messagesOf(m.eResource().getErrors()),
					m.eResource().getErrors().isEmpty());
		}
	}

	/** As in C, an `else` belongs to the NEAREST `if`: `if (a) if (b) x; else y;` -> the inner one. */
	@Test
	public void testDanglingElseBindsToTheInnerIf() throws Exception {
		Module m = parseHelper.parse("package test;\n"
				+ TASK.replace("BODY", "if (v > 3) if (v > 5) v = 0; else v = 1;"));
		assertTrue(messagesOf(m.eResource().getErrors()), m.eResource().getErrors().isEmpty());
		java.util.List<com.neosyn.cg.cg.StatementIf> ifs = org.eclipse.xtext.EcoreUtil2.eAllOfType(m,
				com.neosyn.cg.cg.StatementIf.class);
		assertEquals("outer + inner if", 2, ifs.size());
		assertEquals("the outer if has no else", 1, ifs.get(0).getBranches().size());
		assertEquals("the inner if holds the else", 2, ifs.get(1).getBranches().size());
	}

	/** The C `};` after an enum or struct, a trailing `,` in an enum, `0xA5u`. */
	@Test
	public void testCHabitsInDeclarationsParse() throws Exception {
		Module m = parseHelper.parse("package test;\nenum Mode { IDLE, RUN, };\nstruct P { u8 a; };\n"
				+ "const u8 K = 0xA5u;\n" + TASK.replace("BODY", "v = 3u;"));
		assertTrue(messagesOf(m.eResource().getErrors()), m.eResource().getErrors().isEmpty());
	}

	/** Controls: other missing tokens keep the parser's own message. */
	@Test
	public void testOtherMissingTokensAreNotBraceAdvice() throws Exception {
		assertNotMessage("package test;\n" + TASK.replace("BODY", "b.write(v;"), BODY_BRACES);
		assertNotMessage("package test;\ntask T\n    in stream u8 a;\n}\n", BODY_BRACES);
	}

	// ==================== SHAPES FROM OTHER LANGUAGES ====================

	/**
	 * `task Disparity[int W : 32]` must not give only "mismatched input '['
	 * expecting '{'": the message gives the C⏚ spelling, with the task's own name.
	 */
	@Test
	public void testGenericInBracketsNamesTheAngleForm() throws Exception {
		assertMessage("package p;\ntask D[int W : 32] { in stream u8 a; out stream u8 y;\n"
				+ "  void loop() { y.write(a.read()); } }\n",
				"ANGLE brackets", "task D<int W = 32>", "new D<64>()");
	}

	/** C⏚ has no do-while; the message gives the equivalent loop. */
	@Test
	public void testDoWhileGetsTheWhileTrueForm() throws Exception {
		assertMessage("package p;\ntask T { in u8 a; out u8 y;\n"
				+ "  void loop() { do { y.write(a.read()); } while (true); } }\n",
				"has no `do", "while (true)");
	}

	/** `sizeof(u8)` (C's size of a type) was "no viable alternative at input 'u8'". */
	@Test
	public void testSizeofOfATypeSaysSizeofTakesAConstant() throws Exception {
		assertMessage("package p;\ntask T { out u8 y;\n  void loop() { y.write(sizeof(u8)); } }\n",
				"sizeof needs a compile-time constant", "not C's size of a type");
	}

	// ==================== STATEMENT OUTSIDE A FUNCTION ====================
	// The 11-11 pod re-measure: a C-style `while (1) { ... }` written straight into the task body was
	// told "`while` is a reserved word ... rename it".

	@Test
	public void testWhileInATaskBodyGoesInsideLoop() throws Exception {
		assertMessage("package p;\ntask T { in stream u8 x; out stream u8 y;\n  u8 i;\n"
				+ "  while (true) {\n    y.write(x.read());\n  }\n}\n",
				"`while` starts a statement", "void loop() {");
		assertNotMessage("package p;\ntask T { in stream u8 x; out stream u8 y;\n  u8 i;\n"
				+ "  while (true) {\n    y.write(x.read());\n  }\n}\n", "rename it");
	}

	@Test
	public void testReturnAndAssignmentInATaskBodyGoInsideLoop() throws Exception {
		assertMessage("package p;\ntask T { out stream u8 y;\n  return;\n}\n", "`return` starts a statement");
		assertMessage("package p;\ntask T { out stream u8 y;\n  u8 i;\n  i = 3;\n}\n",
				"this assignment is a statement", "`u8 s = 5;`", "void loop() {");
		assertMessage("package p;\ntask T { in stream u8 x; out stream u8 y;\n  y.write(x.read());\n}\n",
				"this is a statement");
	}

	/** An instance created inside a TASK is named as such, not called "an assignment". */
	@Test
	public void testTaskCannotCreateInstances() throws Exception {
		assertMessage("package p;\ntask T { in push u8 a; out push u8 y;\n"
				+ "  d = new task { in push u8 q; out push u8 r; void loop() { r.write(q.read()); } };\n"
				+ "  void loop() { y.write(a.read()); }\n}\n",
				"a task cannot create instances", "move `d = new task {...};` into the network");
		assertMessage("package p;\ntask I { in push u8 a; out push u8 y; void loop() { y.write(a.read()); } }\n"
				+ "task T { in push u8 a; out push u8 y;\n  d = new I();\n  void loop() { y.write(a.read()); }\n}\n",
				"a task cannot create instances", "move `d = new I(...);` into the network");
		assertNotMessage("package p;\ntask T { out push u8 y;\n  u8 i;\n  i = 3;\n}\n", "cannot create instances");
	}

	@Test
	public void testStatementInANetworkBodyGoesInATask() throws Exception {
		assertMessage("package p;\ntask A { out push u8 y; void loop() { y.write(1); } }\n"
				+ "network N { out push u8 o;\n  a = new A();\n  this.o.reads(a.y);\n"
				+ "  for (int i = 0; i < 2; i++) { }\n}\n", "a network body holds no code");
	}

	/**
	 * A reserved word naming an INSTANCE was told "a network body holds no code: only ports,
	 * instances (`a = new A();`) ..." -- the shape the reader wrote. The parser stops at the word
	 * (`idle`, `fence`) or at the `=` after it (`push`): both name the word.
	 */
	@Test
	public void testAReservedWordAsAnInstanceNameIsNamed() throws Exception {
		for (String w : new String[] { "idle", "fence", "push", "while" }) {
			String src = "package p;\ntask T { out bool y; void loop() { y = true; } }\n"
					+ "network K { out bool y;\n  " + w + " = new T();\n  this.reads(" + w + ".y);\n}\n";
			assertMessage(src, "`" + w + "` is a reserved word and cannot name an instance", "`" + w + "_0`");
			assertNotMessage(src, "holds no code");
		}
	}

	/** A keyword used as a DECLARED name keeps the rename hint. */
	@Test
	public void testAKeywordAsANameStillGetsTheRenameHint() throws Exception {
		assertMessage("package p;\ntask T { in stream u8 x; out stream u8 y;\n  u8 while;\n"
				+ "  void loop() { y.write(x.read()); }\n}\n", "reserved word", "rename it");
	}

	/**
	 * A reserved word as a PORT name, one word per class (protocol, declaration keyword,
	 * statement keyword) in every port position. Each must name the word and say to rename it.
	 * Measured with tools/qa/repro/T1/run.sh: 112 of 119 shapes already did; the 7 that did not
	 * are the `const` ones, pinned by the next test.
	 */
	@Test
	public void testT1AReservedWordAsAPortNameIsNamedInEveryPortPosition() throws Exception {
		for (String w : new String[] { "framed", "typedef", "fence" }) {
			for (String decl : new String[] { "in u8 W;", "out u8 W;", "in push u16 W;", "out push bool W;",
					"in stream u8 W;", "out stream u8 W;", "push { in u8 W; out u8 q; }" }) {
				String src = "package p;\ntask P {\n  in u16 din;\n  " + decl.replace("W", w) + "\n}\n";
				assertMessage(src, "`" + w + "` is a reserved word", "rename it");
			}
		}
	}

	/**
	 * `const` used AS A PORT NAME (`in u8 const;`) must not be told "`const` is a modifier and goes
	 * BEFORE the type -- write `const u16 name`": that advice is about a modifier the user never wrote as
	 * one, so it must not fire on the token alone. A `const` followed by `;` IS the name,
	 * so it gets the reserved-word message every other keyword gets in that position.
	 */
	@Test
	public void testT1ConstAsAPortNameIsAReservedWordNotAModifierOrder() throws Exception {
		for (String decl : new String[] { "in u8 const;", "out u8 const;", "in push u16 const;",
				"out push bool const;", "in stream u8 const;", "out stream u8 const;",
				"push { in u8 const; out u8 q; }" }) {
			String src = "package p;\ntask P {\n  in u16 din;\n  " + decl + "\n}\n";
			assertMessage(src, "`const` is a reserved word", "rename it");
			assertNotMessage(src, "goes BEFORE the type");
		}
		// a state variable and a local named `const`: the same mistake, the same message
		assertMessage("package p;\ntask P { in u8 x; out u8 y;\n  u8 const;\n  void loop() { y.write(x.read()); }\n}\n",
				"`const` is a reserved word", "rename it");
		assertMessage("package p;\ntask P { in u8 x; out u8 y;\n  void loop() { u8 const = x.read(); y.write(1); "
				+ "}\n}\n",
				"`const` is a reserved word", "rename it");
	}

	/**
	 * The discrimination control for the test above: `const` written AFTER the type and
	 * followed by the declared name keeps the modifier-order advice, in a task, a network and at
	 * file scope (the function and local shapes are pinned in the MODIFIER ORDER section).
	 */
	@Test
	public void testT47ConstAfterTheTypeKeepsTheOrderAdviceInEveryScope() throws Exception {
		String task = "package p;\ntask P { in u8 x; out u8 y;\n  u8 const X = 1;\n  void loop() { y.write(x.read()); "
				+ "}\n}\n";
		String net = "package p;\ntask A { in u8 x; out u8 y; void loop() { y.write(x.read()); } }\n"
				+ "network P { in u8 x; out u8 y;\n  u8 const X = 1;\n  a = new A();\n  a.reads(x); "
				+ "this.reads(a.y);\n}\n";
		String file = "package p;\nuint<12> const X = 1;\ntask P { in u8 x; out u8 y; void loop() { "
				+ "y.write(x.read()); } }\n";
		for (String src : new String[] { task, net, file }) {
			assertMessage(src, "`const` is a modifier and goes BEFORE the type", "`const u16 name`");
			assertNotMessage(src, "`const` is a reserved word");
		}
	}

	// ==================== `...` IN PLACE OF CODE ====================
	// The four shapes are taken from the 11-11 base-model re-measure (failbreak/*.src).

	/** A body elided as `{ ... }` (m1 Gain.cg:4). */
	@Test
	public void testEllipsisBodyIsNamedAPlaceholder() throws Exception {
		assertMessage("package p;\ntask Gain { ... }\n", "`...` is a placeholder", "send each changed file complete");
	}

	/** A bare `...` line among members (m2 Demo.cg:5, an inline task). */
	@Test
	public void testEllipsisLineInATaskIsNamedAPlaceholder() throws Exception {
		assertMessage("package p;\nnetwork Demo {\n  driver = new task {\n    bool finished;\n    ...\n  };\n}\n",
				"`...` is a placeholder");
	}

	/** `return ...;` (m1 Gain.cg:3). */
	@Test
	public void testEllipsisExpressionIsNamedAPlaceholder() throws Exception {
		assertMessage("package p;\ntask T { out u8 y;\n  u8 f(u8 x) { return ...; }\n"
				+ "  void loop() { y.write(f(1)); } }\n", "`...` is a placeholder");
	}

	/** A `...` line among statements, the error landing on the `}` after it (m4 ModuleMedian.cg:60). */
	@Test
	public void testEllipsisStatementIsNamedAPlaceholder() throws Exception {
		assertMessage("package p;\ntask T { in u8 a; out u8 y;\n  void loop() {\n    u8 v = a.read();\n"
				+ "    ...\n  }\n}\n", "`...` is a placeholder");
	}

	/**
	 * A `...` right before a `}` lets recovery eat that `}`; the errors that follow,
	 * lines later, must not read "no viable alternative at input '.'" or "extraneous input '}'
	 * expecting EOF". Every one of them names the placeholder and its line.
	 */
	@Test
	public void testErrorsAfterAnEllipsisNameItsLine() throws Exception {
		String src = "package p;\ntask T { out push int<32> y0;\n"
				+ "  void loop() { int<32> s0 = 0; int i;\n"
				+ "    for (i = 0; i < 8; i++) { s0 = s0 + 1;\n"
				+ "      ...\n"
				+ "    }\n"
				+ "    y0.write(s0);\n"
				+ "  } }\n";
		EList<Diagnostic> errors =
				parseHelper.parse(src).eResource().getErrors();
		assertFalse("fixture sanity: it is a syntax error", errors.isEmpty());
		for (Diagnostic d : errors) {
			assertTrue("every error names the placeholder: " + messagesOf(errors),
					d.getMessage().contains("is a placeholder"));
			if (d.getLine() != 5) {
				assertTrue("a later error names the line of the `...`: " + d.getMessage(),
						d.getMessage().contains("after the `...` at line 5"));
			}
		}
	}

	/** No `...` anywhere before the error: the follow-on message never appears. */
	@Test
	public void testNoEllipsisBeforeTheErrorNoFollowOnMessage() throws Exception {
		assertNotMessage("package p;\ntask T { in u8 a; out u8 y;\n"
				+ "  void loop() { u8 v = a.read()\n    y.write(v); }\n  // ...\n}\n", "after the `...`");
	}

	/** `// ...` is a comment and `"..."` a string: an unrelated error near them is not a placeholder. */
	@Test
	public void testEllipsisInACommentOrStringIsNotAPlaceholder() throws Exception {
		assertNotMessage("package p;\ntask T { in u8 a; out u8 y;\n  // ...\n"
				+ "  void loop() { u8 v = a.read()\n    y.write(v); } }\n", "is a placeholder");
		assertNotMessage("package p;\ntask T { in u8 a; out u8 y;\n"
				+ "  void loop() { print(\"...\"); u8 v = a.read()\n    y.write(v); } }\n", "is a placeholder");
	}

	/** A `switch` parses; it is not refused with an if/else hint. */
	@Test
	public void testSwitchParses() throws Exception {
		String src = "package p;\ntask T { in u8 a; out u8 y;\n  enum St { A, B }\n  St s;\n"
				+ "  void loop() { u8 v = a.read();\n    switch (s) { case A: y.write(v); break; "
				+ "case B: { y.write(1); break; } default: y.write(2); }\n  } }\n";
		String messages = messagesOf(parseHelper.parse(src).eResource().getErrors());
		assertTrue("a switch must parse: " + messages, messages.isEmpty());
	}

	/** A `break` that is not the case's last statement is a syntax error that names the line. */
	@Test
	public void testBreakInTheMiddleOfACaseIsRefused() throws Exception {
		String src = "package p;\ntask T { in u8 a; out u8 y;\n  u2 s;\n"
				+ "  void loop() { switch (s) { case 0: break; y.write(1); } } }\n";
		String messages = messagesOf(parseHelper.parse(src).eResource().getErrors());
		assertFalse("must be refused", messages.isEmpty());
	}

	/**
	 * Control: `do` is not a keyword, so a signal may be named `do` (data out). A parse that
	 * fails AT that name -- here a missing `;` before it -- is not a do-while.
	 */
	@Test
	public void testSignalNamedDoIsNotDoWhileAdvice() throws Exception {
		assertNotMessage("package p;\ntask T { in u8 a; out u8 y; u8 do;\n"
				+ "  void loop() { u8 v = a.read()\n    do = v; y.write(do); } }\n",
				"has no `do");
	}

	// ==================== MODIFIER ORDER (`const`) ====================

	/**
	 * `const` is a modifier and the grammar reads it BEFORE the type. Writing the type
	 * first is the C/Java habit and the shape a model reaches for, and it must not produce
	 * cascading "no viable alternative" messages that never say "order".
	 */
	@Test
	public void testConstAfterTypeOnMemberNamesTheOrder() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task Wrong {\n"
				+ "    in u8 x; out u8 y;\n"
				+ "    u16 const twice(u8 v) { return (u16)(v * 2); }\n"  // type BEFORE const
				+ "    void loop() { y.write((u8) twice(x.read())); }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for `const` after the type", errors.isEmpty());
		assertTrue(
				"The diagnostic must say the modifier comes BEFORE the type, not just name the "
				+ "token. Actual: " + messagesOf(errors),
				messagesOf(errors).contains("`const` is a modifier and goes BEFORE the type"));
	}

	/**
	 * The same rule applies to a local: `StatementVariable` also reads the modifier first.
	 * The PARSER message differs though -- a local yields "extraneous input 'const'"
	 * where a member yields "no viable alternative" -- so this is not a duplicate of the
	 * test above; it pins the second branch, which the first version of the fix missed.
	 */
	@Test
	public void testConstAfterTypeOnLocalNamesTheOrder() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task WrongLocal {\n"
				+ "    in u8 x; out u8 y;\n"
				+ "    void loop() {\n"
				+ "        u8 const k = 2;\n"  // type BEFORE const
				+ "        y.write((u8)(x.read() + k));\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for `const` after the type", errors.isEmpty());
		assertTrue(
				"A local declaration must get the same order advice. Actual: " + messagesOf(errors),
				messagesOf(errors).contains("`const` is a modifier and goes BEFORE the type"));
	}

	/**
	 * Negative control: the CORRECT order must still parse clean. Without this, a message
	 * fired unconditionally on the token would pass the two tests above.
	 */
	@Test
	public void testConstBeforeTypeParsesClean() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task Right {\n"
				+ "    in u8 x; out u8 y;\n"
				+ "    const u16 twice(u8 v) { return (u16)(v * 2); }\n"
				+ "    void loop() { y.write((u8) twice(x.read())); }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		assertTrue("`const` before the type must parse with no syntax errors: "
				+ messagesOf(result.eResource().getErrors()),
				result.eResource().getErrors().isEmpty());
	}

	/**
	 * The point of the whole fix: the two ORDERING errors must be told apart. A file-scope
	 * declaration written after the first entity is a different mistake with a different
	 * remedy, and from the raw parser message the two were indistinguishable -- which
	 * invited the user to look in exactly the wrong place.
	 */
	@Test
	public void testFileScopeOrderingIsNotConfusedWithModifierOrdering() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task First {\n"
				+ "    in u8 x; out u8 y;\n"
				+ "    void loop() { y.write(x.read()); }\n"
				+ "}\n"
				+ "const u8 SHARED = 7;\n"  // file-scope decl AFTER the first entity
		);
		assertNotNull("Parse result should not be null", result);
		// Declarations may come in any order -- this parses.
		String msgs = messagesOf(result.eResource().getErrors());
		assertTrue("a file-scope declaration after the first entity must parse: " + msgs, msgs.isEmpty());
	}
}
