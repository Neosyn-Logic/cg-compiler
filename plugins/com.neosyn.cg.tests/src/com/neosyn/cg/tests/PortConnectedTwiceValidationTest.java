/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_CONNECTED_TWICE;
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
 * TRAPS T234: a port connected twice in a network was only a warning. A network output written by
 * two instances became a multi-driven net in the Verilog; an instance input fed from two sources
 * named the port twice in one instantiation. Both are now a blocking error.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PortConnectedTwiceValidationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<Diagnostic> connectedTwice(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& ERR_PORT_CONNECTED_TWICE.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	private static final String WRITERS = ""
			+ "  a = new task { out push u8 y; void loop() { y.write(1); } };\n"
			+ "  b = new task { out push u8 y; void loop() { y.write(2); } };\n";

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_PORT_CONNECTED_TWICE));
	}

	@Test
	public void anOutputWrittenByTwoInstances_isAnError() throws Exception {
		List<Diagnostic> d = connectedTwice("package t;\nnetwork Two {\n  out push u8 o;\n" + WRITERS
				+ "  a.writes(o);\n  b.writes(o);\n}\n");
		assertEquals(d.toString(), 1, d.size());
		String msg = d.get(0).getMessage();
		assertTrue(msg, msg.contains("output port 'o' is connected too many times (expected 1, actual 2)"));
		assertTrue(msg, msg.contains("Connect exactly one writer."));
	}

	@Test
	public void anInputFedFromTwoSources_isAnError() throws Exception {
		List<Diagnostic> d = connectedTwice("package t;\nnetwork In2 {\n" + WRITERS
				+ "  c = new task { in push u8 i; void loop() { u8 v = i.read(); } };\n"
				+ "  c.reads(a.y);\n  b.writes(c.i);\n}\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("input port 'i' of 'c' is connected too many times"));
	}

	@Test
	public void oneWriterEach_isFine() throws Exception {
		assertEquals(List.of(), connectedTwice("package t;\nnetwork One {\n  out push u8 o, p;\n" + WRITERS
				+ "  a.writes(o);\n  b.writes(p);\n}\n"));
	}
}
