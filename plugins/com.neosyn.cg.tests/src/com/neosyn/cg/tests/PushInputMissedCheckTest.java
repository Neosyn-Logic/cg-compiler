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
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.passes.IrPassChain;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * A port written in several separate `if`s of one loop() pass makes the scheduler start a
 * new cycle at each further write, so a push input read in only one of those cycles loses the values
 * sent in the others (StreetTwo, LostWrite: 1 of 4 events). The warning, its line, the fix it
 * suggests, and the shapes that must stay silent. The suggested rewrite itself is checked in the
 * simulator and both HDLs by bytecode/PushOneWriteSiteTest.cg.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PushInputMissedCheckTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private IInstantiator instantiator;

	/** Every warning IrPassChain prints for task W (its loop body starts on line 9). */
	private List<String> printed(String ports, String loopBody) throws Exception {
		Module module = parseHelper.parse("package test;\n"
				+ "task W {\n"
				+ ports
				+ "    u5 seen = 0;\n"
				+ "    u8 wait = 0;\n"
				+ "    bool armed = true;\n"
				+ "    u8 v;\n"
				+ "    void loop() {\n"
				+ loopBody
				+ "    }\n"
				+ "}\n");
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		CgEntity cxEntity = module.getEntities().get(0);
		instantiator.update(module);
		Entity[] holder = { null };
		instantiator.forEachMapping(cxEntity, entity -> holder[0] = entity);
		List<String> warnings = new ArrayList<>();
		IrPassChain.transformTask(instantiator, (Task) cxEntity, (Actor) holder[0], warnings::add);
		return warnings;
	}

	/** The "can be missed" warnings of {@link #printed}. */
	private List<String> warnings(String ports, String loopBody) throws Exception {
		List<String> warnings = printed(ports, loopBody);
		List<String> missed = new ArrayList<>();
		for (String w : warnings) {
			if (w.contains("can be missed")) {
				missed.add(w);
			}
		}
		return missed;
	}

	private static final String PUSH_IN = "    in push bool ev; out push bool b;\n";

	/** LostWrite: three writes inside the event `if`, a fourth in an independent timer `if`. */
	private static final String FOUR_SITES = ""
			+ "        if (ev.available()) {\n"            // 9
			+ "            bool e = ev.read();\n"          // 10
			+ "            seen++;\n"                      // 11
			+ "            if (seen == 9) { b.write(true); }\n"   // 12
			+ "            if (seen == 17) { b.write(true); }\n"  // 13
			+ "            if (seen == 21) { b.write(true); }\n"  // 14
			+ "        }\n"
			+ "        if (armed) {\n"
			+ "            wait++;\n"
			+ "            if (wait == 5) { b.write(true); armed = false; }\n" // 18
			+ "        }\n";

	@Test
	public void writesInSeparateIfs_warnAtTheFirstWrite_withTheFix() throws Exception {
		List<String> w = warnings(PUSH_IN, FOUR_SITES);
		assertEquals(w.toString(), 1, w.size());
		String m = w.get(0);
		assertTrue(m, m.contains(":12: push input `ev` can be missed: `b` is written at 4 places"));
		assertTrue(m, m.contains("(lines 12, 13, 14, 18)"));
		assertTrue(m, m.contains("a push sender never waits"));
		assertTrue(m, m.contains("decide in a local and write once at the end"));
		assertTrue(m, m.contains("if (send) { b.write(v); }"));
		assertTrue(m, m.contains("make `ev` a stream input"));
	}

	/** The rewrite the warning suggests (OneSite): one write site, one cycle per pass. */
	@Test
	public void oneWriteSite_isNoWarning() throws Exception {
		assertEquals(List.of(), warnings(PUSH_IN, ""
				+ "        bool w = false;\n"
				+ "        if (ev.available()) {\n"
				+ "            bool e = ev.read();\n"
				+ "            seen++;\n"
				+ "            if (seen == 9 || seen == 17 || seen == 21) { w = true; }\n"
				+ "        }\n"
				+ "        if (armed) {\n"
				+ "            wait++;\n"
				+ "            if (wait == 5) { w = true; armed = false; }\n"
				+ "        }\n"
				+ "        if (w) { b.write(true); }\n"));
	}

	/** A stream input's sender waits for the cycle that reads it: nothing is lost. */
	@Test
	public void streamInput_isNoWarning() throws Exception {
		assertEquals(List.of(), warnings("    in stream bool ev; out push bool b;\n", FOUR_SITES));
	}

	/** A serializer means its cycles (ARP_Send, AddRoundKey): two writes in sequence, no `if`s. */
	@Test
	public void writesInSequence_isNoWarning() throws Exception {
		assertEquals(List.of(), warnings("    in push u8 a; out push u8 y;\n", ""
				+ "        if (a.available()) { v = a.read(); }\n"
				+ "        y.write(v);\n"
				+ "        y.write(v + 1);\n"));
	}

	/** Writes nested in one another's `if` are one decision, not alternatives. */
	@Test
	public void writeNestedInTheOthersIf_isNoWarning() throws Exception {
		assertEquals(List.of(), warnings(PUSH_IN, ""
				+ "        if (ev.available()) {\n"
				+ "            bool e = ev.read();\n"
				+ "            b.write(e);\n"
				+ "            if (e) { b.write(false); }\n"
				+ "        }\n"));
	}

	/** This warning comes from the lowering, after validation: its cg-allow is read there. */
	@Test
	public void readInSomeCyclesOnly_isSilencedByItsPragma() throws Exception {
		String ports = "    properties { test: { ev: [true, false], b: [true, false] } }\n" + PUSH_IN;
		String read = "        bool e = ev.read();";
		String rest = "\n        fence;\n        b.write(e);\n";
		String pragma = "// cg-allow pushInputNotReadEveryCycle: the test drives every other cycle";

		assertEquals(1, readOnly(printed(ports, read + rest)));
		assertEquals(0, readOnly(printed(ports, read + " " + pragma + rest)));
		assertEquals(0, readOnly(printed(ports, "        " + pragma + "\n" + read + rest)));
		assertEquals(1, readOnly(printed(ports, read + " // cg-allow sumWraps: other" + rest)));
	}

	private static long readOnly(List<String> warnings) {
		return warnings.stream().filter(w -> w.contains("push input the task reads in only")).count();
	}
}
