/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_UNSIGNED_WIDENED_TO_SIGNED;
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
 * Guards an unsigned value cast to a WIDER signed type and used in arithmetic zero-extends,
 * so a negative two's-complement value turns positive. Same-width, unsigned-to-unsigned, constants,
 * signed-to-signed and plain assignment must stay silent.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class UnsignedWidenedToSignedTest {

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

	private boolean warns(String body) throws Exception {
		Module result = parseHelper.parse(body);
		assertNotNull("parse result", result);
		assertTrue("no parse errors", result.eResource().getErrors().isEmpty());
		AssertableDiagnostics diagnostics = validatorTester.validate(result);
		// The hint is advisory: there must never be an ERROR from it.
		List<Diagnostic> errors = diagnostics.getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& WARN_UNSIGNED_WIDENED_TO_SIGNED.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
		assertTrue("wide-multiply hint must never be an error", errors.isEmpty());
		return diagnostics.getDiagnostic().getChildren().stream()
				.anyMatch(d -> d instanceof AbstractValidationDiagnostic
						&& WARN_UNSIGNED_WIDENED_TO_SIGNED.equals(((AbstractValidationDiagnostic) d).getIssueCode()));
	}

	@Test
	public void customerShape_warns() throws Exception {
		assertTrue("customerShape_warns", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<64> r = ((int<64>) x) * ((int<64>) y); p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void widenedInSum_warns() throws Exception {
		assertTrue("widenedInSum_warns", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<64> r = (int<64>) x + 5; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void widenedInComparison_warns() throws Exception {
		assertTrue("widenedInComparison_warns", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        bool g = (int<64>) x < 0; p.write(g ? 1 : 0);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void sixteenBitWordWarns_warns() throws Exception {
		assertTrue("sixteenBitWordWarns_warns", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<32> r = (int<32>) hv * 3; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void throughSignedSameWidth_silent() throws Exception {
		assertFalse("throughSignedSameWidth_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<64> r = ((int<64>) (int<32>) x) * ((int<64>) (int<32>) y); p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void sameWidthCast_silent() throws Exception {
		assertFalse("sameWidthCast_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<32> r = (int<32>) x + 1; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void unsignedToUnsigned_silent() throws Exception {
		assertFalse("unsignedToUnsigned_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        u64 r = (u64) x * (u64) y; p.write((int<64>) r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void signedToSigned_silent() throws Exception {
		assertFalse("signedToSigned_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<64> r = (int<64>) sv * (int<64>) sv; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void constantOperand_silent() throws Exception {
		assertFalse("constantOperand_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<64> r = (int<64>) 7 * (int<64>) sv; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void plainAssignment_silent() throws Exception {
		assertFalse("plainAssignment_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<64> r = (int<64>) x; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void explicitUnsignedWide_silent() throws Exception {
		assertFalse("explicitUnsignedWide_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u32 b; in int<32> s; in u8 c; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u32 y = b.read(); int<32> sv = s.read(); u8 cv = c.read(); u16 hv = "
						+ "h.read();\n"
				+ "        int<64> r = ((int<64>) (u64) x) * 3; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void byteSource_silent() throws Exception {
		assertFalse("u8 pixels and bytes are silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u8 c; out int<16> p; }\n"
				+ "    void loop() {\n"
				+ "        u8 cv = c.read(); int<16> r = (int<16>) cv * 3; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void compoundAssignment_warns() throws Exception {
		assertTrue("compoundAssignment_warns", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u16 s = h.read(); u16 t = h.read(); int<64> acc = 0;\n"
				+ "        acc += (int<64>) x; p.write(acc);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void compoundShiftAssignment_warns() throws Exception {
		assertTrue("compoundShiftAssignment_warns", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u16 s = h.read(); u16 t = h.read(); int<64> acc = 0;\n"
				+ "        acc <<= (int<64>) x; p.write(acc);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void unaryMinus_warns() throws Exception {
		assertTrue("unaryMinus_warns", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u16 s = h.read(); u16 t = h.read(); int<64> acc = 0;\n"
				+ "        int<64> r = -(int<64>) x; p.write(r);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void plainAssignmentOnAcc_silent() throws Exception {
		assertFalse("plainAssignmentOnAcc_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u16 s = h.read(); u16 t = h.read(); int<64> acc = 0;\n"
				+ "        acc = (int<64>) x; p.write(acc);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void oneBitWiden_silent() throws Exception {
		assertFalse("oneBitWiden_silent", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u16 s = h.read(); u16 t = h.read(); int<64> acc = 0;\n"
				+ "        int<17> d = (int<17>) s - (int<17>) t; p.write(d);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void twoBitWiden_warns() throws Exception {
		assertTrue("twoBitWiden_warns", warns(
				"package t;\n"
				+ "task M {\n"
				+ "    push { in u32 a; in u16 h; out int<64> p; }\n"
				+ "    void loop() {\n"
				+ "        u32 x = a.read(); u16 s = h.read(); u16 t = h.read(); int<64> acc = 0;\n"
				+ "        int<18> d = (int<18>) s - (int<18>) t; p.write(d);\n"
				+ "    }\n"
				+ "}\n"));
	}

	@Test
	public void allowNameIsRegistered() {
		String name = com.neosyn.cg.validation.WarningAllow.nameOf(WARN_UNSIGNED_WIDENED_TO_SIGNED);
		assertEquals("unsignedWidenedToSigned", name);
	}
}
