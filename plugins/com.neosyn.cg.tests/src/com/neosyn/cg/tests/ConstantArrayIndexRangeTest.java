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

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.CgValidator;

/**
 * TRAPS T238: a compile-time constant array index past the end ({@code arr[4]} on {@code u8 arr[4]})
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
		assertTrue(d.get(0), d.get(0).startsWith("ERROR: Index 4 is outside the array"));
		assertTrue(d.get(0), d.get(0).contains("indexes are 0 to 3"));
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
		assertTrue(d.get(0), d.get(0).contains("indexes are 0 to 2"));
	}

	@Test
	public void lastIndex_loopIndex_andBitSelect_areFine() throws Exception {
		assertEquals(List.of(), t238("  void loop() { u8 s = arr[3]; for (u8 i = 0; i < 4; i++) { s += arr[i]; }"
				+ " y.write((u8) (s + (arr[3][7] ? 1 : 0) + x.read())); }"));
	}
}
