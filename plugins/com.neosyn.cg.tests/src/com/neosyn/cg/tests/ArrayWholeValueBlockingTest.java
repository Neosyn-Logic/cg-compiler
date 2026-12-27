/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.BlockingIssueCodes.ERR_ARRAY_WHOLE_VALUE_USE;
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
 * There is no whole-array copy or compare: {@code b = a;} stopped the compiler with an internal error
 * or wrote HDL that did not build. Each form is one error on its line that names the element loop.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ArrayWholeValueBlockingTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	@Test
	public void stopsTheBuild() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_ARRAY_WHOLE_VALUE_USE));
	}

	@Test
	public void wholeArrayAssignmentIsRefused() throws Exception {
		for (String statement : List.of("b = a;", "b = c;", "b = w;", "b = T;", "b = 0;", "b += 1;", "b++;",
				"m = k;", "b = n == 1 ? a : b;", "qs = ps;", "ps = p;", "ps.x = 1;")) {
			assertOneError(statement, "element by element");
		}
	}

	@Test
	public void localDeclaredFromWholeArrayIsRefused() throws Exception {
		for (String statement : List.of("u8 d[4] = a;", "u8 d[4] = T;", "P d[2] = ps;", "P d = ps;")) {
			assertOneError(statement, "element by element");
		}
	}

	@Test
	public void comparingWholeArraysIsRefused() throws Exception {
		assertOneError("if (a == b) { q.write(1); }", "cannot be compared");
		assertOneError("if (a != b) { q.write(1); }", "cannot be compared");
	}

	@Test
	public void structArrayFieldNeedsElement() throws Exception {
		assertOneError("u8 v = ps.x;", "ps[i].field");
		assertOneError("q.write(ps.x);", "ps[i].field");
	}

	@Test
	public void elementsAndTablesAreFine() throws Exception {
		assertEquals(List.of(), errors("b[0] = a[1]; m[1][0] = k[0][1]; qs[1].x = ps[0].x; u8 v = T[n]; "
				+ "q.write((u8) (v + b[0]));"));
	}

	private void assertOneError(String statement, String expected) throws Exception {
		List<Diagnostic> found = errors(statement);
		assertEquals(statement + " " + found, 1, found.size());
		assertTrue(found.get(0).getMessage(), found.get(0).getMessage().contains(expected));
	}

	private List<Diagnostic> errors(String body) throws Exception {
		Module module = parseHelper.parse("package t;\ntask S {\n    struct P { u8 x; u8 y; }\n"
				+ "    const u8 T[4] = {1, 2, 3, 4};\n    out u8 q;\n    u8 n;\n    u8 c[4];\n    u16 w[4];\n"
				+ "    void loop() {\n        u8 a[4]; u8 b[4]; u8 m[2][2]; u8 k[2][2]; P p; P ps[2]; P qs[2];\n"
				+ body + "\n    }\n}\n");
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& ERR_ARRAY_WHOLE_VALUE_USE.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}
}
