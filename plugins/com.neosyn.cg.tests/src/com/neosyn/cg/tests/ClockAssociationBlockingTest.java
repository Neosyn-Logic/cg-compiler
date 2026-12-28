/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_CLOCK_ASSOCIATION;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.instantiation.IInstantiator;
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
 * An instance with M &gt; 1 clocks in a network with more than M
 * clocks and no {@code clocks} property took the network's first M without a word; too few network
 * clocks only warned and left a clock input unconnected. Both are now blocking errors. Equal counts,
 * one network clock, one-clock instances and an explicit association are unchanged.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ClockAssociationBlockingTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	/** "ERROR code: message" for the T243 code only. */
	private List<String> t243(String source) throws Exception {
		// All tests share one instantiator: what an earlier test left in it must not count here.
		injector.getInstance(IInstantiator.class).clearData();
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic)
				.filter(d -> ERR_CLOCK_ASSOCIATION.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.map(d -> (d.getSeverity() == Diagnostic.ERROR ? "ERROR " : "WARNING ")
						+ ((AbstractValidationDiagnostic) d).getIssueCode() + ": " + d.getMessage())
				.collect(Collectors.toList());
	}

	/** A network with the given clocks instantiating Child (with the given clocks) with the given args. */
	private static String net(String netClocks, String childClocks, String args) {
		return "package t;\nnetwork N {\n  properties { clocks: [" + netClocks + "] }\n"
				+ "  in push u8 x; out push u8 y;\n  c = new Child(" + args + ");\n  c.reads(x); c.writes(y);\n}\n"
				+ "task Child {\n  properties { clocks: [" + childClocks + "] }\n"
				+ "  push { in u8 x; out u8 y; }\n  void loop() { y.write(x.read()); }\n}\n";
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_CLOCK_ASSOCIATION));
	}

	@Test
	public void moreNetworkClocks_withoutAssociation_isAnErrorThatShowsTheFix() throws Exception {
		List<String> d = t243(net("\"k1\", \"k2\", \"k3\"", "\"ca\", \"cb\"", ""));
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_CLOCK_ASSOCIATION));
		assertTrue(d.get(0), d.get(0).contains("Child has 2 clocks (ca, cb) and this network has 3 (k1, k2, k3)"));
		assertTrue(d.get(0), d.get(0).contains("new Child({ clocks: { ca: \"k1\", cb: \"k2\" } })"));
	}

	@Test
	public void fewerNetworkClocks_isAnError() throws Exception {
		List<String> d = t243(net("\"k1\", \"k2\"", "\"ca\", \"cb\", \"cc\"", ""));
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0), d.get(0).startsWith("ERROR " + ERR_CLOCK_ASSOCIATION));
		assertTrue(d.get(0), d.get(0).contains("not enough clocks given, expected 3 clocks, got 2"));
	}

	@Test
	public void explicitAssociation_isFine() throws Exception {
		assertEquals(List.of(), t243(net("\"k1\", \"k2\", \"k3\"", "\"ca\", \"cb\"", "{ clocks: { ca: \"k3\", cb: "
				+ "\"k1\" } }")));
		assertEquals(List.of(), t243(net("\"k1\", \"k2\", \"k3\"", "\"ca\", \"cb\"", "{ clocks: [\"k2\", \"k3\"] }")));
	}

	@Test
	public void equalCounts_oneNetworkClock_andOneClockInstances_areFine() throws Exception {
		assertEquals(List.of(), t243(net("\"k1\", \"k2\"", "\"ca\", \"cb\"", "")));
		assertEquals(List.of(), t243(net("\"k1\"", "\"ca\", \"cb\"", "")));
		assertEquals(List.of(), t243(net("\"k1\", \"k2\", \"k3\"", "\"ca\"", "")));
	}
}
