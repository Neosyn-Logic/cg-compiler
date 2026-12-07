/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_CLOCK_DOMAIN_CROSSING;
import static com.neosyn.cg.validation.IssueCodes.ERR_CLOCK_DOMAIN_INPUT_SPLIT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
 * TRAPS T318. NetworkChecker's clock-domain check skipped every connection touching a combinational
 * instance: clk_a -&gt; combinational -&gt; clk_b compiled with no word (the direct wire is the blocking
 * "illegal crossing"), and a network input read in two clocks was never looked at. A combinational
 * instance now takes its drivers' domain, transitively; two driver domains, or its output read in
 * another clock, is the blocking crossing error with the path named. An input read in two clocks is
 * ERR_CLOCK_DOMAIN_INPUT_SPLIT, NOT blocking (founder call pending), so the CLI prints it as a warning.
 * Repro cases: tools/qa/repro/T318/.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ClockDomainCombinationalTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private static final String LIB = "task Pass {\n  properties { type: \"combinational\" }\n"
			+ "  in push u8 v; out push u8 q;\n  void loop() { if (v.available()) { q.write(v.read()); } }\n}\n"
			+ "task Src { out push u8 v; u8 n = 0; void loop() { v.write(n); n++; } }\n"
			+ "task Snk { in push u8 x; out push u8 y; void loop() { y.write(x.read()); } }\n";

	/** "ERROR|WARNING code: message" for the two clock-domain codes only. */
	private List<String> cdc(String network) throws Exception {
		Module module = parseHelper.parse("package t;\n" + network + LIB);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic)
				.filter(d -> {
					String code = ((AbstractValidationDiagnostic) d).getIssueCode();
					return ERR_CLOCK_DOMAIN_CROSSING.equals(code) || ERR_CLOCK_DOMAIN_INPUT_SPLIT.equals(code);
				})
				.map(d -> (d.getSeverity() == Diagnostic.ERROR ? "ERROR " : "WARNING ")
						+ ((AbstractValidationDiagnostic) d).getIssueCode() + ": " + d.getMessage())
				.collect(Collectors.toList());
	}

	private static final String TWO = "  properties { clocks: [\"clk_a\", \"clk_b\"] }\n";

	@Test
	public void crossingIsBlocking_inputSplitIsNot() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_CLOCK_DOMAIN_CROSSING));
		assertFalse(BlockingIssueCodes.CODES.contains(ERR_CLOCK_DOMAIN_INPUT_SPLIT));
	}

	@Test
	public void throughCombinational_isAnIllegalCrossingNamingThePath() throws Exception {
		List<String> d = cdc("network N {\n" + TWO + "  out push u8 res;\n"
				+ "  prod = new Src({ clock: \"clk_a\" });\n  pass = new Pass();\n  pass.reads(prod.v);\n"
				+ "  cons = new Snk({ clock: \"clk_b\" });\n  cons.reads(pass.q);\n  cons.writes(res);\n}\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_CLOCK_DOMAIN_CROSSING
				+ ": Clock domain: illegal crossing from 'prod.v' (clock 'clk_a') to 'cons.x' (clock 'clk_b')"));
		assertTrue(d.get(0), d.get(0).endsWith("prod.v -> pass -> cons.x"));
	}

	@Test
	public void throughAChainOfCombinational_isCaughtTransitively() throws Exception {
		List<String> d = cdc("network N {\n" + TWO + "  out push u8 res;\n"
				+ "  prod = new Src({ clock: \"clk_a\" });\n  p1 = new Pass();\n  p1.reads(prod.v);\n"
				+ "  p2 = new Pass();\n  p2.reads(p1.q);\n"
				+ "  cons = new Snk({ clock: \"clk_b\" });\n  cons.reads(p2.q);\n  cons.writes(res);\n}\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).endsWith("prod.v -> p1 -> p2 -> cons.x"));
	}

	@Test
	public void combinationalFedFromTwoClocks_isOneErrorAtTheMix() throws Exception {
		List<String> d = cdc("network N {\n" + TWO + "  out push u8 res;\n"
				+ "  pa = new Src({ clock: \"clk_a\" });\n  pb = new Src({ clock: \"clk_b\" });\n"
				+ "  join = new task {\n    properties { type: \"combinational\" }\n"
				+ "    in push u8 a, b; out push u8 s;\n"
				+ "    void loop() { if (a.available() && b.available()) { s.write((u8)(a.read() + b.read())); } }\n  };\n"
				+ "  join.reads(pa.v, pb.v);\n  after = new Pass();\n  after.reads(join.s);\n"
				+ "  cons = new Snk({ clock: \"clk_a\" });\n  cons.reads(after.q);\n  cons.writes(res);\n}\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).contains("illegal crossing inside combinational instance 'join'"));
		assertTrue(d.get(0), d.get(0).contains("pa.v -> join (clock 'clk_a') and pb.v -> join (clock 'clk_b')"));
	}

	@Test
	public void inputReadInTwoClocks_isANonBlockingDiagnostic() throws Exception {
		List<String> d = cdc("network N {\n" + TWO + "  in push u8 cfg; out push u8 ra, rb;\n"
				+ "  useA = new Snk({ clock: \"clk_a\" });\n  useA.reads(cfg);\n  useA.writes(ra);\n"
				+ "  pass = new Pass();\n  pass.reads(cfg);\n"
				+ "  useB = new Snk({ clock: \"clk_b\" });\n  useB.reads(pass.q);\n  useB.writes(rb);\n}\n");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_CLOCK_DOMAIN_INPUT_SPLIT
				+ ": Clock domain: network input 'cfg' is read in 2 clocks, clock 'clk_a' (useA.x) and clock 'clk_b' (pass -> useB.x)"));
	}

	@Test
	public void combinationalInsideOneDomain_isFine() throws Exception {
		assertEquals(List.of(), cdc("network N {\n" + TWO + "  in push u8 cfg; out push u8 ra, rb, rc;\n"
				+ "  pa = new Src({ clock: \"clk_a\" });\n  a1 = new Pass();\n  a1.reads(pa.v);\n"
				+ "  a2 = new Pass();\n  a2.reads(a1.q);\n"
				+ "  ca = new Snk({ clock: \"clk_a\" });\n  ca.reads(a2.q);\n  ca.writes(ra);\n"
				+ "  pb = new Src({ clock: \"clk_b\" });\n  b1 = new Pass();\n  b1.reads(pb.v);\n"
				+ "  cb = new Snk({ clock: \"clk_b\" });\n  cb.reads(b1.q);\n  cb.writes(rb);\n"
				+ "  c1 = new Pass();\n  c1.reads(cfg);\n"
				+ "  cc = new Snk({ clock: \"clk_b\" });\n  cc.reads(c1.q);\n  cc.writes(rc);\n}\n"));
	}

	@Test
	public void oneClockNetwork_isNotChecked() throws Exception {
		assertEquals(List.of(), cdc("network N {\n  in push u8 cfg; out push u8 ra, rb;\n"
				+ "  pass = new Pass();\n  pass.reads(cfg);\n"
				+ "  ca = new Snk();\n  ca.reads(pass.q);\n  ca.writes(ra);\n"
				+ "  cb = new Snk();\n  cb.reads(cfg);\n  cb.writes(rb);\n}\n"));
	}

	@Test
	public void crossingThroughASynchronizer_isFine() throws Exception {
		assertEquals(List.of(), cdc("network N {\n" + TWO + "  out push u8 res;\n"
				+ "  prod = new Src({ clock: \"clk_a\" });\n  pre = new Pass();\n  pre.reads(prod.v);\n"
				+ "  sync = new std.lib.SynchronizerMux({ clocks: [\"clk_a\", \"clk_b\"], width: 8, stages: 2 });\n"
				+ "  sync.reads(pre.q);\n"
				+ "  post = new task {\n    properties { type: \"combinational\" }\n"
				+ "    in u8 d; out u8 e;\n    void loop() { e.write(d.read); }\n  };\n  post.reads(sync.dout);\n"
				+ "  cons = new task {\n    properties { clock: \"clk_b\" }\n"
				+ "    in u8 e; out push u8 w;\n    void loop() { w.write(e.read); }\n  };\n"
				+ "  cons.reads(post.e);\n  cons.writes(res);\n}\n"));
	}

	@Test
	public void multiClockSubNetwork_isFine_andItsOutputBackInTheOtherClockIsNot() throws Exception {
		String cross = "network Cross {\n  properties { clocks: [\"ci\", \"co\"] }\n  in push u8 a; out push u8 b;\n"
				+ "  w = new task {\n    properties { clock: \"ci\" }\n    in push u8 a; out stream u8 v;\n"
				+ "    void loop() { v.write(a.read()); }\n  };\n  w.reads(a);\n"
				+ "  fifo = new std.fifo.AsynchronousFIFO({ clocks: [\"ci\", \"co\"], size: 4, width: 8 });\n"
				+ "  fifo.reads(w.v);\n"
				+ "  r = new task {\n    properties { clock: \"co\" }\n    in stream u8 d; out push u8 b;\n"
				+ "    void loop() { if (d.available()) { b.write(d.read()); } }\n  };\n"
				+ "  r.reads(fifo.dout);\n  r.writes(b);\n}\n";
		String top = "network N {\n" + TWO + "  out push u8 res;\n"
				+ "  prod = new Src({ clock: \"clk_a\" });\n  pre = new Pass();\n  pre.reads(prod.v);\n"
				+ "  x = new Cross({ clocks: [\"clk_a\", \"clk_b\"] });\n  x.reads(pre.q);\n"
				+ "  post = new Pass();\n  post.reads(x.b);\n"
				+ "  cons = new Snk({ clock: \"%s\" });\n  cons.reads(post.q);\n  cons.writes(res);\n}\n";
		assertEquals(List.of(), cdc(cross + String.format(top, "clk_b")));
		List<String> d = cdc(cross + String.format(top, "clk_a"));
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).endsWith("x.b -> post -> cons.x"));
	}
}
