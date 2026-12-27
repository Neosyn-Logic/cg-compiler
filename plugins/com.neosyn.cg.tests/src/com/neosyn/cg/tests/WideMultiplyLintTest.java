/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_WIDE_MULTIPLY;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.CgValidator;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.xtext.junit4.validation.AssertableDiagnostics;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Guards the wide-multiply hint (WARN_WIDE_MULTIPLY): {@code a * b} of two runtime operands each
 * wider than a DSP tile's 18-bit port earns an advisory. A constant operand (folds to shift-adds)
 * and narrow operands (fit one DSP) must NOT warn. The warning is advisory only — never an error.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class WideMultiplyLintTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private ValidatorTester<CgValidator> validatorTester;

	/** Gives each test a fresh validator tester. */
	@Before
	public void setUp() {
		validatorTester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
	}

	private boolean warnsWideMultiply(String body) throws Exception {
		Module result = parseHelper.parse(body);
		assertNotNull("parse result", result);
		assertTrue("no parse errors", result.eResource().getErrors().isEmpty());
		AssertableDiagnostics diagnostics = validatorTester.validate(result);
		// The hint is advisory: there must never be an ERROR from it.
		List<Diagnostic> errors = diagnostics.getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& WARN_WIDE_MULTIPLY.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
		assertTrue("wide-multiply hint must never be an error", errors.isEmpty());
		return diagnostics.getDiagnostic().getChildren().stream()
				.anyMatch(d -> d instanceof AbstractValidationDiagnostic
						&& WARN_WIDE_MULTIPLY.equals(((AbstractValidationDiagnostic) d).getIssueCode()));
	}

	@Test
	public void wideVariableMultiply_warns() throws Exception {
		assertTrue("32x32 runtime multiply should hint", warnsWideMultiply(
				"package t;\n"
				+ "task M {\n"
				+ "    in int<32> a; in int<32> b; out int<64> p;\n"
				+ "    void loop() { p.write(a.read() * b.read()); }\n"
				+ "}\n"));
	}

	@Test
	public void narrowMultiply_doesNotWarn() throws Exception {
		assertFalse("16x16 fits one DSP — no hint", warnsWideMultiply(
				"package t;\n"
				+ "task M {\n"
				+ "    in int<16> a; in int<16> b; out int<32> p;\n"
				+ "    void loop() { p.write(a.read() * b.read()); }\n"
				+ "}\n"));
	}

	@Test
	public void constantOperandMultiply_doesNotWarn() throws Exception {
		assertFalse("a constant operand folds to shift-adds — no hint", warnsWideMultiply(
				"package t;\n"
				+ "task M {\n"
				+ "    in int<32> a; out int<64> p;\n"
				+ "    void loop() { p.write(a.read() * 1000000); }\n"
				+ "}\n"));
	}

	private List<Diagnostic> hints(String body) throws Exception {
		Module result = parseHelper.parse(body);
		assertNotNull("parse result", result);
		assertTrue("no parse errors", result.eResource().getErrors().isEmpty());
		return validatorTester.validate(result).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& WARN_WIDE_MULTIPLY.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	private static String mul(String ta, String tb, String tp) {
		return "package t;\ntask M {\n    in " + ta + " a; in " + tb + " b; out " + tp + " p;\n"
				+ "    void loop() { p.write(a.read() * b.read()); }\n}\n";
	}

	@Test
	public void message_namesWidthsDspCountAndFix() throws Exception {
		List<Diagnostic> found = hints(mul("int<32>", "int<32>", "int<64>"));
		assertEquals(1, found.size());
		assertEquals(Diagnostic.WARNING, found.get(0).getSeverity());
		String m = found.get(0).getMessage();
		assertTrue(m, m.contains("multiplies a 32-bit by a 32-bit runtime value"));
		assertTrue(m, m.contains("about 4 DSP48E1"));
		assertTrue(m, m.contains("std.math.Multiply"));
	}

	@Test
	public void fitsOneDsp_inEitherOrientation_doesNotWarn() throws Exception {
		assertTrue(hints(mul("int<25>", "int<18>", "int<43>")).isEmpty());
		assertTrue(hints(mul("int<18>", "int<25>", "int<43>")).isEmpty());
		assertEquals(1, hints(mul("int<26>", "int<18>", "int<44>")).size());
		assertEquals(1, hints(mul("int<25>", "int<19>", "int<44>")).size());
	}

	@Test
	public void insideStdMathMultiply_doesNotWarn() throws Exception {
		assertTrue(hints("package t;\n"
				+ "network N {\n"
				+ "    in stream int<32> a, b;\n"
				+ "    out push int<64> p;\n"
				+ "    feeder = new task {\n"
				+ "        out sync ready int<32> ma;\n"
				+ "        out sync ready int<32> mb;\n"
				+ "        void loop() { ma.write(a.read()); mb.write(b.read()); }\n"
				+ "    };\n"
				+ "    mul = new std.math.Multiply();\n"
				+ "    mul.reads(feeder.ma, feeder.mb);\n"
				+ "    sink = new task { in sync ready int<64> mp; void loop() { p.write(mp.read()); } };\n"
				+ "    sink.reads(mul.p);\n"
				+ "}\n").isEmpty());
	}

	@Test
	public void wideningCastOfNarrowOperands_doesNotWarn() throws Exception {
		// the Intel-8088 shape: (i34) of an i17 is still a 17-bit multiplier
		assertTrue(hints("package t;\ntask M {\n    in int<17> a; in int<17> b; out int<34> p;\n"
				+ "    void loop() { p.write((int<34>) a.read() * (int<34>) b.read()); }\n}\n").isEmpty());
		assertEquals(1, hints("package t;\ntask M {\n    in int<33> a; in int<33> b; out int<66> p;\n"
				+ "    void loop() { p.write((int<66>) a.read() * (int<66>) b.read()); }\n}\n").size());
	}
}
