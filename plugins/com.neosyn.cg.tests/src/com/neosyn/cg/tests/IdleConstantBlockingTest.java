/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_IDLE_NOT_CONST;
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
 * TRAPS T253: {@code idle(k)} with a run-time {@code k} built without a message and waited ONE
 * cycle in the simulator and the HDL. TypeChecker.checkIdle existed but never ran (TypeChecker is
 * driven by doSwitch and had no caseStatementIdle). This pins that it runs and stops the build.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class IdleConstantBlockingTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<Diagnostic> idleErrors(String body) throws Exception {
		Module module = parseHelper.parse("package t;\ntask I {\n    const u8 N = 8;\n    in u4 n; out u4 o; u4 st; u4 si = 1;\n"
				+ "    void loop() {\n" + body + "\n        o.write(1);\n    }\n}\n");
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& ERR_IDLE_NOT_CONST.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_IDLE_NOT_CONST));
	}

	@Test
	public void runTimeCount_isAnError() throws Exception {
		// `idle(si)`: a state variable WITH an initial value is folded to that value by the
		// evaluator, so it passed until readsNonConstant (two UART tests had `idle(i & 3)`).
		for (String body : new String[] { "idle(n.read());", "u4 k = n.read(); idle(k);", "idle(st);",
				"u4 k = 3; idle(k);", "idle(si);", "idle(si & 3);" }) {
			List<Diagnostic> d = idleErrors(body);
			assertEquals(body + " -> " + d, 1, d.size());
			assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("compile-time constant"));
		}
	}

	/**
	 * TRAPS T256: beside a std-library instance the network's whole type check was skipped (a
	 * NullPointerException in the connectivity check ended the validation), so this built.
	 */
	@Test
	public void inlineTaskBesideAFifo_isChecked() throws Exception {
		Module module = parseHelper.parse("package t;\nnetwork W {\n"
				+ "    fifo = new std.fifo.SynchronousFIFO({size: 8, width: 8});\n"
				+ "    c = new task { out push u8 o; u8 k = 1; void loop() { o.write(k); idle(k); } };\n}\n");
		assertNotNull(module);
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		List<Diagnostic> d = tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(x -> x instanceof AbstractValidationDiagnostic
						&& ERR_IDLE_NOT_CONST.equals(((AbstractValidationDiagnostic) x).getIssueCode()))
				.collect(Collectors.toList());
		assertEquals(d.toString(), 1, d.size());
	}

	@Test
	public void zero_isAnError() throws Exception {
		List<Diagnostic> d = idleErrors("idle(0);");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("greater than zero"));
	}

	@Test
	public void constants_areFine() throws Exception {
		for (String body : new String[] { "idle(3);", "idle(N);", "idle(N * 2 - 1);", "idle(N / 2 - 1);" }) {
			assertEquals(body, List.of(), idleErrors(body));
		}
	}
}
