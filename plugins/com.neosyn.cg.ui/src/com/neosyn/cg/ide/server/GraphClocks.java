/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;

/**
 * Clock domains for the Network View (decision 12-02: colour instances by clock, mark the crossings).
 *
 * <p>READ-ONLY on purpose. {@code ClockDomainComputer} (the CDC check in {@code NetworkChecker}) caches
 * its result in the entity properties; the view must not leave anything behind in a DPN that the HDL
 * generator walks afterwards, so this recomputes from the same inputs without writing:
 * <ul>
 * <li>the instance's {@code clocks} object (entity clock -&gt; network clock), as
 * {@code InstancePropertiesChecker} left it after pairing;</li>
 * <li>the entity's {@code clocks} array (empty = combinational) and, for a multi-clock std element,
 * its {@code domains} property (clock -&gt; ports, or port -&gt; clock once the checker converted it);</li>
 * <li>for a sub-network, the clocks of the inner instances its ports are wired to (through
 * combinational instances), as {@code ClockDomainComputer.caseDPN} does.</li>
 * </ul>
 */
public final class GraphClocks {

	private static final String PROP_CLOCKS = "clocks";
	private static final String PROP_DOMAINS = "domains";
	private static final int MAX_DEPTH = 8;

	/** Entity clock, then its ports -- as declared in the model's Fifo.cg / Mem.cg / Lib.cg. */
	private static final Map<String, String[][]> BUILTIN_DOMAINS = new LinkedHashMap<>();
	static {
		String[][] syncFF = { { "din_clock", "din" }, { "dout_clock", "dout" } };
		BUILTIN_DOMAINS.put("AsynchronousFIFO", new String[][] { { "din_clock", "din", "din_rdy" },
				{ "dout_clock", "readFifo", "dout", "readFifo_rdy" } });
		BUILTIN_DOMAINS.put("DualPortRAM", new String[][] { { "clock_a", "address_a", "data_a", "q_a" },
				{ "clock_b", "address_b", "data_b", "q_b" } });
		BUILTIN_DOMAINS.put("PseudoDualPortRAM",
				new String[][] { { "rd_clock", "rd_address", "q" }, { "wr_clock", "wr_address", "data" } });
		BUILTIN_DOMAINS.put("SynchronizerFF", syncFF);
		BUILTIN_DOMAINS.put("SynchronizerMux", syncFF);
	}

	private GraphClocks() {
	}

	/** The clocks a network declares, in order. */
	public static List<String> networkClocks(Entity entity) {
		List<String> result = new ArrayList<>();
		JsonArray clocks = clocksOf(entity);
		if (clocks != null) {
			for (JsonElement c : clocks) {
				if (c != null && c.isJsonPrimitive()) {
					result.add(c.getAsString());
				}
			}
		}
		return result;
	}

	/** True when the entity declares no clock (type: "combinational"). */
	public static boolean isCombinational(Entity entity) {
		JsonArray clocks = clocksOf(entity);
		return clocks != null && clocks.size() == 0;
	}

	/**
	 * The network clocks an instance runs on, distinct, in the entity's clock order. Empty for a
	 * combinational instance or when the pairing is unknown (an error elsewhere).
	 */
	public static List<String> instanceClocks(Instance instance) {
		Set<String> result = new LinkedHashSet<>();
		JsonObject map = instanceClockMap(instance);
		if (map != null) {
			for (Entry<String, JsonElement> e : map.entrySet()) {
				if (e.getValue() != null && e.getValue().isJsonPrimitive()) {
					result.add(e.getValue().getAsString());
				}
			}
		}
		return new ArrayList<>(result);
	}

	/**
	 * Port -&gt; network clock for every port of the instance whose clock is known. A one-clock
	 * instance has all its ports on that clock; a multi-clock one only the ports its entity's
	 * domains (or, for a sub-network, its inner wiring) place.
	 */
	public static Map<String, String> instancePortClocks(Instance instance) {
		Map<String, String> result = new LinkedHashMap<>();
		Entity entity = instance.getEntity();
		JsonObject map = instanceClockMap(instance);
		if (entity == null || map == null) {
			return result;
		}
		for (Entry<String, String> e : entityPortClocks(entity, 0).entrySet()) {
			JsonElement netClock = map.get(e.getValue());
			if (netClock != null && netClock.isJsonPrimitive()) {
				result.put(e.getKey(), netClock.getAsString());
			}
		}
		return result;
	}

	/** Port -&gt; ENTITY clock name, for the ports whose clock the entity fixes. */
	static Map<String, String> entityPortClocks(Entity entity, int depth) {
		Map<String, String> result = new LinkedHashMap<>();
		JsonArray clocks = clocksOf(entity);
		if (clocks == null || clocks.size() == 0) {
			return result;
		}

		if (entity instanceof DPN) {
			if (clocks.size() == 1) {
				allPorts(entity, clocks.get(0).getAsString(), result);
			} else if (depth < MAX_DEPTH) {
				subNetworkPortClocks((DPN) entity, depth, result);
			}
			return result;
		}

		JsonElement domains = entity.getProperties() == null ? null : entity.getProperties().get(PROP_DOMAINS);
		if (domains != null && domains.isJsonObject()) {
			for (Entry<String, JsonElement> e : domains.getAsJsonObject().entrySet()) {
				JsonElement v = e.getValue();
				if (v.isJsonArray()) { // declared form: clock -> [ports]
					for (JsonElement port : v.getAsJsonArray()) {
						result.put(port.getAsString(), e.getKey());
					}
				} else if (v.isJsonPrimitive()) { // converted by ClockDomainComputer: port -> clock
					result.put(e.getKey(), v.getAsString());
				}
			}
			return result;
		}

		// a std element loaded from builtin IR names its clocks but carries no domains.
		// The model files (Fifo.cg, Mem.cg, Lib.cg) say which port runs on which; mirror them here.
		if (clocks.size() >= 2) {
			String[][] known = BUILTIN_DOMAINS.get(simpleName(entity));
			if (known != null) {
				for (String[] row : known) {
					for (int i = 1; i < row.length; i++) {
						result.put(row[i], row[0]);
					}
				}
			}
			return result;
		}

		// A task runs on its first clock (ClockDomainComputer.createPortMap).
		allPorts(entity, clocks.get(0).getAsString(), result);
		return result;
	}

	private static void allPorts(Entity entity, String clock, Map<String, String> result) {
		for (Port p : entity.getInputs()) {
			result.put(p.getName(), clock);
		}
		for (Port p : entity.getOutputs()) {
			result.put(p.getName(), clock);
		}
	}

	/** A sub-network port takes the clock of the clocked inner ports it is wired to, if they agree. */
	private static void subNetworkPortClocks(DPN dpn, int depth, Map<String, String> result) {
		for (Port port : dpn.getInputs()) {
			Set<String> clocks = new HashSet<>();
			for (Connection c : dpn.getOutgoing(port)) {
				collect(dpn, c.getTargetEndpoint(), true, depth, clocks, new HashSet<>());
			}
			if (clocks.size() == 1) {
				result.put(port.getName(), clocks.iterator().next());
			}
		}
		for (Port port : dpn.getOutputs()) {
			Endpoint incoming = dpn.getIncoming(port);
			if (incoming == null) {
				continue;
			}
			Set<String> clocks = new HashSet<>();
			collect(dpn, incoming, false, depth, clocks, new HashSet<>());
			if (clocks.size() == 1) {
				result.put(port.getName(), clocks.iterator().next());
			}
		}
	}

	/**
	 * Adds the (inner network's) clock of the endpoint; through a combinational instance, keeps
	 * walking in the same direction.
	 */
	private static void collect(DPN dpn, Endpoint endpoint, boolean forward, int depth, Set<String> clocks,
			Set<Instance> visited) {
		Deque<Endpoint> todo = new ArrayDeque<>();
		todo.add(endpoint);
		while (!todo.isEmpty()) {
			Endpoint ep = todo.poll();
			if (ep == null || !ep.hasInstance()) {
				continue;
			}
			Instance inst = ep.getInstance();
			Entity entity = inst.getEntity();
			if (entity == null) {
				continue;
			}
			if (isCombinational(entity)) {
				if (visited.add(inst)) {
					List<Connection> next = forward ? dpn.getOutgoing(inst) : dpn.getIncoming(inst);
					for (Connection c : next) {
						todo.add(forward ? c.getTargetEndpoint() : c.getSourceEndpoint());
					}
				}
				continue;
			}
			String entityClock = entityPortClocks(entity, depth + 1).get(ep.getPort().getName());
			JsonObject map = instanceClockMap(inst);
			JsonElement netClock = entityClock == null || map == null ? null : map.get(entityClock);
			if (netClock != null && netClock.isJsonPrimitive()) {
				clocks.add(netClock.getAsString());
			}
		}
	}

	private static String simpleName(Entity entity) {
		String name = entity.getName();
		if (name == null || !name.startsWith("std.")) {
			return ""; // only the std library's own elements, never a user entity of the same name
		}
		int dot = name.lastIndexOf('.');
		return dot < 0 ? name : name.substring(dot + 1);
	}

	private static JsonObject instanceClockMap(Instance instance) {
		JsonObject props = instance.getProperties();
		JsonElement clocks = props == null ? null : props.get(PROP_CLOCKS);
		return clocks != null && clocks.isJsonObject() ? clocks.getAsJsonObject() : null;
	}

	private static JsonArray clocksOf(Entity entity) {
		if (entity == null || entity.getProperties() == null) {
			return null;
		}
		JsonElement clocks = entity.getProperties().get(PROP_CLOCKS);
		return clocks != null && clocks.isJsonArray() ? clocks.getAsJsonArray() : null;
	}
}
