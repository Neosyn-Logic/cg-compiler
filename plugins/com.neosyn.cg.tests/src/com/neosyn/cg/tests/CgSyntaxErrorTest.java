/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.resource.Resource.Diagnostic;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.google.inject.Inject;
import com.neosyn.cg.cg.Module;

/**
 * Unit tests for Cx syntax error detection.
 * These tests verify that the parser correctly identifies syntax errors.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class CgSyntaxErrorTest {

    @Inject
    private ParseHelper<Module> parseHelper;

    // ==================== MISSING SEMICOLON TESTS ====================

    @Test
    public void testMissingSemicolonInVariableDeclaration() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task MissingSemicolon {\n" +
            "    u8 x = 5\n" +  // Missing semicolon
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for missing semicolon", errors.isEmpty());
    }

    @Test
    public void testMissingSemicolonInStatement() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task MissingSemicolon {\n" +
            "    in u8 inp; out u8 outp;\n" +
            "    void loop() {\n" +
            "        u8 x = inp.read()\n" +  // Missing semicolon
            "        outp.write(x);\n" +
            "    }\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for missing semicolon", errors.isEmpty());
    }

    @Test
    public void testMissingSemicolonAfterPortDeclaration() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task MissingSemicolon {\n" +
            "    in u8 inp\n" +  // Missing semicolon
            "    out u8 outp;\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for missing semicolon", errors.isEmpty());
    }

    // ==================== MISSING BRACE TESTS ====================

    @Test
    public void testMissingClosingBrace() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task MissingBrace {\n" +
            "    in u8 inp;\n" +
            // Missing closing brace
            ""
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for missing closing brace", errors.isEmpty());
    }

    @Test
    public void testMissingOpeningBrace() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task MissingBrace\n" +  // Missing opening brace
            "    in u8 inp;\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for missing opening brace", errors.isEmpty());
    }

    // ==================== MISSING PACKAGE TESTS ====================

    @Test
    public void testMissingPackageDeclaration() throws Exception {
        Module result = parseHelper.parse(
            // Missing package declaration
            "task NoPackage {\n" +
            "    in u8 inp;\n" +
            "}\n"
        );
        // Redesign #3 / T258 (11-10): `package` is optional -- the file takes it from its folder
        // (CgUtil.packageOf). It used to be required, and its absence was reported as "a `}` is
        // missing above this line" on line 1.
        assertNotNull(result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertTrue("a file without `package` must parse: " + errors, errors.isEmpty());
        assertNull(result.getPackage());
    }

    // ==================== INVALID TOKEN TESTS ====================

    @Test
    public void testInvalidKeyword() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "taks InvalidKeyword {\n" +  // Typo: 'taks' instead of 'task'
            "    in u8 inp;\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for invalid keyword", errors.isEmpty());
    }

    @Test
    public void testInvalidPortDirection() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task InvalidPort {\n" +
            "    input u8 inp;\n" +  // 'input' instead of 'in'
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for invalid port direction", errors.isEmpty());
    }

    // ==================== VALID CODE TESTS (NO ERRORS) ====================

    @Test
    public void testValidEmptyTask() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task ValidTask {\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertTrue("Valid task should have no syntax errors: " + errors, errors.isEmpty());
    }

    @Test
    public void testValidTaskWithPorts() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task ValidTask {\n" +
            "    in u8 inp;\n" +
            "    out u8 outp;\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertTrue("Valid task should have no syntax errors: " + errors, errors.isEmpty());
    }

    @Test
    public void testValidTaskWithLoop() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task ValidTask {\n" +
            "    in u8 inp;\n" +
            "    out u8 outp;\n" +
            "    void loop() {\n" +
            "        outp.write(inp.read());\n" +
            "    }\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertTrue("Valid task should have no syntax errors: " + errors, errors.isEmpty());
    }

    @Test
    public void testValidNetwork() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "network ValidNetwork {\n" +
            "    in u8 inp;\n" +
            "    out u8 outp;\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertTrue("Valid network should have no syntax errors: " + errors, errors.isEmpty());
    }

    @Test
    public void testValidBundle() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "bundle ValidBundle {\n" +
            "    const u8 VALUE = 42;\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertTrue("Valid bundle should have no syntax errors: " + errors, errors.isEmpty());
    }

    // ==================== EXPRESSION SYNTAX TESTS ====================

    @Test
    public void testMissingOperand() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task MissingOperand {\n" +
            "    in u8 inp; out u8 outp;\n" +
            "    void loop() {\n" +
            "        outp.write(inp.read() + );\n" +  // Missing second operand
            "    }\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for missing operand", errors.isEmpty());
    }

    @Test
    public void testUnmatchedParenthesis() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task UnmatchedParen {\n" +
            "    in u8 inp; out u8 outp;\n" +
            "    void loop() {\n" +
            "        outp.write((inp.read();\n" +  // Missing closing parenthesis
            "    }\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertFalse("Should have syntax errors for unmatched parenthesis", errors.isEmpty());
    }

    // ==================== EMPTY ANGLE BRACKETS (`<>`) ====================

    private static final String EMPTY_ANGLE = "`<>` is empty";

    /**
     * `new T<>()` meaning "the defaults" (a model-authoring trial, 2026-09-24) reported only
     * "no viable alternative at input '>'". The same message comes from `task T<>` and
     * `int<>`, and from nothing else measured, so all three name the fix.
     */
    @Test
    public void testEmptyAngleBracketsOnInstantiationNamesTheFix() throws Exception {
        assertEmptyAngle(
            "package test;\n" +
            "task T<int N = 4> { void loop() { } }\n" +
            "network W {\n" +
            "    t = new T<>();\n" +
            "}\n");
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
            "package test;\n" +
            "task T {\n" +
            "    in stream u8 a;\n" +
            "    void loop() { u8 v = a.read(); if (v > ) { } }\n" +
            "}\n");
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

    private static final String TASK = "task T {\n    in stream u8 a;\n    out stream u8 b;\n"
        + "    void loop() {\n        u8 v = a.read();\n        BODY\n        b.write(v);\n    }\n}\n";

    /**
     * `const FRAME = 32768;` (a model-authoring trial, 2026-09-24): the model concluded file-scope
     * consts are not allowed and moved it into the task. They are; the TYPE was missing.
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

    /** Redesign #4b: one-statement bodies parse (they were refused with "a body needs braces"). */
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

    /** Redesign #4b: the C `};` after an enum or struct, a trailing `,` in an enum, `0xA5u`. */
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

    private void assertMessage(String source, String... fragments) throws Exception {
        String messages = messagesOf(parseHelper.parse(source).eResource().getErrors());
        for (String fragment : fragments) {
            assertTrue("expected `" + fragment + "` in: " + messages, messages.contains(fragment));
        }
    }

    private void assertNotMessage(String source, String fragment) throws Exception {
        String messages = messagesOf(parseHelper.parse(source).eResource().getErrors());
        assertFalse("fixture sanity: it is a syntax error", messages.isEmpty());
        assertFalse("`" + fragment + "` must not appear in: " + messages, messages.contains(fragment));
    }

    // ==================== M2: SHAPES FROM OTHER LANGUAGES (2026-09-30) ====================

    /**
     * A model wrote `task Disparity[int W : 32]` and got only "mismatched input '['
     * expecting '{'". The message now gives the C⏚ spelling, with the task's own name.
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

    /** TRAPS T235: `sizeof(u8)` (C's size of a type) was "no viable alternative at input 'u8'". */
    @Test
    public void testSizeofOfATypeSaysSizeofTakesAConstant() throws Exception {
        assertMessage("package p;\ntask T { out u8 y;\n  void loop() { y.write(sizeof(u8)); } }\n",
                "sizeof needs a compile-time constant", "not C's size of a type");
    }

    // ==================== STATEMENT OUTSIDE A FUNCTION (T263, S217) ====================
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

    @Test
    public void testStatementInANetworkBodyGoesInATask() throws Exception {
        assertMessage("package p;\ntask A { out push u8 y; void loop() { y.write(1); } }\n"
                + "network N { out push u8 o;\n  a = new A();\n  this.o.reads(a.y);\n"
                + "  for (int i = 0; i < 2; i++) { }\n}\n", "a network body holds no code");
    }

    /**
     * T309: a reserved word naming an INSTANCE was told "a network body holds no code: only ports,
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
     * T1: a reserved word as a PORT name, one word per class (protocol, declaration keyword,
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
     * T1 x T47: `const` used AS A PORT NAME (`in u8 const;`) was told "`const` is a modifier and goes
     * BEFORE the type -- write `const u16 name`": the T47 branch fired on the token alone, and the
     * advice is about a modifier the user never wrote as one. A `const` followed by `;` IS the name,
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
        assertMessage("package p;\ntask P { in u8 x; out u8 y;\n  void loop() { u8 const = x.read(); y.write(1); }\n}\n",
                "`const` is a reserved word", "rename it");
    }

    /**
     * T47, the discrimination control for the test above: `const` written AFTER the type and
     * followed by the declared name keeps the modifier-order advice, in a task, a network and at
     * file scope (the function and local shapes are pinned in the MODIFIER ORDER section).
     */
    @Test
    public void testT47ConstAfterTheTypeKeepsTheOrderAdviceInEveryScope() throws Exception {
        String task = "package p;\ntask P { in u8 x; out u8 y;\n  u8 const X = 1;\n  void loop() { y.write(x.read()); }\n}\n";
        String net = "package p;\ntask A { in u8 x; out u8 y; void loop() { y.write(x.read()); } }\n"
                + "network P { in u8 x; out u8 y;\n  u8 const X = 1;\n  a = new A();\n  a.reads(x); this.reads(a.y);\n}\n";
        String file = "package p;\nuint<12> const X = 1;\ntask P { in u8 x; out u8 y; void loop() { y.write(x.read()); } }\n";
        for (String src : new String[] { task, net, file }) {
            assertMessage(src, "`const` is a modifier and goes BEFORE the type", "`const u16 name`");
            assertNotMessage(src, "`const` is a reserved word");
        }
    }

    // ==================== `...` IN PLACE OF CODE (S216) ====================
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
     * T264 (S217): a `...` right before a `}` lets recovery eat that `}`; the errors that follow,
     * lines later, used to read "no viable alternative at input '.'" and "extraneous input '}'
     * expecting EOF". Every one of them now names the placeholder and its line.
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

    /** Redesign #4: `switch` parses (it was refused with an if/else hint, TRAPS T171). */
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
     * first is the C/Java habit and the shape a model reaches for, and it used to produce
     * three cascading "no viable alternative" messages, none of which said "order".
     */
    @Test
    public void testConstAfterTypeOnMemberNamesTheOrder() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task Wrong {\n" +
            "    in u8 x; out u8 y;\n" +
            "    u16 const twice(u8 v) { return (u16)(v * 2); }\n" +  // type BEFORE const
            "    void loop() { y.write((u8) twice(x.read())); }\n" +
            "}\n"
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
            "package test;\n" +
            "task WrongLocal {\n" +
            "    in u8 x; out u8 y;\n" +
            "    void loop() {\n" +
            "        u8 const k = 2;\n" +  // type BEFORE const
            "        y.write((u8)(x.read() + k));\n" +
            "    }\n" +
            "}\n"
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
            "package test;\n" +
            "task Right {\n" +
            "    in u8 x; out u8 y;\n" +
            "    const u16 twice(u8 v) { return (u16)(v * 2); }\n" +
            "    void loop() { y.write((u8) twice(x.read())); }\n" +
            "}\n"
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
            "package test;\n" +
            "task First {\n" +
            "    in u8 x; out u8 y;\n" +
            "    void loop() { y.write(x.read()); }\n" +
            "}\n" +
            "const u8 SHARED = 7;\n"  // file-scope decl AFTER the first entity
        );
        assertNotNull("Parse result should not be null", result);
        // Redesign #5 (11-10): declarations may come in any order -- this parses.
        String msgs = messagesOf(result.eResource().getErrors());
        assertTrue("a file-scope declaration after the first entity must parse: " + msgs, msgs.isEmpty());
    }

    private static String messagesOf(java.util.List<Diagnostic> errors) {
        StringBuilder sb = new StringBuilder();
        for (Diagnostic d : errors) {
            sb.append(d.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    // ==================== RESERVED WORDS ====================

    /**
     * `out push bool ack;` reported `mismatched input 'ack' expecting RULE_ID` — the token
     * named, and nothing to say WHY an ordinary-looking port name was refused. There is no
     * reserved-word list published anywhere the user can read, so the bare token was not
     * actionable. This exact shape shipped in the public docs for months.
     *
     * <p>Since Redesign #7 `ack` is a CONTEXTUAL keyword and that port is legal (see
     * {@link #contextualKeywordsAreNamesInEveryPosition}); the guard keeps the shape with a word
     * that is still reserved, `framed`.
     */
    @Test
    public void reservedWordAsPortNameSaysReservedWord() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task Q {\n" +
            "    properties { implementation: { type: \"external\" } }\n" +
            "    in  push u16 din;\n" +
            "    out push bool framed;\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        String msgs = messagesOf(result.eResource().getErrors());
        assertTrue("the diagnostic must say `framed` is reserved. Actual: " + msgs,
            msgs.contains("`framed` is a reserved word"));
    }

    /**
     * TRAPS T199(c): a network body missing its `}` and then `task M {` / `network M {` said
     * "`task` is a reserved word ... rename it" -- the one fix that cannot be right. It must say
     * a `}` is missing. A port really named `task` keeps the reserved-word message.
     */
    @Test
    public void aDeclarationAfterAnUnclosedBodySaysTheBraceIsMissing() throws Exception {
        for (String keyword : new String[] { "task", "network" }) {
            Module result = parseHelper.parse(
                "package test;\n" +
                "network N {\n" +
                "    in push u8 i;\n" +
                "    p = new task {\n" +
                "        in push u8 a; out push u8 b;\n" +
                "        void loop() { b.write(a.read()); }\n" +
                "    };\n" +
                "    p.reads(i);\n" +
                "\n" +
                keyword + " M {\n" +
                "    in push u8 i;\n" +
                "}\n"
            );
            assertNotNull(result);
            String msgs = messagesOf(result.eResource().getErrors());
            assertTrue(keyword + ": must say the brace is missing. Actual: " + msgs,
                msgs.contains("`" + keyword + " M` starts a new declaration") && msgs.contains("a `}` is missing"));
            assertFalse(keyword + ": must not say rename it. Actual: " + msgs, msgs.contains("rename it"));
        }
        Module port = parseHelper.parse("package test;\ntask Q {\n    in push u8 task;\n}\n");
        assertTrue(messagesOf(port.eResource().getErrors()).contains("`task` is a reserved word"));
    }

    /**
     * TRAPS T101: `properties` before `import` in a network or task body said "`import` is a
     * reserved word ... rename it (for example `import_`)" -- nothing was used as a name, and
     * the advice could not be followed. It must say the import is out of order.
     */
    @Test
    public void importAfterPropertiesSaysImportsGoFirst() throws Exception {
        Module network = parseHelper.parse(
            "package test;\n" +
            "network N {\n" +
            "    properties { test: { terminate: \"t.finished\" } }\n" +
            "    import test.T;\n" +
            "    t = new T();\n" +
            "}\n"
        );
        String nm = messagesOf(network.eResource().getErrors());
        assertTrue("a network must be told imports go first. Actual: " + nm,
            nm.contains("`import` is out of place") && nm.contains("imports go first"));
        assertFalse("...and not to rename `import`. Actual: " + nm, nm.contains("import_"));

        Module task = parseHelper.parse(
            "package test;\n" +
            "task T {\n" +
            "    properties { type: \"combinational\" }\n" +
            "    import test.Defs.*;\n" +
            "    out u8 y;\n" +
            "    void loop() { y.write(1); }\n" +
            "}\n"
        );
        String tm = messagesOf(task.eResource().getErrors());
        assertTrue("a task must be told imports go first. Actual: " + tm,
            tm.contains("`import` is out of place"));
    }

    /**
     * Three positions, three DIFFERENT parser messages for the same mistake — a port and a
     * local yield "mismatched input", a state variable yields "no viable alternative". All
     * three must reach the same advice, which is why the branch keys off the offending TOKEN
     * rather than off one message spelling.
     */
    @Test
    public void reservedWordIsRecognisedInEveryNamePosition() throws Exception {
        Module local = parseHelper.parse(
            "package test;\n" +
            "task L {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    void loop() { u8 push = x.read(); y.write(push); }\n" +
            "}\n"
        );
        assertTrue("a reserved word as a LOCAL must be named: "
            + messagesOf(local.eResource().getErrors()),
            messagesOf(local.eResource().getErrors()).contains("`push` is a reserved word"));

        Module state = parseHelper.parse(
            "package test;\n" +
            "task S {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    u8 stream;\n" +
            "    void loop() { y.write(x.read()); }\n" +
            "}\n"
        );
        assertTrue("a reserved word as a STATE VARIABLE must be named: "
            + messagesOf(state.eResource().getErrors()),
            messagesOf(state.eResource().getErrors()).contains("`stream` is a reserved word"));
    }

    /**
     * The keyword set is read from the LIVE grammar so it cannot drift, and Xtext counts
     * punctuation as keywords too — so the branch additionally requires the token to be
     * NAME-SHAPED. Without that, `(` and `;` would be announced as reserved words.
     *
     * <p>These controls also pin the ORDER of the branches: `const` and `[` are both
     * reserved/keyword tokens, and each has its own more specific advice that must still win.
     */
    @Test
    public void moreSpecificKeywordAdviceStillWins() throws Exception {
        Module constOrder = parseHelper.parse(
            "package test;\n" +
            "task C {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    u16 const f(u8 v) { return (u16) v; }\n" +
            "    void loop() { y.write(x.read()); }\n" +
            "}\n"
        );
        String cm = messagesOf(constOrder.eResource().getErrors());
        assertTrue("`const` must keep its modifier-order advice. Actual: " + cm,
            cm.contains("`const` is a modifier and goes BEFORE the type"));
        assertFalse("...and must NOT be demoted to the generic reserved-word message: " + cm,
            cm.contains("`const` is a reserved word"));

        // An array PORT is legal since 2026-09-09 (it fans out to one port per element),
        // so what used to be an advice check is now a control: it must parse cleanly.
        Module arr = parseHelper.parse(
            "package test;\n" +
            "task A {\n" +
            "    sync { in u8 W[4]; out u8 y; }\n" +
            "    void loop() { y.write(W[0].read()); }\n" +
            "}\n"
        );
        assertTrue("an array port must parse: " + messagesOf(arr.eResource().getErrors()),
            arr.eResource().getErrors().isEmpty());
    }

    /** An ordinary undefined name is NOT a reserved word and must not be called one. */
    @Test
    public void anOrdinaryUnknownNameIsNotCalledReserved() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task U {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    u8 counter;\n" +
            "    void loop() { counter = x.read(); y.write(counter); }\n" +
            "}\n"
        );
        assertTrue("an ordinary identifier must parse cleanly: "
            + messagesOf(result.eResource().getErrors()),
            result.eResource().getErrors().isEmpty());
    }

    // ==================== ARRAY DIMENSIONS IN A DECLARATION ====================

    /**
     * Models reach for array PORTS whenever a design carries weights or coefficients
     * (`in push int<32> W[32];` — a real devstral run did it even when handed a scaffold
     * whose ports it was told not to change). Rather than keep explaining why that is
     * rejected, the language accepts it: an array port fans out to one port per element,
     * which is what the old diagnostic told people to hand-write. Both the plain and the
     * `push` form must parse, since the report was about the `push` one.
     */
    @Test
    public void arrayPortsParse() throws Exception {
        Module bare = parseHelper.parse(
            "package test;\n" +
            "task Arr {\n" +
            "    sync { in int<32> W[4]; out u8 y; }\n" +
            "    void loop() { y.write((u8) W[0].read()); }\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", bare);
        assertTrue("a bare array port must parse: " + messagesOf(bare.eResource().getErrors()),
            bare.eResource().getErrors().isEmpty());

        Module push = parseHelper.parse(
            "package test;\n" +
            "task ArrPush {\n" +
            "    in push int<32> W[32];\n" +
            "    out push u8 y;\n" +
            "    void loop() { y.write((u8) W[31].read()); }\n" +
            "}\n"
        );
        assertTrue("the reported `push` form must parse: "
            + messagesOf(push.eResource().getErrors()),
            push.eResource().getErrors().isEmpty());
    }

    /** An array OUTPUT port is written through an index, which needed its own grammar slot. */
    @Test
    public void arrayOutputPortWriteParses() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task ArrOut {\n" +
            "    in push u8 x;\n" +
            "    out push u8 y[2];\n" +
            "    void loop() { u8 v = x.read(); y[0].write(v); y[1].write(v); }\n" +
            "}\n"
        );
        assertTrue("an indexed port write must parse: "
            + messagesOf(result.eResource().getErrors()),
            result.eResource().getErrors().isEmpty());
    }

    /**
     * The write-statement index shares its prefix with an assignment target, so the two are
     * only told apart after the brackets. This is the control that an ordinary indexed
     * ASSIGNMENT did not become a casualty of that change.
     */
    @Test
    public void indexedAssignmentStillParses() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task Asg {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    u8 acc[4];\n" +
            "    void loop() { acc[0] = x.read(); acc[1] = acc[0]; y.write(acc[1]); }\n" +
            "}\n"
        );
        assertTrue("an indexed assignment must still parse: "
            + messagesOf(result.eResource().getErrors()),
            result.eResource().getErrors().isEmpty());
    }

    /**
     * The SAME parser message comes from a struct field and from a typedef, which is why the
     * message must not say "there are no array ports" — that wording would be confidently
     * wrong here. Established by running each position, not inferred from the grammar.
     */
    @Test
    public void arrayStructFieldGetsTheSameRuleNotAPortSpecificOne() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "struct P { u8 a[2]; u8 b; }\n" +
            "task Arr {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    void loop() { y.write(x.read()); }\n" +
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        String msgs = messagesOf(result.eResource().getErrors());
        assertTrue("a struct-field array reaches the same message. Actual: " + msgs,
            msgs.contains("array dimensions are not allowed in this declaration"));
        assertFalse("...so the message must NOT claim this is about ports. Actual: " + msgs,
            msgs.contains("no array ports"));
    }

    /**
     * The controls that keep the rule honest: every position the message names as ALLOWED
     * must actually parse. Without these, the message could describe a language that does
     * not exist and nothing would notice.
     */
    @Test
    public void arrayDimensionsAreAllowedOnStateLocalAndConst() throws Exception {
        Module state = parseHelper.parse(
            "package test;\n" +
            "task S {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    u8 acc[4];\n" +
            "    void loop() { acc[0] = x.read(); y.write(acc[0]); }\n" +
            "}\n"
        );
        assertTrue("a state-variable array must parse: " + messagesOf(state.eResource().getErrors()),
            state.eResource().getErrors().isEmpty());

        Module local = parseHelper.parse(
            "package test;\n" +
            "task L {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    void loop() { u8 t[2]; t[0] = x.read(); y.write(t[0]); }\n" +
            "}\n"
        );
        assertTrue("a local array must parse: " + messagesOf(local.eResource().getErrors()),
            local.eResource().getErrors().isEmpty());

        Module konst = parseHelper.parse(
            "package test;\n" +
            "task K {\n" +
            "    sync { in u8 x; out u8 y; }\n" +
            "    const u8 T[2] = {1, 2};\n" +
            "    void loop() { y.write(T[0]); }\n" +
            "}\n"
        );
        assertTrue("a const array must parse: " + messagesOf(konst.eResource().getErrors()),
            konst.eResource().getErrors().isEmpty());

        Module port = parseHelper.parse(
            "package test;\n" +
            "task P {\n" +
            "    sync { in u8 W[4]; out u8 y; }\n" +
            "    void loop() { y.write(W[0].read()); }\n" +
            "}\n"
        );
        assertTrue("a port array must parse: " + messagesOf(port.eResource().getErrors()),
            port.eResource().getErrors().isEmpty());
    }

    // ==================== ERROR COUNT TESTS ====================

    @Test
    public void testMultipleSyntaxErrors() throws Exception {
        Module result = parseHelper.parse(
            "package test;\n" +
            "task MultipleErrors {\n" +
            "    in u8 inp\n" +  // Missing semicolon 1
            "    out u8 outp\n" +  // Missing semicolon 2
            "}\n"
        );
        assertNotNull("Parse result should not be null", result);
        EList<Diagnostic> errors = result.eResource().getErrors();
        assertTrue("Should have at least one syntax error", errors.size() >= 1);
    }

    // ==================== CONTEXTUAL KEYWORDS (Redesign #7) ====================

    /** Parses, resolves every cross-reference, and returns the syntax + linking errors. */
    private String errorsAfterLinking(String src) throws Exception {
        Module m = parseHelper.parse(src);
        assertNotNull("Parse result should not be null", m);
        org.eclipse.xtext.EcoreUtil2.resolveAll(m);
        return messagesOf(m.eResource().getErrors());
    }

    /**
     * Redesign #7 (11-10): `in`, `out`, `sync`, `ack` and `ready` are CONTEXTUAL keywords -- names
     * wherever the grammar can tell them from the keyword. Measured on the 149 model drafts of
     * bench/drafts-1109: `out` as a port and as an instance, `ready` as a state variable, `sync` as a
     * local, each refused as "a reserved word". Every name position is covered here, and every use
     * after a declaration (read, write, assign, member, call, wiring), because a declaration that
     * parses but cannot be REFERENCED would be worse than the error it replaced.
     */
    @Test
    public void contextualKeywordsAreNamesInEveryPosition() throws Exception {
        // PORT names, read and written.
        String ports = errorsAfterLinking(
            "package test;\n" +
            "task P {\n" +
            "    in  push u8 in;\n" +
            "    out push u8 out;\n" +
            "    in  push u8 sync;\n" +
            "    out push bool ack;\n" +
            "    void loop() {\n" +
            "        u8 v = in.read();\n" +
            "        out.write(v + 1);\n" +
            "        ack.write(sync.read() == v);\n" +
            "    }\n" +
            "}\n");
        assertEquals("ports named in/out/sync/ack must parse and link", "", ports);

        // STATE VARIABLES (all five, `ready` included), assigned and read in expressions.
        String state = errorsAfterLinking(
            "package test;\n" +
            "task V {\n" +
            "    in push u8 x; out push u8 y;\n" +
            "    u8 in; u8 out = 1; bool sync; bool ready; bool ack;\n" +
            "    void loop() {\n" +
            "        in = x.read();\n" +
            "        ready = in > 3;\n" +
            "        sync = !ready;\n" +
            "        ack = sync && ready;\n" +
            "        out = ready ? in : out;\n" +
            "        out++;\n" +
            "        y.write(out);\n" +
            "    }\n" +
            "}\n");
        assertEquals("state variables named in/out/sync/ready/ack must parse and link", "", state);

        // LOCALS, PARAMETERS and a FUNCTION name.
        String locals = errorsAfterLinking(
            "package test;\n" +
            "task L {\n" +
            "    in push u8 x; out push u8 y;\n" +
            "    u8 ack(u8 in, u8 ready) { return in + ready; }\n" +
            "    void loop() {\n" +
            "        u8 in = x.read();\n" +
            "        u8 out = in + 1;\n" +
            "        bool ready = out > 2;\n" +
            "        u8 sync[2];\n" +
            "        sync[0] = ack(in, out);\n" +
            "        for (u8 i = 0; i < 2; i++) { sync[1] = sync[0] + i; }\n" +
            "        y.write(ready ? sync[1] : out);\n" +
            "    }\n" +
            "}\n");
        assertEquals("locals, parameters and a function named after contextual keywords must parse and link",
            "", locals);

        // STRUCT FIELDS and ENUM LITERALS, reached after a `.`.
        String members = errorsAfterLinking(
            "package test;\n" +
            "struct S { u8 in; u8 out; bool sync; bool ack; };\n" +
            "enum E { in, out, sync, ack };\n" +
            "task F {\n" +
            "    in push u8 x; out push u8 y;\n" +
            "    S s; E e;\n" +
            "    void loop() {\n" +
            "        s.in = x.read();\n" +
            "        s.out = s.in + 1;\n" +
            "        s.sync = true;\n" +
            "        s.ack = s.sync;\n" +
            "        e = E.ack;\n" +
            "        y.write(s.out);\n" +
            "    }\n" +
            "}\n");
        assertEquals("struct fields and enum literals named after contextual keywords must parse and link",
            "", members);

        // INSTANCE names (`ready` included) and the wiring that names them; a sub-task PORT named `out`
        // reached as `inst.out`.
        String network = errorsAfterLinking(
            "package test;\n" +
            "task Sub { in push u8 in; out push u8 out; void loop() { out.write(in.read()); } }\n" +
            "network N {\n" +
            "    in push u8 in;\n" +
            "    out = new Sub();\n" +
            "    ready = new Sub();\n" +
            "    out.reads(in);\n" +
            "    ready.reads(out.out);\n" +
            "    this.reads(ready.out);\n" +
            "}\n");
        assertEquals("instances named out/ready and their wiring must parse and link", "", network);
    }

    /**
     * The keyword meaning of each contextual word is unchanged where it IS the keyword: the old
     * `sync ready` / `sync ack` port syntax keeps its flags, and `x.ready` is still the handshake test of
     * port `x`, not a member named `ready`.
     */
    @Test
    public void contextualKeywordsKeepTheirKeywordMeaning() throws Exception {
        Module m = parseHelper.parse(
            "package test;\n" +
            "task K {\n" +
            "    in sync ready u8 a;\n" +
            "    in sync ack u8 b;\n" +
            "    in sync ack;\n" +
            "    out push u8 y;\n" +
            "    void loop() { if (a.ready) { y.write(a.read() + b.read()); } }\n" +
            "}\n");
        assertNotNull(m);
        assertEquals("", messagesOf(m.eResource().getErrors()));
        com.neosyn.cg.cg.Task k = (com.neosyn.cg.cg.Task) m.getEntities().get(0);
        com.neosyn.cg.cg.PortDef a = ((com.neosyn.cg.cg.SinglePortDecl) k.getPortDecls().get(0)).getPorts().get(0);
        assertTrue("`sync ready` must stay the old-syntax flags", a.isSyncOld() && a.isReadyOld());
        assertEquals("a", a.getVar().getName());
        com.neosyn.cg.cg.PortDef b = ((com.neosyn.cg.cg.SinglePortDecl) k.getPortDecls().get(1)).getPorts().get(0);
        assertTrue("`sync ack` must stay the old-syntax flags", b.isSyncOld() && b.isAckOld());
        assertEquals("b", b.getVar().getName());
        com.neosyn.cg.cg.PortDef c = ((com.neosyn.cg.cg.SinglePortDecl) k.getPortDecls().get(2)).getPorts().get(0);
        assertTrue("`in sync ack;` is a sync port NAMED ack", c.isSyncOld() && !c.isAckOld());
        assertEquals("ack", c.getVar().getName());
        boolean readyTest = false;
        for (com.neosyn.cg.cg.ExpressionVariable ev : org.eclipse.xtext.EcoreUtil2.getAllContentsOfType(m,
                com.neosyn.cg.cg.ExpressionVariable.class)) {
            if ("ready".equals(ev.getReady()) && ev.getMembers().isEmpty()) {
                readyTest = true;
            }
        }
        assertTrue("`a.ready` must still be the handshake test, not a member", readyTest);
    }

    /**
     * Controls: a word that is still RESERVED is refused with the reserved-word message, and
     * `ready` -- a name only where it is never reached after a `.` -- is refused as a PORT name
     * with a message that says why instead of the false "reserved word".
     */
    @Test
    public void reservedWordsStayReservedAndReadyIsNoPortName() throws Exception {
        Module reserved = parseHelper.parse(
            "package test;\n" +
            "task R {\n" +
            "    in push u8 x; out push u8 y;\n" +
            "    u8 push;\n" +
            "    void loop() { y.write(x.read()); }\n" +
            "}\n");
        String rm = messagesOf(reserved.eResource().getErrors());
        assertTrue("`push` must stay reserved. Actual: " + rm, rm.contains("`push` is a reserved word"));

        Module readyPort = parseHelper.parse(
            "package test;\n" +
            "task Q {\n" +
            "    in push u8 ready;\n" +
            "    out push u8 y;\n" +
            "    void loop() { y.write(ready.read()); }\n" +
            "}\n");
        String qm = messagesOf(readyPort.eResource().getErrors());
        assertFalse("a port named `ready` must be refused. Actual: " + qm, qm.isEmpty());
        assertFalse("...but not as a reserved word, which it is not. Actual: " + qm,
            qm.contains("`ready` is a reserved word"));

        // `for (i in 0..n)` (bench draft 0339): `in` is not a name there either -- say what to write.
    }

    // ==================== T141: A `,` MISSING IN AN ARRAY INITIALISER ====================

    @Inject
    private com.google.inject.Injector injector;

    private static final String MISSING_COMMA = "a `,` is missing between the elements of this array initialiser";

    /** The errors the CLI lists for {@code source} (ValidationHelper's cascade filters applied). */
    private java.util.List<Diagnostic> listed(String source) throws Exception {
        Module m = parseHelper.parse(source);
        assertNotNull(m);
        return com.neosyn.cg.ide.server.ValidationHelper.listedErrors(m.eResource().getErrors());
    }

    private static String codeOf(Diagnostic d) {
        return d instanceof org.eclipse.xtext.diagnostics.AbstractDiagnostic
            ? ((org.eclipse.xtext.diagnostics.AbstractDiagnostic) d).getCode() : null;
    }

    /**
     * T141 (the repro): table lines that end without a `,` gave one error per derailed line plus
     * "The variable null must have an initial value" for each declaration the recovery invented.
     * Now ONE error, naming every place; every other parse error in the initialiser is marked as
     * its cascade, and the listing keeps only the one.
     */
    @Test
    public void testMissingCommasAtLineEndsAreOneErrorNamingEachPlace() throws Exception {
        String src = "package t;\nbundle B {\n\tconst int N = 12;\n\tu16 PX[N] = {\n"
            + "\t1, 2, 3, 4\n\t5, 6, 7, 8\n\t9, 10, 11, 12\n\t};\n\tconst int K = 3;\n}\n";
        EList<Diagnostic> errors = parseHelper.parse(src).eResource().getErrors();
        int main = 0;
        for (Diagnostic d : errors) {
            if (com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_MISSING_COMMA.equals(codeOf(d))) {
                main++;
                assertEquals("on the line of the element after the first missing `,`", 6, d.getLine());
                assertTrue(d.getMessage(), d.getMessage().contains(MISSING_COMMA + " in 2 places"));
                assertTrue(d.getMessage(), d.getMessage().contains("after `4` at the end of line 5"));
                assertTrue(d.getMessage(), d.getMessage().contains("after `8` at the end of line 6"));
            } else {
                assertEquals("every other parse error is the cascade: " + d.getMessage(),
                    com.neosyn.cg.validation.IssueCodes.SYNTAX_ERROR_AFTER_MISSING_COMMA, codeOf(d));
            }
        }
        assertEquals(messagesOf(errors), 1, main);
        assertEquals(1, listed(src).size());
    }

    /** One missing `,`: the message says where, without a count. */
    @Test
    public void testOneMissingCommaIsNamed() throws Exception {
        String src = "package t;\nbundle A {\n\tu16 PX[8] = {\n\t1, 2, 3, 4\n\t5, 6, 7, 8\n\t};\n}\n";
        java.util.List<Diagnostic> l = listed(src);
        assertEquals(messagesOf(l), 1, l.size());
        assertTrue(l.get(0).getMessage(), l.get(0).getMessage().contains(MISSING_COMMA + ": after `4` at the end of line 4."));
    }

    /** On one line, and between the rows of a 2-D initialiser, and inside a row. */
    @Test
    public void testMissingCommaOnOneLineAndIn2DIsNamed() throws Exception {
        java.util.List<Diagnostic> l = listed("package t;\ntask A { out u8 y; const u8 T[4] = {1, 2 3, 4}; u2 i;\n"
            + "  void loop() { y.write(T[i]); i++; } }\n");
        assertEquals(messagesOf(l), 1, l.size());
        assertTrue(l.get(0).getMessage(), l.get(0).getMessage().contains("between `2` and `3` on line 2"));

        l = listed("package t;\nbundle A {\n\tconst u8 M[3][2] = {\n\t\t{1, 2}\n\t\t{3, 4},\n\t\t{5, 6}\n\t};\n}\n");
        assertEquals(messagesOf(l), 1, l.size());
        assertTrue(l.get(0).getMessage(), l.get(0).getMessage().contains("after `}` at the end of line 4"));

        l = listed("package t;\nbundle A {\n\tconst u8 M[2][3] = {\n\t\t{1, 2 3},\n\t\t{4, 5, 6}\n\t};\n}\n");
        assertEquals(messagesOf(l), 1, l.size());
        assertTrue(l.get(0).getMessage(), l.get(0).getMessage().contains("between `2` and `3` on line 4"));
    }

    /** In a task, a network, a function (a local) and at file scope: one error each. */
    @Test
    public void testMissingCommaInEveryScopeIsOneError() throws Exception {
        String[] sources = {
            "package t;\ntask A {\n\tout u8 y;\n\tconst u8 T[4] = {\n\t\t1, 2\n\t\t3, 4\n\t};\n\tu2 i;\n"
                + "\tvoid loop() { y.write(T[i]); i++; }\n}\n",
            "package t;\ntask B { out u8 y; void loop() { y.write(1); } }\nnetwork A {\n\tout u8 y;\n"
                + "\tconst u8 T[4] = {\n\t\t1, 2\n\t\t3, 4\n\t};\n\tb = new B();\n\tthis.reads(b.y);\n}\n",
            "package t;\ntask A {\n\tout u8 y;\n\tu2 i;\n\tvoid loop() {\n\t\tu8 T[4] = { 1, 2\n\t\t\t3, 4 };\n"
                + "\t\ty.write(T[i]); i++;\n\t}\n}\n",
            "package t;\nconst u8 T[4] = {\n\t1, 2\n\t3, 4\n};\n"
                + "task A { out u8 y; u2 i; void loop() { y.write(T[i]); i++; } }\n" };
        for (String src : sources) {
            java.util.List<Diagnostic> l = listed(src);
            assertEquals(src + "\n" + messagesOf(l), 1, l.size());
            assertTrue(messagesOf(l), l.get(0).getMessage().contains(MISSING_COMMA + ": after `2` at the end of line"));
        }
    }

    /** A long generated table: the first five places, then a count and the last line. */
    @Test
    public void testManyMissingCommasAreSummarised() throws Exception {
        StringBuilder src = new StringBuilder("package t;\nbundle A {\n\tu8 PX[32] = {\n");
        for (int r = 0; r < 8; r++) {
            src.append('\t').append(4 * r).append(", ").append(4 * r + 1).append(", ").append(4 * r + 2)
                .append(", ").append(4 * r + 3).append('\n');
        }
        src.append("\t};\n}\n");
        java.util.List<Diagnostic> l = listed(src.toString());
        assertEquals(messagesOf(l), 1, l.size());
        assertTrue(l.get(0).getMessage(), l.get(0).getMessage().contains(MISSING_COMMA + " in 7 places"));
        assertTrue(l.get(0).getMessage(), l.get(0).getMessage().contains("; and 2 more, the last on line 10."));
    }

    /** The recovery's name-less declarations are not checked: no "The variable null ...". */
    @Test
    public void testNoVariableNullAfterAMissingComma() throws Exception {
        Module m = parseHelper.parse("package t;\nbundle B {\n\tu16 PX[12] = {\n"
            + "\t1, 2, 3, 4\n\t5, 6, 7, 8\n\t9, 10, 11, 12\n\t};\n}\n");
        org.eclipse.xtext.junit4.validation.ValidatorTester<com.neosyn.cg.validation.CgValidator> tester =
            new org.eclipse.xtext.junit4.validation.ValidatorTester<>(
                injector.getInstance(com.neosyn.cg.validation.CgValidator.class), injector);
        String all = tester.validate(m).getDiagnostic().getChildren().toString();
        assertFalse(all, all.contains("variable null"));
    }

    /** Controls: commas in place (casts, calls, 2-D) parse; other errors keep their own message. */
    @Test
    public void testMissingCommaControls() throws Exception {
        Module m = parseHelper.parse("package t;\ntask A { out u8 y; const u8 T[4] = {1, 2, (u8) 3, 4 - 1};\n"
            + "  const u8 M[2][2] = {{1, 2}, {3, 4}}; u2 i;\n"
            + "  void loop() { y.write(T[i] + M[0][1]); i++; } }\n");
        assertTrue(messagesOf(m.eResource().getErrors()), m.eResource().getErrors().isEmpty());
        // a statement error in a function body, and a missing `;` after an initialiser: not this
        assertNotMessage("package test;\n" + TASK.replace("BODY", "v = 1 2;"), "missing between the elements");
        assertNotMessage("package t;\nbundle A {\n\tu8 X[2] = {1, 2}\n\tu8 Y = 3;\n}\n", "missing between the elements");
    }

    // ==================== EDGE CASES ====================

    @Test
    public void testEmptyInput() throws Exception {
        Module result = parseHelper.parse("");
        // Empty input returns null because the grammar requires at least a package declaration
        // This is expected behavior for the Cx grammar
        // The test verifies the parser doesn't crash on empty input
    }

    @Test
    public void testWhitespaceOnly() throws Exception {
        Module result = parseHelper.parse("   \n\t\n   ");
        // Whitespace-only input returns null because the grammar requires package declaration
        // This is expected behavior
    }

    @Test
    public void testCommentOnly() throws Exception {
        Module result = parseHelper.parse("// This is just a comment\n");
        // Comment-only input returns null because the grammar requires package declaration
        // This is expected behavior
    }
}
