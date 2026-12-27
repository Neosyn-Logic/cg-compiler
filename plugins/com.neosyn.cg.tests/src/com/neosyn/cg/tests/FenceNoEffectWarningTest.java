/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_FENCE_NO_EFFECT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.CgValidator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

/**
 * A fence is never an error; it is warned about only where it ends no cycle. Each shape
 * here is one row of tools/qa/repro/T259-fence (run.sh), which measured the cycles a fence adds on the
 * bytecode sim, iverilog and GHDL -- all three agree. The old check called 54 of 57 census fences
 * "illegal", among them shapes that add a cycle (first in an else: load-bearing in the 8088 ExecutionUnit).
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class FenceNoEffectWarningTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private ValidatorTester<CgValidator> validatorTester;

	/** Creates the validator tester that checks sources against the compiler's validator. */
	@Before
	public void setUp() {
		validatorTester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
	}

	/** Every diagnostic of a loop() body, as "ERROR|WARNING code: message". */
	private List<String> diagnostics(String loopBody) throws Exception {
		String src = "package test;\ntask T {\n  out u32 o; u32 x; u32 i; bool yes;\n"
				+ "  void setup() { x = 0; i = 0; yes = true; }\n"
				+ "  void loop() {\n" + loopBody + "\n  }\n}\n";
		Module m = parseHelper.parse(src);
		assertNotNull(m);
		assertTrue("should parse: " + m.eResource().getErrors(), m.eResource().getErrors().isEmpty());
		AssertableDiagnostics diagnostics = validatorTester.validate(m);
		List<String> out = new ArrayList<>();
		for (Diagnostic d : diagnostics.getDiagnostic().getChildren()) {
			String code = d instanceof AbstractValidationDiagnostic
					? ((AbstractValidationDiagnostic) d).getIssueCode() : null;
			out.add((d.getSeverity() == Diagnostic.ERROR ? "ERROR " : "WARNING ") + code + ": " + d.getMessage());
		}
		return out;
	}

	/** Asserts how many no-effect warnings the body gets, and that nothing about a fence is an error. */
	private List<String> expect(int warnings, String loopBody) throws Exception {
		List<String> d = diagnostics(loopBody);
		long n = d.stream().filter(s -> s.startsWith("WARNING " + WARN_FENCE_NO_EFFECT + ":")).count();
		assertEquals(loopBody + "\n" + d, warnings, n);
		assertTrue(d.toString(), d.stream().noneMatch(s -> s.startsWith("ERROR")
				&& s.toLowerCase(Locale.ROOT).contains("fence")));
		return d;
	}

	// --- positions that ADD a cycle (measured): no message ---

	@Test
	public void midBlock() throws Exception {
		expect(0, "x = 1; fence; x = 2; o.write(x);");
	}

	@Test
	public void firstAndLastInIfBranches() throws Exception {
		expect(0, "x = 1; if (yes) { fence; x = 2; } else { fence; x = 4; } o.write(x);");
		expect(0, "x = 1; if (yes) { x = 2; fence; } o.write(x);");
	}

	@Test
	public void rightAfterOrBeforeAnIf() throws Exception {
		expect(0, "x = 1; if (yes) { x = 2; } fence; o.write(x);");
		expect(0, "x = 1; fence; if (yes) { x = 2; } o.write(x);");
	}

	@Test
	public void rightAfterAWhileAndFirstInAWhileBody() throws Exception {
		expect(0, "i = 0; while (i < 2) { i = i + 1; } fence; o.write(i);");
		expect(0, "i = 0; while (i < 2) { fence; i = i + 1; } o.write(i);");
	}

	@Test
	public void forLoopsAddCyclesWhereAWhileDoesNot() throws Exception {
		expect(0, "x = 1; fence; for (i = 0; i < 2; i++) { x = x + 1; } o.write(x);");
		expect(0, "for (i = 0; i < 2; i++) { x = x + 1; fence; } o.write(x);");
		expect(0, "for (i = 0; i < 2; i++) { x = x + 1; } fence; o.write(x);");
	}

	@Test
	public void theWaitIdiomGetsNoMessage() throws Exception {
		expect(0, "while (!yes) { fence; } o.write(1);");
		expect(0, "while (!yes) fence; o.write(1);");
	}

	// --- positions that add NOTHING (measured): one warning each ---

	@Test
	public void secondFenceInARow() throws Exception {
		List<String> d = expect(1, "x = 1; fence; fence; o.write(x);");
		assertTrue(d.toString(), d.stream().anyMatch(s -> s.contains("idle(n)")));
	}

	@Test
	public void nextToIdle() throws Exception {
		expect(1, "x = 1; idle(1); fence; o.write(x);");
		expect(1, "x = 1; fence; idle(1); o.write(x);");
	}

	@Test
	public void rightBeforeAWhile() throws Exception {
		expect(1, "i = 0; fence; while (i < 2) { i = i + 1; } o.write(i);");
	}

	@Test
	public void lastInAWhileBody() throws Exception {
		expect(1, "i = 0; while (i < 2) { i = i + 1; fence; } o.write(i);");
	}

	@Test
	public void firstOrLastInLoop() throws Exception {
		expect(1, "fence; x = 1; o.write(x);");
		expect(1, "x = 1; o.write(x); fence;");
	}

	// --- "nothing follows it" composes outward through an if that is the last statement (Nested.cg) ---

	@Test
	public void lastInABranchOfAnIfThatEndsLoop() throws Exception {
		// R1; the Intel-8088 BusController.cg:92 shape
		expect(1, "x = 1; o.write(x); if (yes) { x = 2; fence; } else { x = 3; }");
	}

	@Test
	public void lastInABranchOfAnIfThatEndsAWhileBody() throws Exception {
		// R2
		expect(1, "i = 0; while (i < 2) { i = i + 1; if (yes) { x = 2; fence; } } o.write(x);");
	}

	@Test
	public void butNotThroughAForBody() throws Exception {
		// R3: the for's `i++` runs after the body, so the fence adds a cycle
		expect(0, "for (i = 0; i < 2; i++) { x = x + 1; if (yes) { x = 2; fence; } } o.write(x);");
	}

	@Test
	public void andNotAtTheStartOfLoop() throws Exception {
		// R4: first in a branch of an if that starts loop() adds a cycle
		expect(0, "if (yes) { fence; x = 2; } o.write(x);");
	}
}
