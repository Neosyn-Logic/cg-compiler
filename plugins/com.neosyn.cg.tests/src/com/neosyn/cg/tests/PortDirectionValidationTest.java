/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_DIRECTION;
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
 * {@code .write()} on an input and {@code .read()} on an output were only warnings, and
 * writing an input emitted {@code i <= ...} on a Verilog {@code input}. Both are now blocking errors.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PortDirectionValidationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<Diagnostic> direction(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& ERR_PORT_DIRECTION.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_PORT_DIRECTION));
	}

	@Test
	public void writingAnInput_isAnError() throws Exception {
		List<Diagnostic> d = direction("package t;\ntask W { in push u8 i; void loop() { i.write(1); } }\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("'i' is an input port and cannot be written"));
	}

	@Test
	public void readingAnOutput_isAnError() throws Exception {
		List<Diagnostic> d = direction("package t;\ntask R { out push u8 o; void loop() { u8 v = o.read(); "
				+ "o.write(v); } }\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("'o' is an output"));
	}

	@Test
	public void readInWriteOut_isFine() throws Exception {
		assertEquals(List.of(), direction("package t;\ntask F { in push u8 i; out push u8 o; void loop() { "
				+ "o.write(i.read()); } }\n"));
	}
}
