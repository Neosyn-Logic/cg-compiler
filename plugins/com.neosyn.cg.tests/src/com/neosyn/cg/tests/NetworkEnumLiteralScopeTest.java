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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.google.inject.Inject;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.VarRef;

/**
 * TRAPS T241: a bare literal of an enum declared in a NETWORK said "cannot be resolved" inside the
 * network's inline task, while `state_t.IDLE`, a task's own enum and a file-scope enum all worked.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class NetworkEnumLiteralScopeTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	/** What every reference spelled {@code name} resolves to. */
	private List<EObject> targets(Module m, String name) {
		EcoreUtil.resolveAll(m);
		List<EObject> out = new ArrayList<>();
		m.eAllContents().forEachRemaining(o -> {
			if (o instanceof VarRef && !((VarRef) o).getObjects().isEmpty()
					&& name.equals(NodeModelUtils.getTokenText(NodeModelUtils.getNode(o)).trim())) {
				out.add(((VarRef) o).getObjects().get(0));
			}
		});
		return out;
	}

	@Test
	public void aNetworkEnumLiteralResolvesBareInItsInlineTask() throws Exception {
		Module m = parseHelper.parse("package p;\nnetwork N {\n  enum state_t { IDLE, RUN }\n"
				+ "  t = new task { bool f; void loop() { state_t s = IDLE; s = RUN; f = s == RUN; } };\n}\n");
		assertNotNull(m);
		EcoreUtil.resolveAll(m);
		assertTrue("T241: " + m.eResource().getErrors(), m.eResource().getErrors().isEmpty());
	}

	@Test
	public void theTasksOwnEnumShadowsTheNetworks() throws Exception {
		Module m = parseHelper.parse("package p;\nnetwork N {\n  enum outer_t { IDLE, RUN }\n"
				+ "  t = new task { enum inner_t { IDLE, GO } bool f; void loop() { inner_t s = IDLE; f = s == GO; } };\n}\n");
		assertNotNull(m);
		EcoreUtil.resolveAll(m);
		assertTrue(m.eResource().getErrors().toString(), m.eResource().getErrors().isEmpty());
		List<EObject> idle = targets(m, "IDLE");
		assertEquals(idle.toString(), 1, idle.size());
		assertEquals("inner_t", ((com.neosyn.cg.cg.Enum) idle.get(0).eContainer()).getName());
	}
}
