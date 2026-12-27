/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_WIDTH_MISMATCH;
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
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * {@code dut.writes(y)} binds by declaration order. When that lands a port of another width, the
 * width-mismatch message says so and names the fix; the named form stays silent.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PositionalBindingHintTest {

	private static final String DUT = "package test;\n"
			+ "task Dut { in push u8 a; out push bool zero; out push u8 y;\n"
			+ "  void loop() { u8 v = a.read; zero.write(v == 0); y.write(v); } }\n"
			+ "network Wrap { in push u8 a; out push bool zero; out push u8 y;\n"
			+ "  d = new Dut(); d.reads(a); d.writes(zero, y); }\n";

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private ValidatorTester<CgValidator> validatorTester;

	/** Builds the validator tester from the test injector. */
	@Before
	public void setUp() {
		validatorTester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
	}

	@Test
	public void testPositionalWriteNamesThePort() throws Exception {
		List<String> messages = mismatches(DUT
				+ "network Bench { out push u8 yo; dut = new Wrap(); dut.writes(yo); }\n");
		assertEquals(messages.toString(), 1, messages.size());
		String message = messages.get(0);
		assertTrue(message, message.contains("`dut.writes(...)` binds by declaration order to 'dut.zero'"));
		assertTrue(message, message.contains("name the port: `dut.y.writes(yo)`"));
	}

	@Test
	public void testNamedWriteHasNoHint() throws Exception {
		List<String> messages = mismatches(DUT
				+ "network Bench { out push u8 yo; out push bool zo; dut = new Wrap();\n"
				+ "  dut.y.writes(yo); dut.zero.writes(zo); }\n");
		assertTrue(messages.toString(), messages.isEmpty());
	}

	@Test
	public void testPlainMismatchKeepsOldText() throws Exception {
		List<String> messages = mismatches("package test;\n"
				+ "task P { out push u8 o; void setup() { o.write(0); } }\n"
				+ "task C { in push uint<4> i; void setup() { uint<4> v = i.read; } }\n"
				+ "network N { p = new P(); c = new C(); c.reads(p.o); }\n");
		assertEquals(messages.toString(), 1, messages.size());
		assertFalse(messages.get(0), messages.get(0).contains("declaration order"));
	}

	private List<String> mismatches(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("No parse errors", module.eResource().getErrors().isEmpty());
		return validatorTester.validate(module).getDiagnostic().getChildren().stream()
			.filter(d -> d.getSeverity() == Diagnostic.ERROR && d instanceof AbstractValidationDiagnostic
				&& ERR_PORT_WIDTH_MISMATCH.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
			.map(Diagnostic::getMessage).collect(Collectors.toList());
	}
}
