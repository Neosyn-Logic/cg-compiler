/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_INPUT_UNCONNECTED;
import static com.neosyn.cg.validation.IssueCodes.WARN_INPUT_UNCONNECTED_IN_TEST;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
 * An instance input nothing connects is tied to 0 by every backend.
 * In a design network that blocks (a forgotten wire); in a test network (a `test:` property) it is a
 * warning -- the 30 census sites are all deliberate test-bench stubs.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class UnconnectedInputValidationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	/** "ERROR code: message" / "WARNING code: message" for the two unconnected-input codes only. */
	private List<String> unconnected(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic)
				.filter(d -> {
					String c = ((AbstractValidationDiagnostic) d).getIssueCode();
					return ERR_INPUT_UNCONNECTED.equals(c) || WARN_INPUT_UNCONNECTED_IN_TEST.equals(c);
				})
				.map(d -> (d.getSeverity() == Diagnostic.ERROR ? "ERROR " : "WARNING ")
						+ ((AbstractValidationDiagnostic) d).getIssueCode() + ": " + d.getMessage())
				.collect(Collectors.toList());
	}

	private static String net(String properties) {
		return "package t;\ntask Child { in u8 a; out u8 y; void loop() { y.write(a); } }\n"
				+ "network N {\n" + properties + "  out u8 o;\n  c = new Child();\n  c.writes(o);\n}\n";
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_INPUT_UNCONNECTED));
		assertFalse(BlockingIssueCodes.CODES.contains(WARN_INPUT_UNCONNECTED_IN_TEST));
	}

	@Test
	public void inADesignNetwork_isAnError() throws Exception {
		List<String> d = unconnected(net(""));
		assertEquals(d.toString(), 1, d.size());
		String m = d.get(0);
		assertTrue(m, m.startsWith("ERROR " + ERR_INPUT_UNCONNECTED));
		assertTrue(m, m.contains("input port 'a' of 'c' is not connected; the generated HDL ties it to 0"));
		assertTrue(m, m.contains("c.a.reads("));
	}

	@Test
	public void inATestNetwork_isAWarning() throws Exception {
		List<String> d = unconnected(net("  properties { test: { terminate: \"c.y\" } }\n"));
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("WARNING " + WARN_INPUT_UNCONNECTED_IN_TEST));
		assertTrue(d.get(0), d.get(0).contains("ties it to 0."));
	}

	@Test
	public void aConnectedInput_hasNoMessage() throws Exception {
		assertEquals(List.of(), unconnected("package t;\ntask Child { in u8 a; out u8 y; void loop() { y.write(a); "
				+ "} }\n"
				+ "network N {\n  in u8 i;\n  out u8 o;\n  c = new Child();\n  c.reads(i);\n  c.writes(o);\n}\n"));
	}

	@Test
	public void inATestNetwork_cgAllowSilencesTheWarning() throws Exception {
		String src = net("  properties { test: { terminate: \"c.y\" } }\n").replace("  c = new Child();",
				"  // cg-allow inputUnconnectedInTest: the test leaves port a unused on purpose\n  c = new Child();");
		assertEquals(List.of(), unconnected(src));
	}

	@Test
	public void inATestNetwork_withoutCgAllowStillWarns() throws Exception {
		List<String> d = unconnected(net("  properties { test: { terminate: \"c.y\" } }\n"));
		assertEquals(d.toString(), 1, d.size());
	}
}
