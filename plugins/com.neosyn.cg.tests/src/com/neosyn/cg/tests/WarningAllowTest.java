/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.validation.CgValidator;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.cg.validation.WarningAllow;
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

/** Guards the {@code // cg-allow <name>: <reason>} pragma (see {@link WarningAllow}). */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class WarningAllowTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private ValidatorTester<CgValidator> validatorTester;

	/** Gives each test a fresh validator tester. */
	@Before
	public void setUp() {
		// All tests share one instantiator: what an earlier test left in it must not count here.
		injector.getInstance(IInstantiator.class).clearData();
		validatorTester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
	}

	private List<Diagnostic> issues(String source, String code) throws Exception {
		Module result = parseHelper.parse(source);
		assertNotNull("parse result", result);
		assertTrue("no parse errors", result.eResource().getErrors().isEmpty());
		return validatorTester.validate(result).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& code.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	private static final String ARR = IssueCodes.WARN_ARRAY_IN_FLIP_FLOPS;

	/** A task whose clear loop (line 6 of the file when nothing is inserted) triggers the array warning. */
	private static String arrayTask(String above, String eol, String second) {
		return "package t;\n"
				+ "task T {\n"
				+ "    in u8 addr; in u8 din; in bool we; out push u8 dout;\n"
				+ "    u8 mem[256]; u8 mem2[256];\n"
				+ "    void loop() {\n"
				+ "        u8 a = addr.read; u8 d = din.read; bool w = we.read;\n"
				+ "        if (w) { mem[a] = d; }\n"
				+ "        dout.write(mem[a]);\n"
				+ "        if (w) { mem2[a] = d; }\n"
				+ "        dout.write(mem2[a]);\n"
				+ above
				+ "        if (a == 255) { for (u9 i = 0; i < 256; i++) { mem[i] = 0; } }" + eol + "\n"
				+ second
				+ "    }\n"
				+ "}\n";
	}

	private static final String SECOND_LOOP =
			"        if (a == 254) { for (u9 j = 0; j < 256; j++) { mem2[j] = 1; } }\n";

	@Test
	public void noPragma_warns() throws Exception {
		assertEquals(1, issues(arrayTask("", "", ""), ARR).size());
	}

	@Test
	public void pragmaAbove_silences() throws Exception {
		String src = arrayTask("        // cg-allow arrayInFlipFlops: lookup table wanted in flip-flops\n", "", "");
		assertEquals(0, issues(src, ARR).size());
		assertEquals(0, issues(src, IssueCodes.WARN_ALLOW_NO_REASON).size());
		assertEquals(0, issues(src, IssueCodes.WARN_ALLOW_UNKNOWN_NAME).size());
	}

	@Test
	public void pragmaAtEndOfLine_silences() throws Exception {
		assertEquals(0, issues(arrayTask("", " // cg-allow arrayInFlipFlops: wanted", ""), ARR).size());
	}

	@Test
	public void pragmaForAnotherWarning_doesNotSilence() throws Exception {
		assertEquals(1, issues(arrayTask("        // cg-allow wideMultiply: other\n", "", ""), ARR).size());
	}

	@Test
	public void stackedPragmas_allApplyToTheCodeLineBelow() throws Exception {
		String upper = "        // cg-allow arrayInFlipFlops: lookup table wanted\n";
		String lower = "        // cg-allow wideMultiply: another reason\n";
		assertEquals(0, issues(arrayTask(upper + lower, "", ""), ARR).size());
		assertEquals(0, issues(arrayTask(lower + upper, "", ""), ARR).size());
	}

	@Test
	public void stackedPragmasWithBlankLineOrCodeBetween_stillStop() throws Exception {
		String upper = "        // cg-allow arrayInFlipFlops: lookup table wanted\n";
		String lower = "        // cg-allow wideMultiply: another reason\n";
		assertEquals(1, issues(arrayTask(upper + "\n" + lower, "", ""), ARR).size());
		assertEquals(1, issues(arrayTask(upper + "        dout.write(a);\n" + lower, "", ""), ARR).size());
	}

	@Test
	public void pragmaTwoLinesAbove_doesNotSilence() throws Exception {
		assertEquals(1, issues(arrayTask("        // cg-allow arrayInFlipFlops: far\n\n", "", ""), ARR).size());
	}

	@Test
	public void endOfLinePragmaOfThePreviousLine_doesNotReachDown() throws Exception {
		String src = arrayTask("        dout.write(mem[a]); // cg-allow arrayInFlipFlops: not mine\n", "", "");
		assertEquals(1, issues(src, ARR).size());
	}

	@Test
	public void missingReason_warnsAndStillSilences() throws Exception {
		String src = arrayTask("        // cg-allow arrayInFlipFlops\n", "", "");
		assertEquals(0, issues(src, ARR).size());
		List<Diagnostic> no = issues(src, IssueCodes.WARN_ALLOW_NO_REASON);
		assertEquals(1, no.size());
		assertTrue(no.get(0).getMessage(), no.get(0).getMessage().contains("say why this warning is allowed"));
		assertEquals(Diagnostic.WARNING, no.get(0).getSeverity());
	}

	@Test
	public void unknownName_warnsAndListsTheKnownOnes() throws Exception {
		String src = arrayTask("        // cg-allow noSuchThing: x\n", "", "");
		List<Diagnostic> bad = issues(src, IssueCodes.WARN_ALLOW_UNKNOWN_NAME);
		assertEquals(1, bad.size());
		String m = bad.get(0).getMessage();
		assertTrue(m, m.startsWith("no such warning: 'noSuchThing'; known: "));
		assertTrue(m, m.contains("arrayInFlipFlops") && m.contains("wideMultiply"));
		assertEquals(1, issues(src, ARR).size());
	}

	@Test
	public void secondIdenticalWarningElsewhere_stillShows() throws Exception {
		String src = arrayTask("        // cg-allow arrayInFlipFlops: first only\n", "", SECOND_LOOP);
		assertEquals(1, issues(src, ARR).size());
		assertEquals(2, issues(arrayTask("", "", SECOND_LOOP), ARR).size());
	}

	@Test
	public void wideMultiply_silenced() throws Exception {
		String body = "package t;\n"
				+ "task M {\n"
				+ "    in int<32> a; in int<32> b; out int<64> p;\n"
				+ "%s"
				+ "    void loop() {\n"
				+ "        p.write(a.read() * b.read());%s\n"
				+ "    }\n"
				+ "}\n";
		String code = IssueCodes.WARN_WIDE_MULTIPLY;
		assertEquals(1, issues(String.format(body, "", ""), code).size());
		assertEquals(0, issues(String.format(body.replace("p.write", "// cg-allow wideMultiply: one DSP chain\n     "
				+ "   p.write"), "", ""), code).size());
		assertEquals(0, issues(String.format(body, "", " // cg-allow wideMultiply: slow clock"), code).size());
	}

	@Test
	public void names_followOneRule() {
		assertEquals("arrayInFlipFlops", WarningAllow.nameOf(IssueCodes.WARN_ARRAY_IN_FLIP_FLOPS));
		assertEquals("wideMultiply", WarningAllow.nameOf(IssueCodes.WARN_WIDE_MULTIPLY));
		assertEquals("portHdlKeyword", WarningAllow.nameOf(IssueCodes.WARN_PORT_HDL_KEYWORD));
		assertEquals(null, WarningAllow.nameOf(IssueCodes.WARN_ALLOW_NO_REASON));
		assertTrue(WarningAllow.knownNames().keySet().toString(), WarningAllow.knownNames().size() >= 14);
	}
}
