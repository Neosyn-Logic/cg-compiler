/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_PUSH_INTO_SLOW_BUILTIN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.CgValidator;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * A push network input that reaches std.math.Multiply / Divide (it takes a pair every 3 clocks,
 * no input FIFO) loses the pairs sent while it is busy, in iverilog and GHDL (measured 2026-12-20 on the kit's
 * MulStream). The same network with `in stream` inputs is back-pressured and passes (MultiplyStreamTest).
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PushIntoSlowBuiltinWarningTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<String> warnings(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic)
				.filter(d -> WARN_PUSH_INTO_SLOW_BUILTIN.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.map(d -> d.getMessage()).collect(Collectors.toList());
	}

	private static String net(String kind, String mul) {
		return "package t;\nnetwork N {\n  in " + kind + " int<32> a, b;\n  out push int<64> p;\n"
				+ "  f = new task { out stream int<32> ma; out stream int<32> mb;\n"
				+ "    void loop() { ma.write(a.read()); mb.write(b.read()); } };\n"
				+ "  m = new " + mul + "();\n  m.reads(f.ma, f.mb);\n"
				+ "  s = new task { in stream int<64> mp; void loop() { p.write(mp.read()); } };\n"
				+ "  s.reads(m.p);\n}\n";
	}

	@Test
	public void pushThroughAFeeder_isWarned() throws Exception {
		List<String> w = warnings(net("push", "std.math.Multiply"));
		assertEquals(w.toString(), 2, w.size());
		assertTrue(w.get(0), w.get(0).contains("push input 'a' reaches std.math.Multiply 'm'"));
		assertTrue(w.get(0), w.get(0).contains("`in stream`"));
	}

	@Test
	public void streamInputs_areNotWarned() throws Exception {
		assertEquals(List.of(), warnings(net("stream", "std.math.Multiply")));
	}
}
