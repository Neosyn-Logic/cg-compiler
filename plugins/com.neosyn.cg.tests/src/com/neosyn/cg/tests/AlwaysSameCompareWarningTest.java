/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_ALWAYS_SAME_COMPARE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.CgValidator;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * A compare whose result the declared type fixes ({@code u4 i; i < 16}) is warned about; one the width
 * leaves open, and one whose width or constant comes from a parameter, is not.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class AlwaysSameCompareWarningTest {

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

	private List<String> messages(String source) throws Exception {
		Module m = parseHelper.parse("package test;\n" + source);
		assertNotNull(m);
		assertTrue("should parse: " + m.eResource().getErrors(), m.eResource().getErrors().isEmpty());
		List<String> found = new ArrayList<>();
		for (Diagnostic d : validatorTester.validate(m).getDiagnostic().getChildren()) {
			if (d instanceof AbstractValidationDiagnostic diagnostic
					&& WARN_ALWAYS_SAME_COMPARE.equals(diagnostic.getIssueCode())) {
				found.add(d.getMessage());
			}
		}
		return found;
	}

	private static String task(String body) {
		return "task T {\n    in u8 a;\n    in stream i8 s;\n    out u8 y;\n    u8 v;\n    u4 n;\n    i8 w;\n"
				+ "    void loop() {\n" + body + "\n    }\n}\n";
	}

	private int count(String body) throws Exception {
		return messages(task(body)).size();
	}

	@Test
	public void neverEndingLoopSaysSo() throws Exception {
		List<String> found = messages(task("        for (u4 i = 0; i < 16; i++) { y.write(i); fence; }"));
		assertEquals(List.of("`i < 16` is always true: i is u4 (0..15), so the loop never ends. "
				+ "Declare i as u5 if it must go past that range, else fix or remove the compare."), found);
	}

	@Test
	public void counterAtTheNextPowerIsNeverTrue() throws Exception {
		List<String> found = messages(task("        n++;\n        if (n == 16) { y.write(1); }"));
		assertEquals(List.of("`n == 16` is always false: n is u4 (0..15). "
				+ "Declare n as u5 if it must go past that range, else fix or remove the compare."), found);
	}

	@Test
	public void overTheMaximumIsNeverTrue() throws Exception {
		assertEquals(1, count("        if (v > 255) { y.write(1); }"));
		assertEquals(1, count("        if (v >= 256) { y.write(1); }"));
		assertEquals(1, count("        if (v != 300) { y.write(1); }"));
	}

	@Test
	public void notBelowZeroIsAlwaysTrueAndNamesSignedType() throws Exception {
		List<String> found = messages(task("        if (v >= 0) { y.write(1); }"));
		assertEquals(1, found.size());
		assertTrue(found.get(0), found.get(0).contains("always true") && found.get(0).contains("Declare v as i9"));
		assertEquals(1, count("        if (v < 0) { y.write(1); }"));
	}

	@Test
	public void signedRangesAreUsed() throws Exception {
		assertEquals(1, count("        if (w <= 127) { y.write(1); }"));
		assertEquals(1, count("        if (w >= -128) { y.write(1); }"));
		assertEquals(1, count("        const int K = 200;\n        if (w == K) { y.write(1); }"));
		assertEquals(1, count("        if (w < -200) { y.write(1); }"));
		assertEquals(0, count("        if (w == -128) { y.write(1); }"));
		assertEquals(0, count("        if (w < 0) { y.write(1); }"));
		assertEquals(0, count("        if (w > -128) { y.write(1); }"));
	}

	@Test
	public void constantOfTheOtherSignCountsByValue() throws Exception {
		assertEquals(1, count("        if (w == 255) { y.write(1); }"));
		assertEquals(1, count("        if (w < 200) { y.write(1); }"));
		assertEquals(1, count("        if (w < 128) { y.write(1); }"));
		assertEquals(1, count("        if (v > -1) { y.write(1); }"));
		assertEquals(1, count("        if (v < -2) { y.write(1); }"));
	}

	@Test
	public void negativeConstantEqualityNamesTheBitsToWrite() throws Exception {
		assertEquals(List.of("`v == -1` is always false: v is u8 (0..255). "
				+ "An unsigned value is never negative: for all ones write 0xFF."),
				messages(task("        if (v == -1) { y.write(1); }")));
		assertEquals(List.of("`n != -7` is always true: n is u4 (0..15). "
				+ "An unsigned value is never negative: for the bits of -7 write 0x9."),
				messages(task("        if (n != -7) { y.write(1); }")));
	}

	@Test
	public void switchCaseThatCannotMatchIsNamed() throws Exception {
		assertEquals(List.of("`case -1` is always false: v is u8 (0..255). "
				+ "An unsigned value is never negative: for all ones write 0xFF."),
				messages(task("        switch (v) { case -1: y.write(1); default: y.write(0); }")));
	}

	@Test
	public void complementedLiteralIsSilent() throws Exception {
		// The hardware compares its bits in the variable's width, not the number the constant evaluates to
		assertEquals(0, count("        if (v == ~0) { y.write(1); }"));
		assertEquals(0, count("        if (v != ~030) { y.write(1); }"));
		assertEquals(0, count("        if (w == ~0) { y.write(1); }"));
		assertEquals(0, count("        if (n == ~030) { y.write(1); }"));
	}

	@Test
	public void unrolledLoopIsSilent() throws Exception {
		assertEquals(0, count("        u8 c = 0;\n        for (u4 i = 0; i < 16; i++) { c = c + 1; }\n"
				+ "        y.write(c);"));
		assertEquals(0, count("        u8 c = 0;\n        for (u4 i = 0; i < 20; i++) {\n"
				+ "            if (i == 17) { c = 1; }\n        }\n        y.write(c);"));
	}

	@Test
	public void theConstantMayBeOnTheLeft() throws Exception {
		assertEquals(1, count("        if (255 < v) { y.write(1); }"));
		assertEquals(1, count("        if (0 <= v) { y.write(1); }"));
		assertEquals(0, count("        if (255 <= v) { y.write(1); }"));
	}

	@Test
	public void portValuesAndArrayElementsCount() throws Exception {
		assertEquals(1, count("        if (a.read() > 255) { y.write(1); }"));
		assertEquals(1, count("        if (s.read() > 127) { y.write(1); }"));
		assertEquals(1, count("        u4 t[2];\n        if (t[1] > 15) { y.write(1); }"));
		assertEquals(1, count("        y.write(v > 255 ? 1 : 0);"));
	}

	@Test
	public void boundaryValuesAreSilent() throws Exception {
		assertEquals(0, count("        if (v == 255 || v == 0 || v != 0) { y.write(1); }"));
		assertEquals(0, count("        if (v > 254 || v >= 255 || v < 255 || v <= 254) { y.write(1); }"));
		assertEquals(0, count("        for (u4 i = 0; i < 15; i++) { y.write(i); fence; }"));
	}

	@Test
	public void compoundAndConstantOnlyComparesAreSilent() throws Exception {
		assertEquals(0, count("        if (v + a.read() > 600) { y.write(1); }"));
		assertEquals(0, count("        if ((u4) v > 20) { y.write(1); }"));
		assertEquals(0, count("        const u4 K = 3;\n        if (K > 20 || 1 > 2) { y.write(1); }"));
	}

	@Test
	public void widthFromParameterIsSilent() throws Exception {
		assertEquals(0, messages("task T<int W = 4> {\n    out u8 y;\n    uint<W> x;\n    void loop() {\n"
				+ "        if (x > 15) { y.write(1); }\n    }\n}\n").size());
		assertEquals(0, messages("task T {\n    const int W = 4;\n    out u8 y;\n    typedef uint<W> word;\n"
				+ "    word x;\n    void loop() {\n        if (x > 15) { y.write(1); }\n    }\n}\n").size());
	}

	@Test
	public void constantFromParameterIsSilent() throws Exception {
		assertEquals(0, messages("task T<int LIMIT = 16> {\n    out u8 y;\n    u4 x;\n    void loop() {\n"
				+ "        if (x < LIMIT) { y.write(1); }\n    }\n}\n").size());
		assertEquals(0, messages("task T {\n    const int N = 16;\n    out u8 y;\n    u4 x;\n    void loop() {\n"
				+ "        const int LAST = N;\n        if (x < LAST) { y.write(1); }\n    }\n}\n").size());
	}

	@Test
	public void fixedNamedConstantCounts() throws Exception {
		assertEquals(1, count("        const int LIMIT = 16;\n        if (n < LIMIT) { y.write(1); }"));
	}

	@Test
	public void loopWithBreakDoesNotClaimItNeverEnds() throws Exception {
		List<String> found = messages(task("        for (u4 i = 0; i < 16; i++) { if (a.read() == i) { break; } "
				+ "fence; }"));
		assertEquals(1, found.size());
		assertTrue(found.get(0), found.get(0).contains("this condition never ends the loop"));
	}

	@Test
	public void cgAllowSilencesIt() throws Exception {
		assertEquals(0, count("        // cg-allow alwaysSameCompare: kept for a wider v\n"
				+ "        if (v > 255) { y.write(1); }"));
	}
}
