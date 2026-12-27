/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_ARRAY_INDEX_RANGE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.CgValidator;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * A compile-time constant array index past the end ({@code arr[4]} on {@code u8 arr[4]})
 * read arr[0] on every back end with no message. It is now a blocking error at the index; a run-time
 * index (a {@code for} index) is not checked.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ConstantArrayIndexRangeTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	/** "ERROR: message" for ERR_ARRAY_INDEX_RANGE only. */
	private List<String> t238(String body) throws Exception {
		String source = "package t;\ntask A {\n  push { in u8 x; out u8 y; }\n  const u8 N = 4;\n"
				+ "  u8 arr[4] = {11, 22, 33, 44};\n  u8 m[2][3];\n" + body + "\n}\n";
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic)
				.filter(d -> ERR_ARRAY_INDEX_RANGE.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.map(d -> (d.getSeverity() == Diagnostic.ERROR ? "ERROR: " : "WARNING: ") + d.getMessage())
				.collect(Collectors.toList());
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_ARRAY_INDEX_RANGE));
	}

	@Test
	public void readPastTheEnd_isAnError() throws Exception {
		List<String> d = t238("  void loop() { u8 v = arr[4]; y.write((u8) (v + x.read())); }");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR: index 4 is out of range for 'arr' (4 entries, 0..3)"));
		assertTrue(d.get(0), d.get(0).contains("index it the way the generator wrote it"));
	}

	@Test
	public void writePastTheEnd_isAnError() throws Exception {
		assertEquals(1, t238("  void loop() { arr[7] = x.read(); y.write(arr[0]); }").size());
	}

	@Test
	public void constIndexPastTheEnd_isAnError() throws Exception {
		assertEquals(1, t238("  void loop() { y.write((u8) (arr[N] + x.read())); }").size());
	}

	@Test
	public void secondDimension_isChecked() throws Exception {
		List<String> d = t238("  void loop() { m[1][3] = x.read(); y.write(m[1][2]); }");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).contains("(3 entries, 0..2)"));
	}

	@Test
	public void lastIndex_loopIndex_andBitSelect_areFine() throws Exception {
		assertEquals(List.of(), t238("  void loop() { u8 s = arr[3]; for (u8 i = 0; i < 4; i++) { s += arr[i]; }"
				+ " y.write((u8) (s + (arr[3][7] ? 1 : 0) + x.read())); }"));
	}

	// A for loop with constant bounds is a range, not a single value.
	@Test
	public void loopPastTheEnd_isAnErrorWithTheRange() throws Exception {
		List<String> d = t238("  void loop() { u8 s = 0; for (u8 i = 0; i < 8; i++) { s += arr[i]; } y.write(s); }");
		assertEquals(d.toString(), 1, d.size());
		assertEquals("ERROR: index 0..7 is out of range for 'arr' (4 entries, 0..3); a vector array has one entry per"
				+ " value written by its generator, so index it the way the generator wrote it", d.get(0));
	}

	@Test
	public void loopWithOffset_isChecked() throws Exception {
		assertEquals(1, t238("  void loop() { u8 s = 0; for (u8 i = 0; i < 4; i++) { s += arr[i + 1]; } y.write(s); "
				+ "}").size());
		assertEquals(1, t238("  void loop() { u8 s = 0; for (u8 i = 0; i <= 4; i++) { s += arr[i]; } y.write(s); "
				+ "}").size());
	}

	@Test
	public void loopInsideTheArray_orWithRuntimeBound_isFine() throws Exception {
		assertEquals(List.of(), t238("  void loop() { u8 s = 0; for (u8 i = 0; i < 4; i++) { s += arr[i]; }"
				+ " for (u8 j = 1; j <= 3; j++) { s += arr[j]; } for (u8 k = 0; k < x.read(); k++) { s += arr[k]; }"
				+ " for (u8 m2 = 0; m2 < 4; m2++) { s += arr[m2 - 1 + 1]; } y.write(s); }"));
	}

	/** SHA256_step1.cg: `if (t < 63) { hw = g + W[t + 1]; }` in a 0..63 loop never reads W[64]. */
	@Test
	public void guardedOrJumpingLoop_isNotClaimed() throws Exception {
		assertEquals(List.of(), t238("  void loop() { u8 s = 0; for (u8 i = 0; i < 4; i++) { if (i < 3) { s += arr[i "
				+ "+ 1]; } }"
				+ " for (u8 j = 0; j < 4; j++) { s += (j < 3) ? arr[j + 1] : 0; }"
				+ " for (u8 k = 0; k < 4; k++) { if (k == 3) { continue; } s += arr[k + 1]; } y.write(s); }"));
	}
}
