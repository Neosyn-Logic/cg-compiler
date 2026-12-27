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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.ide.server.FsmGraphExtractor;
import com.neosyn.cg.ide.server.GraphData;
import com.neosyn.cg.ide.server.GraphData.InstanceData;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Network View clock domains: neosyn/getGraph names each instance's clocks and, where
 * known, the clock of each port -- and leaves the DPN exactly as it found it (the HDL generator walks the
 * same DPN afterwards, so the view must not write anything into it).
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class GraphClocksTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private IInstantiator instantiator;

	private static final String SOURCE = "package t;\n"
			+ "network Top {\n"
			+ "  properties { clocks: [\"k1\", \"k2\"] }\n"
			+ "  in push u8 a; in push u8 b; out push u8 c; out push u8 d;\n"
			+ "  w = new task {\n"
			+ "    properties { clock: \"k1\" }\n"
			+ "    in push u8 x; out push u8 y;\n"
			+ "    void loop() { y.write(x.read()); }\n"
			+ "  };\n"
			+ "  r = new task {\n"
			+ "    properties { clock: \"k2\" }\n"
			+ "    in push u8 x; out push u8 y;\n"
			+ "    void loop() { y.write(x.read()); }\n"
			+ "  };\n"
			+ "  sub = new Sub({ clocks: [\"k2\", \"k1\"] });\n"
			+ "  comb = new Comb();\n"
			+ "  w.reads(a);\n"
			+ "  sub.reads(w.y, b);\n"
			+ "  r.reads(sub.p);\n"
			+ "  comb.reads(sub.q);\n"
			+ "  r.writes(c);\n"
			+ "  comb.writes(d);\n"
			+ "}\n"
			+ "network Sub {\n"
			+ "  properties { clocks: [\"ca\", \"cb\"] }\n"
			+ "  in push u8 y; in push u8 b; out push u8 p; out push u8 q;\n"
			+ "  ta = new task {\n"
			+ "    properties { clock: \"ca\" }\n"
			+ "    in push u8 y; out push u8 p;\n"
			+ "    void loop() { p.write(y.read()); }\n"
			+ "  };\n"
			+ "  tb = new task {\n"
			+ "    properties { clock: \"cb\" }\n"
			+ "    in push u8 b; out push u8 q;\n"
			+ "    void loop() { q.write(b.read()); }\n"
			+ "  };\n"
			+ "  ta.reads(y); ta.writes(p);\n"
			+ "  tb.reads(b); tb.writes(q);\n"
			+ "}\n"
			+ "task Comb {\n"
			+ "  properties { type: \"combinational\" }\n"
			+ "  in push u8 q; out push u8 d;\n"
			+ "  void loop() { d.write(q.read()); }\n"
			+ "}\n";

	private DPN top(Module module) {
		DPN[] holder = { null };
		for (CgEntity e : module.getEntities()) {
			if (e instanceof Network && "Top".equals(((Network) e).getName())) {
				instantiator.forEachMapping(e, entity -> {
					if (entity instanceof DPN) {
						holder[0] = (DPN) entity;
					}
				});
			}
		}
		return holder[0];
	}

	private static InstanceData find(GraphData g, String name) {
		for (InstanceData i : g.getInstances()) {
			if (name.equals(i.getName())) {
				return i;
			}
		}
		throw new AssertionError("no instance " + name);
	}

	/** Every property object of the DPN, its instances and their entities, as text. */
	private static List<String> snapshot(DPN dpn) {
		List<String> s = new ArrayList<>();
		s.add(String.valueOf(dpn.getProperties()));
		for (Instance i : dpn.getInstances()) {
			s.add(i.getName() + " " + i.getProperties());
			Entity e = i.getEntity();
			s.add(e == null ? "null" : e.getName() + " " + e.getProperties());
		}
		return s;
	}

	private GraphData graph() throws Exception {
		Module module = parseHelper.parse(SOURCE);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		instantiator.update(module);
		DPN dpn = top(module);
		assertNotNull("Top compiles to a DPN", dpn);
		List<String> before = snapshot(dpn);
		GraphData g = new GraphData();
		FsmGraphExtractor.extractGraphFromDpn(dpn, null, g);
		assertEquals("the view writes nothing into the DPN the HDL generator walks", before, snapshot(dpn));
		return g;
	}

	@Test
	public void networkAndTaskClocks() throws Exception {
		GraphData g = graph();
		assertEquals(Arrays.asList("k1", "k2"), g.getClocks());
		assertEquals(Collections.singletonList("k1"), find(g, "w").getClocks());
		assertEquals(Collections.singletonList("k2"), find(g, "r").getClocks());
		assertEquals("k1", find(g, "w").getPortClocks().get("y"));
		assertFalse(find(g, "w").isCombinational());
	}

	@Test
	public void subNetworkPortsTakeTheirInnerClockThroughTheAssociation() throws Exception {
		InstanceData sub = find(graph(), "sub");
		// Sub's ca -> k2, cb -> k1: y and p run on ca (k2), b and q on cb (k1).
		assertEquals(Arrays.asList("k2", "k1"), sub.getClocks());
		assertEquals("k2", sub.getPortClocks().get("y"));
		assertEquals("k2", sub.getPortClocks().get("p"));
		assertEquals("k1", sub.getPortClocks().get("b"));
		assertEquals("k1", sub.getPortClocks().get("q"));
	}

	/** The T294 shape: an 8-bit dual-clock FIFO. Its builtin IR declares din/dout at a placeholder 32. */
	private static final String FIFO_SOURCE = "package t;\n"
			+ "network Top {\n"
			+ "  properties { clocks: [\"wclk\", \"rclk\"] }\n"
			+ "  src = new task {\n"
			+ "    properties { clock: \"wclk\" }\n"
			+ "    out stream u8 v; u8 n = 0;\n"
			+ "    void loop() { v.write(n); n++; }\n"
			+ "  };\n"
			+ "  fifo = new std.fifo.AsynchronousFIFO({ clocks: [\"wclk\", \"rclk\"], size: 4, width: 8 });\n"
			+ "  sink = new task {\n"
			+ "    properties { clock: \"rclk\" }\n"
			+ "    in stream u8 d; u8 x;\n"
			+ "    void loop() { x = d.read(); }\n"
			+ "  };\n"
			+ "  fifo.reads(src.v);\n"
			+ "  sink.reads(fifo.dout);\n"
			+ "}\n";

	@Test
	public void stdElementPortsCarryTheInstanceWidth() throws Exception {
		Module module = parseHelper.parse(FIFO_SOURCE);
		assertNotNull(module);
		instantiator.update(module);
		DPN dpn = top(module);
		assertNotNull("Top compiles to a DPN", dpn);
		List<String> before = snapshot(dpn);
		GraphData g = new GraphData();
		FsmGraphExtractor.extractGraphFromDpn(dpn, null, g);
		assertEquals("the view writes nothing into the DPN", before, snapshot(dpn));

		boolean seen = false;
		for (GraphData.ConnectionData c : g.getConnections()) {
			if ("fifo".equals(c.getSourceInstance()) && "dout".equals(c.getSourcePort())) {
				assertEquals("fifo.dout -> sink.d is labelled with the FIFO's width: 8, not the IR's 32", 8,
						c.getWidth());
				seen = true;
			}
		}
		assertTrue("the fifo.dout edge is in the graph", seen);
		InstanceData fifo = find(g, "fifo");
		for (GraphData.PortData p : fifo.getOutputs()) {
			if ("dout".equals(p.getName())) {
				assertEquals(8, p.getWidth());
			}
		}
	}

	@Test
	public void combinationalHasNoClock() throws Exception {
		InstanceData comb = find(graph(), "comb");
		assertTrue(comb.isCombinational());
		assertTrue(comb.getClocks().isEmpty());
		assertTrue(comb.getPortClocks().isEmpty());
	}
}
