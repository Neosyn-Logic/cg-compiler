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

import com.google.inject.Inject;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.ide.server.FsmGraphExtractor;
import com.neosyn.cg.ide.server.GraphData.InstanceData;
import com.neosyn.cg.ide.server.GraphData;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Network View, source path: the graph read straight from a network's AST has one box per instance laid
 * out left to right, the network's own ports, and the ports of each inline task.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class GraphFromNetworkTest {

	@Inject
	private ParseHelper<Module> parseHelper;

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

	@Test
	public void instancesAreBoxesLeftToRight() throws Exception {
		GraphData graph = graphOfTop();

		List<String> names = new ArrayList<>();
		List<Integer> columns = new ArrayList<>();
		for (InstanceData i : graph.getInstances()) {
			names.add(i.getName());
			columns.add(i.getX());
			assertEquals(100, i.getY());
		}
		assertEquals("[w, r, sub, comb]", names.toString());
		assertEquals("[150, 300, 450, 600]", columns.toString());
	}

	@Test
	public void entitiesAndInlineTaskPortsAreNamed() throws Exception {
		GraphData graph = graphOfTop();

		assertEquals("[a, b]", portNames(graph, true));
		assertEquals("[c, d]", portNames(graph, false));
		InstanceData w = graph.getInstances().get(0);
		assertEquals("anonymous task", w.getEntityName());
		assertEquals(1, w.getInputs().size());
		assertEquals("x", w.getInputs().get(0).getName());
		assertEquals("y", w.getOutputs().get(0).getName());
		assertEquals("Sub", graph.getInstances().get(2).getEntityName());
	}

	@Test
	public void connectionsCountIsStable() throws Exception {
		assertEquals(3, graphOfTop().getConnections().size());
	}

	private static String portNames(GraphData graph, boolean inputs) {
		List<String> names = new ArrayList<>();
		for (GraphData.PortData p : inputs ? graph.getInputPorts() : graph.getOutputPorts()) {
			names.add(p.getName());
		}
		return names.toString();
	}

	private GraphData graphOfTop() throws Exception {
		Module module = parseHelper.parse(SOURCE);
		assertNotNull(module);
		for (CgEntity e : module.getEntities()) {
			if (e instanceof Network && "Top".equals(((Network) e).getName())) {
				GraphData graph = new GraphData();
				FsmGraphExtractor.extractGraphFromNetwork((Network) e, graph);
				return graph;
			}
		}
		throw new AssertionError("no Top");
	}
}
