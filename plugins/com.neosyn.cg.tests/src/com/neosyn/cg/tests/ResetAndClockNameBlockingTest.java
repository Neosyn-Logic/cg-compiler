/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_CLOCK_NAME;
import static com.neosyn.cg.validation.IssueCodes.ERR_RESET_FORM;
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
 * TRAPS T244: an instance {@code reset: "ready"} crashed the HDL emitter (ClassCastException, network
 * skipped), and a clock named {@code 9clk} built behind Success into {@code posedge 9clk}. Both are now
 * blocking errors; a reset object with a name and an identifier clock are unchanged.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ResetAndClockNameBlockingTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	/** "ERROR code: message" for the two T244 codes only. */
	private List<String> t244(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic)
				.filter(d -> {
					String c = ((AbstractValidationDiagnostic) d).getIssueCode();
					return ERR_RESET_FORM.equals(c) || ERR_CLOCK_NAME.equals(c);
				})
				.map(d -> (d.getSeverity() == Diagnostic.ERROR ? "ERROR " : "WARNING ")
						+ ((AbstractValidationDiagnostic) d).getIssueCode() + ": " + d.getMessage())
				.collect(Collectors.toList());
	}

	private static String net(String args) {
		return "package t;\nnetwork RR {\n  in push u8 x; out push u8 y;\n  c = new Child(" + args + ");\n"
				+ "  c.reads(x); c.writes(y);\n}\n"
				+ "task Child {\n  push { in u8 x; out u8 y; }\n  void loop() { y.write(x.read()); }\n}\n";
	}

	private static String clocked(String clocks) {
		return "package t;\ntask C {\n  properties { clocks: [" + clocks + "] }\n"
				+ "  push { in u8 x; out u8 y; }\n  void loop() { y.write(x.read()); }\n}\n";
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_RESET_FORM));
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_CLOCK_NAME));
	}

	@Test
	public void resetString_isAnError() throws Exception {
		List<String> d = t244(net("{ reset: \"ready\" }"));
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_RESET_FORM));
		assertTrue(d.get(0), d.get(0).contains("reset must be null or an object"));
	}

	@Test
	public void resetNumber_andNameNotAString_areErrors() throws Exception {
		assertEquals(1, t244(net("{ reset: 3 }")).size());
		assertEquals(1, t244(net("{ reset: { name: 3 } }")).size());
	}

	@Test
	public void declaredResetString_isAnError() throws Exception {
		List<String> d = t244("package t;\ntask E {\n  properties { reset: \"ready\" }\n"
				+ "  push { in u8 x; out u8 y; }\n  void loop() { y.write(x.read()); }\n}\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_RESET_FORM));
	}

	@Test
	public void resetObjectWithName_withoutName_andNull_areFine() throws Exception {
		assertEquals(List.of(), t244(net("{ reset: { type: \"asynchronous\", active: \"low\", name: \"reset_n\" } }")));
		// no name: the declaration default (reset_n), as the properties page says -- it crashed on JsonNull
		assertEquals(List.of(), t244(net("{ reset: { type: \"synchronous\" } }")));
		assertEquals(List.of(), t244(net("{ reset: null }")));
		assertEquals(List.of(), t244(net("")));
	}

	@Test
	public void clockNotAnIdentifier_isAnError() throws Exception {
		List<String> d = t244(clocked("\"clk_a\", \"9clk\""));
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_CLOCK_NAME));
		assertTrue(d.get(0), d.get(0).contains("\"9clk\""));
		assertEquals(1, t244(clocked("\"clk-a\"")).size());
	}

	@Test
	public void identifierClocks_areFine() throws Exception {
		assertEquals(List.of(), t244(clocked("\"clock\", \"clk_25M\", \"_c2\", \"MDC\"")));
	}

	/**
	 * TRAPS T314: the same properties inside an anonymous INNER task ({@code c = new task { ... };}).
	 * The error was recorded on the inner task, whose error list nobody printed: {@code reset: "ready"}
	 * crashed the HDL emitter with no line error, and {@code clocks: ["9clk"]} built behind Success.
	 */
	private static String inner(String props) {
		return "package t;\nnetwork RR {\n  in push u8 x; out push u8 y;\n"
				+ "  c = new task {\n    properties { " + props + " }\n"
				+ "    push { in u8 x; out u8 y; }\n    void loop() { y.write(x.read()); }\n  };\n"
				+ "  c.reads(x); c.writes(y);\n}\n";
	}

	@Test
	public void innerTaskResetString_isAnError() throws Exception {
		List<String> d = t244(inner("reset: \"ready\""));
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_RESET_FORM));
	}

	@Test
	public void innerTaskClockNotAnIdentifier_isAnError() throws Exception {
		List<String> d = t244(inner("clocks: [\"9clk\"]"));
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_CLOCK_NAME));
	}

	@Test
	public void innerTaskValidProperties_areFine() throws Exception {
		assertEquals(List.of(), t244(inner("clocks: [\"clk_a\"], reset: { type: \"synchronous\" }")));
	}
}
