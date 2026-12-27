/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_LONG_ARITHMETIC_CHAIN;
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
 * Guards the long-arithmetic-chain hint (WARN_LONG_ARITHMETIC_CHAIN, Plane #326): a variable
 * accumulated by an unrolled constant-bound loop without a fence is one adder per iteration in one
 * cycle. Silent on short chains, fenced loops and adder trees; a warning, never an error.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class LongArithmeticChainHintTest {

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

	private List<Diagnostic> hints(String body) throws Exception {
		Module result = parseHelper.parse("package t;\n"
				+ "task T {\n"
				+ "    u8 a[16]; u8 b[16]; out push u32 dout;\n"
				+ "    void loop() {\n" + body + "    }\n"
				+ "}\n");
		assertNotNull("parse result", result);
		assertTrue("no parse errors", result.eResource().getErrors().isEmpty());
		List<Diagnostic> found = validatorTester.validate(result).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& WARN_LONG_ARITHMETIC_CHAIN.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
		for (Diagnostic d : found) {
			assertEquals(Diagnostic.WARNING, d.getSeverity());
		}
		return found;
	}

	private static String sum(int terms, String bodyOp) {
		return "        u32 sum = 0;\n"
				+ "        for (u5 i = 0; i < " + terms + "; i++) { sum = sum + " + bodyOp + "; }\n"
				+ "        dout.write(sum);\n";
	}

	@Test
	public void sixteenTermDotProduct_warnsWithTheFixes() throws Exception {
		List<Diagnostic> found = hints(sum(16, "a[i] * b[i]"));
		assertEquals(1, found.size());
		String m = found.get(0).getMessage();
		assertTrue(m, m.contains("'sum' is updated by a chain of 16 dependent additions and multiplications in one "
				+ "cycle"));
		assertTrue(m, m.contains("fence"));
		assertTrue(m, m.contains("adder tree (4 levels instead of 16)"));
		assertTrue(m, m.contains("multiplier"));
	}

	@Test
	public void sixteenTermPlainSum_warnsWithoutMultiplyRemark() throws Exception {
		List<Diagnostic> found = hints(sum(16, "a[i]"));
		assertEquals(1, found.size());
		assertFalse(found.get(0).getMessage().contains("multiplier"));
	}

	@Test
	public void compoundAssign_isAChainToo() throws Exception {
		assertEquals(1, hints("        u32 sum = 0;\n"
				+ "        for (u5 i = 0; i < 16; i++) { sum += a[i]; }\n"
				+ "        dout.write(sum);\n").size());
	}

	@Test
	public void fourTermSum_isSilent() throws Exception {
		assertEquals(0, hints(sum(4, "a[i] * b[i]")).size());
	}

	@Test
	public void fencedLoop_isSilent() throws Exception {
		assertEquals(0, hints("        u32 sum = 0;\n"
				+ "        for (u5 i = 0; i < 16; i++) { sum = sum + a[i]; fence; }\n"
				+ "        dout.write(sum);\n").size());
	}

	@Test
	public void adderTree_isSilent() throws Exception {
		assertEquals(0, hints("        u32 s0 = a[0] + a[1]; u32 s1 = a[2] + a[3];\n"
				+ "        u32 s2 = a[4] + a[5]; u32 s3 = a[6] + a[7];\n"
				+ "        u32 t0 = s0 + s1; u32 t1 = s2 + s3;\n"
				+ "        dout.write(t0 + t1);\n").size());
	}

	@Test
	public void independentWritesInALoop_areSilent() throws Exception {
		assertEquals(0, hints("        u32 x = 0;\n"
				+ "        for (u5 i = 0; i < 16; i++) { x = a[i] + b[i]; }\n"
				+ "        dout.write(x);\n").size());
	}

	@Test
	public void twoVariablesInOneLoop_oneWarningNamingBoth() throws Exception {
		List<Diagnostic> found = hints("        u32 n = 0; u32 res = 0;\n"
				+ "        for (u5 i = 0; i < 16; i++) { n = n + a[i]; res = res + b[i]; }\n"
				+ "        dout.write(n + res);\n");
		assertEquals(1, found.size());
		String m = found.get(0).getMessage();
		assertTrue(m, m.startsWith("'n', 'res' are updated by a chain of 16 dependent"));
	}

	@Test
	public void bitSerialShape_getsTheFenceFixNotTheAdderTree() throws Exception {
		List<Diagnostic> found = hints("        u32 n = 1; u32 res = 0;\n"
				+ "        for (u5 i = 0; i < 16; i++) { n = n + res; res = res + n; }\n"
				+ "        dout.write(res);\n");
		assertEquals(1, found.size());
		String m = found.get(0).getMessage();
		assertTrue(m, m.contains("Add a `fence` in the loop to compute one iteration per cycle, or pipeline it."));
		assertFalse(m, m.contains("adder tree"));
	}

	@Test
	public void pureAccumulation_keepsTheAdderTreeFix() throws Exception {
		String m = hints(sum(16, "a[i]")).get(0).getMessage();
		assertTrue(m, m.contains("adder tree"));
	}
}
