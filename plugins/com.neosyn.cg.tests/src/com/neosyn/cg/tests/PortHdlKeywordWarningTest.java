/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_PORT_HDL_KEYWORD;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.xtext.junit4.validation.AssertableDiagnostics;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.CgValidator;

/**
 * TRAPS T27 (decision 2026-12-01: a warning, the HDL unchanged): a port named with a Verilog or VHDL
 * keyword is renamed by that backend ({@code edge} -> {@code edge_v} in Verilog only), silently.
 * The warning says which HDL renames it; a keyword of only one target also says the other keeps it.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PortHdlKeywordWarningTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private ValidatorTester<CgValidator> validatorTester;

	@Before
	public void setUp() {
		validatorTester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
	}

	/** The message of every T27 warning of {@code src}; the source must parse. */
	private List<String> warnings(String src) throws Exception {
		Module m = parseHelper.parse(src);
		assertNotNull(m);
		assertTrue("should parse: " + m.eResource().getErrors(), m.eResource().getErrors().isEmpty());
		AssertableDiagnostics diagnostics = validatorTester.validate(m);
		List<String> out = new ArrayList<>();
		for (Diagnostic d : diagnostics.getDiagnostic().getChildren()) {
			if (d instanceof AbstractValidationDiagnostic
					&& WARN_PORT_HDL_KEYWORD.equals(((AbstractValidationDiagnostic) d).getIssueCode())) {
				assertEquals("a warning, never blocking", Diagnostic.WARNING, d.getSeverity());
				out.add(d.getMessage());
			}
		}
		return out;
	}

	private static String task(String ports, String body) {
		return "package test;\ntask T {\n" + ports + "\n    void loop() {\n" + body + "\n    }\n}\n";
	}

	@Test
	public void aVerilogOnlyKeywordSaysTheVhdlKeepsIt() throws Exception {
		List<String> w = warnings(task("in push u8 x; out push bool edge;", "edge.write(x.read() > 3);"));
		assertEquals(w.toString(), 1, w.size());
		assertTrue(w.get(0), w.get(0).contains("`edge` is a Verilog keyword"));
		assertTrue(w.get(0), w.get(0).contains("`edge_v`"));
		assertTrue(w.get(0), w.get(0).contains("the VHDL keeps `edge`"));
	}

	@Test
	public void aVhdlOnlyKeywordInAnyCase() throws Exception {
		// VHDL folds case, as the Namer does: `Signal` is renamed too.
		List<String> w = warnings(task("in u8 x; out bool Signal;", "Signal.write(x.read() > 3);"));
		assertEquals(w.toString(), 1, w.size());
		assertTrue(w.get(0), w.get(0).contains("`Signal` is a VHDL keyword"));
		assertTrue(w.get(0), w.get(0).contains("the Verilog keeps `Signal`"));
	}

	@Test
	public void aKeywordOfBothSaysBoth() throws Exception {
		List<String> w = warnings(task("in u8 begin; out u8 y;", "y.write(begin.read());"));
		assertEquals(w.toString(), 1, w.size());
		assertTrue(w.get(0), w.get(0).contains("a keyword in Verilog and VHDL"));
	}

	@Test
	public void everyPortOfACommaListIsChecked() throws Exception {
		List<String> w = warnings(task("in u8 x; out push bool wire, y, next;", "wire.write(true); y.write(true); next.write(false);"));
		assertEquals(w.toString(), 2, w.size());
	}

	@Test
	public void controlOrdinaryNamesAndVerilogCaseAreQuiet() throws Exception {
		// Verilog is case-sensitive: `Edge` is not `edge`. A LOCAL named edge is not a port.
		assertEquals(0, warnings(task("in u8 x; out bool Edge; out u8 y;",
				"u8 edge = x.read(); Edge.write(edge > 3); y.write(edge);")).size());
	}
}
