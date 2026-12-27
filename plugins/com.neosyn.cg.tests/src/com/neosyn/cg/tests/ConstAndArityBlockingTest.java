/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_GENERIC_TYPEARG_ARITY;
import static com.neosyn.cg.validation.IssueCodes.ERR_VAR_DECL;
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
 * A {@code const} with no initial value built with a warning and emitted a 1-bit port;
 * {@code new Cell<4, 1, 2>()} on a two-parameter task ignored the third argument behind a warning.
 * Both are blocking (no site in the cores relies on them).
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ConstAndArityBlockingTest {

	private static final String CELL = "task Cell<int W = 8, int EXPECT = 0xFF> { uint<W> reg; out uint<W> q;"
			+ " void setup() { reg = (uint<W>) EXPECT; } void loop() { q.write(reg); } }\n";

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<Diagnostic> errors(String source, String code) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& code.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	@Test
	public void bothAreBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_VAR_DECL));
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_GENERIC_TYPEARG_ARITY));
	}

	@Test
	public void constWithoutValue_isAnError() throws Exception {
		List<Diagnostic> d = errors("package t;\ntask NoDef { const int W; out uint<W> q; void loop() { q.write(1); } "
				+ "}\n",
				ERR_VAR_DECL);
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("declared constant"));
	}

	@Test
	public void constWithValue_isFine() throws Exception {
		assertEquals(List.of(), errors("package t;\ntask D { const int W = 5; out uint<W> q; void loop() { "
				+ "q.write(1); } }\n",
				ERR_VAR_DECL));
	}

	@Test
	public void tooManyTypeArguments_isAnError() throws Exception {
		List<Diagnostic> d = errors("package t;\nnetwork TooMany { c = new Cell<4, 1, 2>(); }\n" + CELL,
				ERR_GENERIC_TYPEARG_ARITY);
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("declares 2 parameter(s) but 3"));
	}

	@Test
	public void fewerOrEqualTypeArguments_areFine() throws Exception {
		assertEquals(List.of(), errors("package t;\nnetwork Ok { a = new Cell<4, 1>(); b = new Cell<4>(); c = new "
				+ "Cell(); }\n"
				+ CELL, ERR_GENERIC_TYPEARG_ARITY));
	}
}
