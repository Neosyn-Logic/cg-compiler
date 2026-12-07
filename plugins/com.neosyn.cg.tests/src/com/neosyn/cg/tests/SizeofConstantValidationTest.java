/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_SIZEOF_NOT_CONST;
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
 * TRAPS T235: {@code sizeof(v)} of a variable crashed the transform ("IllegalArgumentException --
 * value is not an int", no line, the task skipped). sizeof gives the number of bits to represent a
 * CONSTANT; a variable is now a blocking validation error at the line.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class SizeofConstantValidationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<Diagnostic> sizeofErrors(String body) throws Exception {
		Module module = parseHelper.parse("package t;\ntask S {\n    const u8 K = 200;\n"
				+ "    in u8 n; out u8 o; u8 st; u8 si = 3; u8 arr[4];\n"
				+ "    void loop() {\n" + body + "\n    }\n}\n");
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& ERR_SIZEOF_NOT_CONST.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_SIZEOF_NOT_CONST));
	}

	@Test
	public void variable_isAnError() throws Exception {
		// `sizeof(si)`: a state variable WITH an initial value was folded to that value by the evaluator.
		for (String body : new String[] { "u8 v = 3; o.write(sizeof(v));", "o.write(sizeof(st));",
				"o.write(sizeof(si));", "o.write(sizeof(n.read()));", "u8 v = 3; o.write(sizeof(v + 1));" }) {
			List<Diagnostic> d = sizeofErrors(body);
			assertEquals(body + " -> " + d, 1, d.size());
			String msg = d.get(0).getMessage();
			assertTrue(msg, msg.contains("sizeof needs a compile-time constant"));
			assertTrue(msg, msg.contains("not C's size of a type"));
		}
		String msg = sizeofErrors("u8 v = 3; o.write(sizeof(v));").get(0).getMessage();
		assertTrue(msg, msg.contains("`v` is a variable"));
	}

	@Test
	public void constants_andArrays_areFine() throws Exception {
		for (String body : new String[] { "o.write(sizeof(7));", "o.write(sizeof(K));", "o.write(sizeof(K - 1));",
				"o.write(sizeof(arr));" }) {
			assertEquals(body, List.of(), sizeofErrors(body));
		}
	}
}
