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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.google.inject.Inject;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.IrFinding;
import com.neosyn.cg.internal.compiler.PushWriteOnceFix;
import com.neosyn.cg.internal.compiler.passes.IrPassChain;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;

/**
 * TRAPS T227, the editor's quick fix: the edits the T227 warning carries, applied to the source,
 * give "decide in a local, write once at the end" -- and the rewritten task compiles WITHOUT the
 * warning. Plus the shapes the fix must not be offered for.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PushWriteOnceFixTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private IInstantiator instantiator;

	private List<IrFinding> findings(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		CgEntity cxEntity = module.getEntities().get(0);
		instantiator.update(module);
		Entity[] holder = { null };
		instantiator.forEachMapping(cxEntity, entity -> holder[0] = entity);
		List<IrFinding> found = new ArrayList<>();
		IrPassChain.transformTask(instantiator, (Task) cxEntity, (Actor) holder[0], w -> {
		}, f -> {
			if ("T227".equals(f.code)) {
				found.add(f);
			}
		});
		return found;
	}

	/** Applies {@code fix} to {@code source}, last edit first so earlier positions stay valid. */
	private static String apply(String source, PushWriteOnceFix.Fix fix) {
		List<Integer> lineStarts = new ArrayList<>();
		lineStarts.add(0);
		for (int i = 0; i < source.length(); i++) {
			if (source.charAt(i) == '\n') {
				lineStarts.add(i + 1);
			}
		}
		StringBuilder b = new StringBuilder(source);
		for (int i = fix.edits.size() - 1; i >= 0; i--) {
			PushWriteOnceFix.Edit e = fix.edits.get(i);
			int from = lineStarts.get(e.startLine) + e.startChar;
			int to = lineStarts.get(e.endLine) + e.endChar;
			b.replace(from, to, e.text);
		}
		return b.toString();
	}

	private static String task(String ports, String body) {
		return "package test;\n"
				+ "task W {\n"
				+ ports
				+ "    u5 seen = 0;\n"
				+ "    u8 wait = 0;\n"
				+ "    bool armed = true;\n"
				+ "    void loop() {\n"
				+ body
				+ "    }\n"
				+ "}\n";
	}

	private static final String LOST_WRITE = ""
			+ "        if (ev.available()) {\n"
			+ "            bool e = ev.read();\n"
			+ "            seen++;\n"
			+ "            if (seen == 9) { b.write(true); }\n"
			+ "            if (seen == 17) { b.write(e); }\n"
			+ "        }\n"
			+ "        if (armed) {\n"
			+ "            wait++;\n"
			+ "            if (wait == 5) { b.write(true); armed = false; }\n"
			+ "        }\n";

	@Test
	public void fixRewritesToOneWriteSite_andTheWarningIsGone() throws Exception {
		String source = task("    in push bool ev; out push bool b;\n", LOST_WRITE);
		List<IrFinding> f = findings(source);
		assertEquals(f.toString(), 1, f.size());
		PushWriteOnceFix.Fix fix = f.get(0).fix;
		assertNotNull("no quick fix offered", fix);
		assertTrue(fix.title, fix.title.contains("Write `b` once per pass"));
		assertTrue(fix.title, fix.title.contains("at most one of its 3 writes"));

		String fixed = apply(source, fix);
		assertEquals(task("    in push bool ev; out push bool b;\n", ""
				+ "        bool b_send = false;\n"
				+ "        bool b_value = false;\n"
				+ "        if (ev.available()) {\n"
				+ "            bool e = ev.read();\n"
				+ "            seen++;\n"
				+ "            if (seen == 9) { b_send = true; b_value = true; }\n"
				+ "            if (seen == 17) { b_send = true; b_value = e; }\n"
				+ "        }\n"
				+ "        if (armed) {\n"
				+ "            wait++;\n"
				+ "            if (wait == 5) { b_send = true; b_value = true; armed = false; }\n"
				+ "        }\n"
				+ "        if (b_send) { b.write(b_value); }\n"), fixed);
		assertEquals(List.of(), findings(fixed));
	}

	/** An integer port's value local starts at 0; a name already taken gets a number. */
	@Test
	public void integerPort_andATakenName() throws Exception {
		String source = task("    in push u8 ev; out push u8 y; u8 y_send;\n", ""
				+ "        if (ev.available()) { u8 v = ev.read(); if (v > 3) { y.write(v); } }\n"
				+ "        if (armed) { y.write(1); armed = false; }\n");
		List<IrFinding> f = findings(source);
		assertEquals(f.toString(), 1, f.size());
		assertNotNull(f.get(0).fix);
		String fixed = apply(source, f.get(0).fix);
		assertTrue(fixed, fixed.contains("bool y_send2 = false;\n        u8 y_value = 0;\n"));
		assertTrue(fixed, fixed.contains("if (v > 3) { y_send2 = true; y_value = v; }"));
		assertTrue(fixed, fixed.contains("if (y_send2) { y.write(y_value); }\n    }"));
		assertEquals(List.of(), findings(fixed));
	}

	/** A framed port's write carries `last` too: no fix, the warning stays. */
	@Test
	public void framedPort_isWarnedWithoutAFix() throws Exception {
		List<IrFinding> f = findings(task("    in push u8 ev; out framed u8 y;\n", ""
				+ "        if (ev.available()) { u8 v = ev.read(); if (v > 3) { y.write(v, true); } }\n"
				+ "        if (armed) { y.write(1, false); armed = false; }\n"));
		for (IrFinding one : f) {
			assertNull(one.text, one.fix);
		}
	}
}
