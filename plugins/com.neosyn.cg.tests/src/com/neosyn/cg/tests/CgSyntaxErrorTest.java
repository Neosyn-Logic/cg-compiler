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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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
 * Pins the parser's basic syntax errors: a missing semicolon, brace or package, invalid tokens, valid code
 * that must parse cleanly, expression syntax and error counts.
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
				"package test;\n"
				+ "task MissingSemicolon {\n"
				+ "    u8 x = 5\n"  // Missing semicolon
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for missing semicolon", errors.isEmpty());
	}

	@Test
	public void testMissingSemicolonInStatement() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task MissingSemicolon {\n"
				+ "    in u8 inp; out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        u8 x = inp.read()\n"  // Missing semicolon
				+ "        outp.write(x);\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for missing semicolon", errors.isEmpty());
	}

	@Test
	public void testMissingSemicolonAfterPortDeclaration() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task MissingSemicolon {\n"
				+ "    in u8 inp\n"  // Missing semicolon
				+ "    out u8 outp;\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for missing semicolon", errors.isEmpty());
	}

	// ==================== MISSING BRACE TESTS ====================

	@Test
	public void testMissingClosingBrace() throws Exception {
		// The task body is never closed.
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task MissingBrace {\n"
				+ "    in u8 inp;\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for missing closing brace", errors.isEmpty());
	}

	@Test
	public void testMissingOpeningBrace() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task MissingBrace\n"  // Missing opening brace
				+ "    in u8 inp;\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for missing opening brace", errors.isEmpty());
	}

	// ==================== MISSING PACKAGE TESTS ====================

	@Test
	public void testMissingPackageDeclaration() throws Exception {
		// The source has no package declaration.
		Module result = parseHelper.parse(
				"task NoPackage {\n"
				+ "    in u8 inp;\n"
				+ "}\n"
		);
		// `package` is optional: the file takes it from its folder (CgUtil.packageOf), and its absence
		// is not reported as a missing `}`.
		assertNotNull(result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertTrue("a file without `package` must parse: " + errors, errors.isEmpty());
		assertNull(result.getPackage());
	}

	// ==================== INVALID TOKEN TESTS ====================

	@Test
	public void testInvalidKeyword() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "taks InvalidKeyword {\n"  // Typo: 'taks' instead of 'task'
				+ "    in u8 inp;\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for invalid keyword", errors.isEmpty());
	}

	@Test
	public void testInvalidPortDirection() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task InvalidPort {\n"
				+ "    input u8 inp;\n"  // 'input' instead of 'in'
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for invalid port direction", errors.isEmpty());
	}

	// ==================== VALID CODE TESTS (NO ERRORS) ====================

	@Test
	public void testValidEmptyTask() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task ValidTask {\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertTrue("Valid task should have no syntax errors: " + errors, errors.isEmpty());
	}

	@Test
	public void testValidTaskWithPorts() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task ValidTask {\n"
				+ "    in u8 inp;\n"
				+ "    out u8 outp;\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertTrue("Valid task should have no syntax errors: " + errors, errors.isEmpty());
	}

	@Test
	public void testValidTaskWithLoop() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task ValidTask {\n"
				+ "    in u8 inp;\n"
				+ "    out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write(inp.read());\n"
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertTrue("Valid task should have no syntax errors: " + errors, errors.isEmpty());
	}

	@Test
	public void testValidNetwork() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "network ValidNetwork {\n"
				+ "    in u8 inp;\n"
				+ "    out u8 outp;\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertTrue("Valid network should have no syntax errors: " + errors, errors.isEmpty());
	}

	@Test
	public void testValidBundle() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "bundle ValidBundle {\n"
				+ "    const u8 VALUE = 42;\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertTrue("Valid bundle should have no syntax errors: " + errors, errors.isEmpty());
	}

	// ==================== EXPRESSION SYNTAX TESTS ====================

	@Test
	public void testMissingOperand() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task MissingOperand {\n"
				+ "    in u8 inp; out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write(inp.read() + );\n"  // Missing second operand
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for missing operand", errors.isEmpty());
	}

	@Test
	public void testUnmatchedParenthesis() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task UnmatchedParen {\n"
				+ "    in u8 inp; out u8 outp;\n"
				+ "    void loop() {\n"
				+ "        outp.write((inp.read();\n"  // Missing closing parenthesis
				+ "    }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertFalse("Should have syntax errors for unmatched parenthesis", errors.isEmpty());
	}

	// ==================== ERROR COUNT TESTS ====================

	@Test
	public void testMultipleSyntaxErrors() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task MultipleErrors {\n"
				+ "    in u8 inp\n"  // Missing semicolon 1
				+ "    out u8 outp\n"  // Missing semicolon 2
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		EList<Diagnostic> errors = result.eResource().getErrors();
		assertTrue("Should have at least one syntax error", errors.size() >= 1);
	}

	// ==================== EDGE CASES ====================

	/** Empty input must not crash the parser; the test passes when {@code parse} returns. */
	@Test
	public void testEmptyInput() throws Exception {
		parseHelper.parse("");
	}

	/** Whitespace-only input must not crash the parser; the test passes when {@code parse} returns. */
	@Test
	public void testWhitespaceOnly() throws Exception {
		parseHelper.parse("   \n\t\n   ");
	}

	/** Comment-only input must not crash the parser; the test passes when {@code parse} returns. */
	@Test
	public void testCommentOnly() throws Exception {
		parseHelper.parse("// This is just a comment\n");
	}
}
