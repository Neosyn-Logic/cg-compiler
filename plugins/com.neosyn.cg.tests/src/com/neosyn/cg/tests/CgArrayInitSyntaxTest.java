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
 * Pins the syntax errors of array initialisers: a missing {@code ,} is one error naming each place, a
 * trailing comma is accepted, and the array size must be a valid constant.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class CgArrayInitSyntaxTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	private void assertNotMessage(String source, String fragment) throws Exception {
		SyntaxErrorChecks.assertNotMessage(parseHelper, source, fragment);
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
	 * Table lines that end without a `,` gave one error per derailed line plus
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
		assertTrue(l.get(0).getMessage(), l.get(0).getMessage().contains(MISSING_COMMA + ": after `4` at the end of "
				+ "line 4."));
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
		String inTask = "package t;\ntask A {\n\tout u8 y;\n\tconst u8 T[4] = {\n\t\t1, 2\n\t\t3, 4\n\t};\n\tu2 i;\n"
				+ "\tvoid loop() { y.write(T[i]); i++; }\n}\n";
		String inNetwork = "package t;\ntask B { out u8 y; void loop() { y.write(1); } }\nnetwork A {\n\tout u8 y;\n"
				+ "\tconst u8 T[4] = {\n\t\t1, 2\n\t\t3, 4\n\t};\n\tb = new B();\n\tthis.reads(b.y);\n}\n";
		String inFunction = "package t;\ntask A {\n\tout u8 y;\n\tu2 i;\n\tvoid loop() {\n\t\tu8 T[4] = { 1, "
				+ "2\n\t\t\t3, 4 };\n"
				+ "\t\ty.write(T[i]); i++;\n\t}\n}\n";
		String atFileScope = "package t;\nconst u8 T[4] = {\n\t1, 2\n\t3, 4\n};\n"
				+ "task A { out u8 y; u2 i; void loop() { y.write(T[i]); i++; } }\n";
		String[] sources = {inTask, inNetwork, inFunction, atFileScope};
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
		assertNotMessage("package t;\nbundle A {\n\tu8 X[2] = {1, 2}\n\tu8 Y = 3;\n}\n", "missing between the "
				+ "elements");
	}

	// ==================== T363 / T365: ARRAY INITIALIZERS AND ARRAY SIZE ====================

	private java.util.List<Diagnostic> errorsOfBundle(String member) throws Exception {
		Module m = parseHelper.parse("package test;\nbundle B {\n    " + member + "\n}\n");
		assertNotNull(m);
		return m.eResource().getErrors();
	}

	/** A trailing comma in an array initializer is accepted, as in C. */
	@Test
	public void trailingCommaInArrayInitializerParses() throws Exception {
		for (String init : new String[] {"{1, 2, 3,}", "{1, 2, 3}", "{}", "{1,}", "{1, 2, 3,\n}"}) {
			java.util.List<Diagnostic> errors = errorsOfBundle("int<32> A[3] = " + init + ";");
			assertTrue(init + " must parse: " + messagesOf(errors), errors.isEmpty());
			errors = errorsOfBundle("i32 A[3] = " + init + ";");
			assertTrue(init + " must parse with i32: " + messagesOf(errors), errors.isEmpty());
		}
		java.util.List<Diagnostic> nested = errorsOfBundle("i32 A[2][2] = {{1, 2,}, {3, 4,},};");
		assertTrue("nested trailing commas: " + messagesOf(nested), nested.isEmpty());
	}

	/** Negative: a comma with no element before it is still an error. */
	@Test
	public void strayCommasInArrayInitializerStillFail() throws Exception {
		assertFalse("{,} is not a list", errorsOfBundle("i32 A[3] = {,};").isEmpty());
		assertFalse("{1,,2} has an empty element", errorsOfBundle("i32 A[3] = {1,,2};").isEmpty());
		assertFalse("{1,2,,} has two trailing commas", errorsOfBundle("i32 A[3] = {1,2,,};").isEmpty());
	}

	/** {@code int<W>} is valid in a bundle, with a size, as is {@code i32}. */
	@Test
	public void intWidthArrayInBundleParses() throws Exception {
		for (String decl : new String[] {"int<32> A[4] = {1, 2, 3, 4};", "i32 A[4] = {1, 2, 3, 4};",
				"const int N = 4;\n    int<32> A[N] = {1, 2, 3, 4};", "uint<8> A[2] = {1, 2};"}) {
			java.util.List<Diagnostic> errors = errorsOfBundle(decl);
			assertTrue(decl + " must parse: " + messagesOf(errors), errors.isEmpty());
		}
	}

	/** The size written after the TYPE gets a message naming the fix. */
	@Test
	public void arraySizeAfterTypeNamesTheFix() throws Exception {
		String[][] cases = {
			{"int<32>[N] A = {1, 2};", "write `int<32> A[N]`"},
			{"i32[4] W;", "write `i32 W[4]`"},
			{"uint<8>[N] W = {1};", "write `uint<8> W[N]`"},
		};
		for (String[] c : cases) {
			String msgs = messagesOf(errorsOfBundle(c[0]));
			assertTrue(c[0] + " must say where the size goes: " + msgs,
					msgs.contains("the array size goes after the NAME") && msgs.contains(c[1]));
		}
	}

	/** Negative: other `[` errors do not get the array-size message. */
	@Test
	public void otherBracketErrorsKeepTheirOwnMessage() throws Exception {
		String msgs = messagesOf(errorsOfBundle("i32 = [3];"));
		assertFalse("not an array-size mistake: " + msgs, msgs.contains("the array size goes after the NAME"));
	}
}
