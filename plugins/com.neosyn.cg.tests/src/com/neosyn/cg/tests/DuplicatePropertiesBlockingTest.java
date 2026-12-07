/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_DUPLICATE_PROPERTIES;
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
 * TRAPS T242: a second {@code properties} block was reported by ERR_DUPLICATE_PROPERTIES, which was
 * not blocking: the CLI demoted it to a warning, generate said Success, and the earlier block was
 * dropped (a declared {@code reset: { active: "high", name: "rst" }} became the default {@code reset_n}).
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class DuplicatePropertiesBlockingTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<Diagnostic> duplicates(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& ERR_DUPLICATE_PROPERTIES.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_DUPLICATE_PROPERTIES));
	}

	@Test
	public void twoBlocks_isAnError() throws Exception {
		List<Diagnostic> d = duplicates("package t;\ntask D {\n"
				+ "  properties { reset: { type: \"synchronous\", active: \"high\", name: \"rst\" } }\n"
				+ "  push { in u8 x; out u8 y; }\n"
				+ "  properties { clock: \"clk\" }\n"
				+ "  void loop() { y.write(x.read()); }\n}\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("at most one 'properties' block"));
	}

	@Test
	public void oneBlock_andAnInnerTaskBlock_areFine() throws Exception {
		assertEquals(List.of(), duplicates("package t;\nnetwork N {\n"
				+ "  properties { clocks: [\"clk_a\"] }\n"
				+ "  a = new task { properties { clock: \"clk_a\" } void loop() { } };\n}\n"));
	}
}
