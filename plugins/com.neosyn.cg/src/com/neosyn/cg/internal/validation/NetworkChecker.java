/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static com.neosyn.core.IProperties.PROP_TEST;
import static com.neosyn.cg.CgConstants.DIR_IN;
import static com.neosyn.cg.CgConstants.DIR_OUT;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

import com.google.common.base.Objects;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.graph.Edge;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.BuiltinPortTypeResolver;

import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.core.util.SimTargetSelector;

/**
 * This class defines a checker for networks.
 * 
 */

public class NetworkChecker extends Checker {

	private final IInstantiator instantiator;

	public NetworkChecker(ValidationMessageAcceptor acceptor, IInstantiator instantiator) {
		super(acceptor);
		this.instantiator = instantiator;
	}

	/**
	 * Checks the clock domains of the given DPN.
	 * 
	 * @param network
	 *            source network. Used for error reporting.
	 * @param dpn
	 *            DPN
	 */
	private void checkClockDomains(Network network, DPN dpn) {
		JsonArray clocks = dpn.getProperties().getAsJsonArray(PROP_CLOCKS);
		if (clocks.size() < 2) {
			return;
		}

		ClockDomainComputer cdc = new ClockDomainComputer();
		for (Edge edge : dpn.getGraph().getEdges()) {
			Connection connection = (Connection) edge;

			Endpoint source = connection.getSourceEndpoint();
			Endpoint target = connection.getTargetEndpoint();
			if (source.hasInstance() && target.hasInstance()) {
				Instance srcInst = source.getInstance();
				Instance tgtInst = target.getInstance();
				if (cdc.isCombinational(srcInst) || cdc.isCombinational(tgtInst)) {
					continue;
				}
				if (isMultiClockBuiltin(srcInst) || isMultiClockBuiltin(tgtInst)) {
					// TRAPS T256: a std-library element with two clocks (SynchronizerMux, a dual-port
					// RAM) IS the crossing. Its IR names its clocks but not which port runs on which,
					// so the computer put every port on one clock and reported the crossing it makes.
					continue;
				}

				String sourceClock = cdc.getClockDomain(source);
				String srcClkName;
				if (sourceClock == null) {
					srcClkName = "(unknown source)";
				} else {
					srcClkName = "(clock '" + sourceClock + "')";
				}

				String targetClock = cdc.getClockDomain(target);
				String tgtClkName;
				if (targetClock == null) {
					tgtClkName = "(unknown target)";
				} else {
					tgtClkName = "(clock '" + targetClock + "')";
				}

				if (!Objects.equal(sourceClock, targetClock)) {
					error("Clock domain: illegal crossing from '" + srcInst.getName() + "."
							+ source.getPort().getName() + "' " + srcClkName + " to '"
							+ tgtInst.getName() + "." + target.getPort().getName() + "' "
							+ tgtClkName, network, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
							IssueCodes.ERR_CLOCK_DOMAIN_CROSSING);
				}
			}
		}

		checkCombinationalDomains(network, dpn, cdc);
		checkInputDomains(network, dpn, cdc);
	}

	/**
	 * TRAPS T318. The loop above skips every connection that touches a combinational instance, so
	 * clk_a -&gt; combinational -&gt; clk_b compiled with no word while the direct wire is refused. A
	 * combinational instance has no clock of its own: it takes the domain of its inputs' drivers,
	 * transitively through chains of combinational instances. Inputs from two domains are a crossing
	 * inside the combinational block; its output read in another clock is the same illegal crossing as
	 * the direct wire, with the path named.
	 *
	 * <p>READ-ONLY on the design: domains are asked of CLOCKED endpoints only (as the loop above does),
	 * never of a combinational instance -- {@link ClockDomainComputer} caches its answer in the
	 * entity's properties, which the HDL generator walks afterwards. A driver whose clock is not known
	 * here (a network input, a multi-clock std element, an unpaired instance) adds no domain.
	 */
	private void checkCombinationalDomains(Network network, DPN dpn, ClockDomainComputer cdc) {
		Map<Instance, Map<String, String>> memo = new HashMap<>();
		for (Instance instance : dpn.getInstances()) {
			if (!isCombinational(cdc, instance)) {
				continue;
			}
			Map<String, String> domains = combinationalDomains(dpn, cdc, instance, memo, new HashSet<>());
			if (domains.size() >= 2 && !mixedUpstream(dpn, cdc, instance, memo)) {
				StringBuilder sb = new StringBuilder();
				for (Entry<String, String> e : domains.entrySet()) {
					sb.append(sb.length() == 0 ? "" : " and ").append(e.getValue()).append(" (clock '")
							.append(e.getKey()).append("')");
				}
				error("Clock domain: illegal crossing inside combinational instance '" + instance.getName()
						+ "': its inputs come from " + domains.size() + " clocks, " + sb
						+ ". A combinational block has no clock of its own; cross first with a synchronizer "
						+ "(std.lib.SynchronizerMux) or a std.fifo.AsynchronousFIFO.",
						instOrNetwork(network, dpn, instance), Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
						IssueCodes.ERR_CLOCK_DOMAIN_CROSSING);
			}
		}

		for (Edge edge : dpn.getGraph().getEdges()) {
			Connection connection = (Connection) edge;
			Endpoint source = connection.getSourceEndpoint();
			Endpoint target = connection.getTargetEndpoint();
			if (!source.hasInstance() || !target.hasInstance()) {
				continue;
			}
			Instance srcInst = source.getInstance();
			Instance tgtInst = target.getInstance();
			if (!isCombinational(cdc, srcInst) || isCombinational(cdc, tgtInst)) {
				continue;
			}
			Map<String, String> domains = memo.get(srcInst);
			if (domains == null || domains.size() != 1) {
				// unknown (no clocked driver), or mixed -- reported above
				continue;
			}
			String targetClock = clockedDomain(cdc, target);
			Entry<String, String> from = domains.entrySet().iterator().next();
			if (targetClock != null && !targetClock.equals(from.getKey())) {
				String origin = from.getValue();
				int arrow = origin.indexOf(" -> ");
				String first = arrow < 0 ? origin : origin.substring(0, arrow);
				error("Clock domain: illegal crossing from '" + first + "' (clock '" + from.getKey() + "') to '"
						+ endpointName(target) + "' (clock '" + targetClock + "') through combinational logic: "
						+ origin + " -> " + endpointName(target), instOrNetwork(network, dpn, tgtInst),
						Literals.NAMED__NAME, INSIGNIFICANT_INDEX, IssueCodes.ERR_CLOCK_DOMAIN_CROSSING);
			}
		}
	}

	/**
	 * The domains a combinational instance carries: clock -&gt; the path from its first clocked driver
	 * ("prod.v -&gt; pass"). Memoized; a combinational cycle contributes nothing more.
	 */
	private Map<String, String> combinationalDomains(DPN dpn, ClockDomainComputer cdc, Instance instance,
			Map<Instance, Map<String, String>> memo, Set<Instance> onPath) {
		Map<String, String> known = memo.get(instance);
		if (known != null) {
			return known;
		}
		Map<String, String> result = new LinkedHashMap<>();
		if (!onPath.add(instance)) {
			return result;
		}
		for (Connection connection : dpn.getIncoming(instance)) {
			Endpoint source = connection.getSourceEndpoint();
			if (!source.hasInstance()) {
				continue; // a network input: no domain at this level (checkInputDomains)
			}
			Instance srcInst = source.getInstance();
			if (isCombinational(cdc, srcInst)) {
				for (Entry<String, String> e : combinationalDomains(dpn, cdc, srcInst, memo, onPath).entrySet()) {
					result.putIfAbsent(e.getKey(), e.getValue() + " -> " + instance.getName());
				}
			} else {
				String clock = clockedDomain(cdc, source);
				if (clock != null) {
					result.putIfAbsent(clock, endpointName(source) + " -> " + instance.getName());
				}
			}
		}
		onPath.remove(instance);
		memo.put(instance, result);
		return result;
	}

	/** True when a combinational driver of the instance already mixes clocks (reported there). */
	private boolean mixedUpstream(DPN dpn, ClockDomainComputer cdc, Instance instance,
			Map<Instance, Map<String, String>> memo) {
		for (Connection connection : dpn.getIncoming(instance)) {
			Endpoint source = connection.getSourceEndpoint();
			if (source.hasInstance() && isCombinational(cdc, source.getInstance())) {
				Map<String, String> d = memo.get(source.getInstance());
				if (d != null && d.size() >= 2) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * TRAPS T318 (founder call pending). A network input read by instances in two different clocks
	 * (directly or through combinational logic) reaches at least one of them asynchronously. Its code
	 * {@link IssueCodes#ERR_CLOCK_DOMAIN_INPUT_SPLIT} is NOT in {@link BlockingIssueCodes}, so the
	 * error prints as a warning; adding the code there makes it blocking.
	 */
	private void checkInputDomains(Network network, DPN dpn, ClockDomainComputer cdc) {
		for (Variable variable : CgUtil.getPorts(network.getPortDecls(), DIR_IN)) {
			Port port = instantiator.getMapping(dpn, variable);
			if (port == null) {
				continue;
			}
			Map<String, String> readers = new LinkedHashMap<>();
			Set<Instance> visited = new HashSet<>();
			for (Connection connection : dpn.getOutgoing(port)) {
				collectReaders(dpn, cdc, connection.getTargetEndpoint(), "", readers, visited);
			}
			if (readers.size() >= 2) {
				StringBuilder sb = new StringBuilder();
				for (Entry<String, String> e : readers.entrySet()) {
					sb.append(sb.length() == 0 ? "" : " and ").append("clock '").append(e.getKey())
							.append("' (").append(e.getValue()).append(")");
				}
				error("Clock domain: network input '" + variable.getName() + "' is read in " + readers.size()
						+ " clocks, " + sb + ", with no synchronizer: at least one of them samples it "
						+ "asynchronously. Read it in one clock and cross with std.lib.SynchronizerMux or a "
						+ "std.fifo.AsynchronousFIFO.", variable, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
						IssueCodes.ERR_CLOCK_DOMAIN_INPUT_SPLIT);
			}
		}
	}

	/** Clocked readers reached from an input, forward through combinational instances: clock -&gt; path. */
	private void collectReaders(DPN dpn, ClockDomainComputer cdc, Endpoint endpoint, String via,
			Map<String, String> readers, Set<Instance> visited) {
		if (!endpoint.hasInstance()) {
			return;
		}
		Instance instance = endpoint.getInstance();
		if (isCombinational(cdc, instance)) {
			if (!visited.add(instance)) {
				return;
			}
			for (Connection connection : dpn.getOutgoing(instance)) {
				collectReaders(dpn, cdc, connection.getTargetEndpoint(), via + instance.getName() + " -> ",
						readers, visited);
			}
			return;
		}
		String clock = clockedDomain(cdc, endpoint);
		if (clock != null) {
			readers.putIfAbsent(clock, via + endpointName(endpoint));
		}
	}

	/** The clock of a clocked instance's port, or null when it is not known at this level. */
	private static String clockedDomain(ClockDomainComputer cdc, Endpoint endpoint) {
		Instance instance = endpoint.getInstance();
		if (instance == null || instance.getEntity() == null || isMultiClockBuiltin(instance)) {
			// T256: a multi-clock std element IS the crossing; its IR does not say which port is where
			return null;
		}
		return cdc.getClockDomain(endpoint);
	}

	private static boolean isCombinational(ClockDomainComputer cdc, Instance instance) {
		return instance != null && instance.getEntity() != null && cdc.isCombinational(instance);
	}

	/** The source instance statement of the given IR instance, for the error's line; else the network. */
	private EObject instOrNetwork(Network network, DPN dpn, Instance instance) {
		for (Inst inst : network.getInstances()) {
			if (instantiator.getMapping(dpn, inst) == instance) {
				return inst;
			}
		}
		return network;
	}

	/**
	 * Checks the connectivity of the given DPN.
	 * 
	 * @param network
	 *            source network. Used for error reporting.
	 * @param dpn
	 *            DPN
	 */
	private void checkConnectivity(Network network, DPN dpn) {
		for (Variable variable : CgUtil.getPorts(network.getPortDecls(), DIR_OUT)) {
			Port port = instantiator.getMapping(dpn, variable);
			int num;
			if (port != null) {
				num = dpn.getNumIncoming(port);
			} else {
				// T265: a struct/array output has no single IR port, only leaves (`o$len`, `o_0`)
				List<Port> leaves = instantiator.getAggregatePorts(dpn).get(variable.getName());
				if (leaves == null || leaves.isEmpty()) {
					continue;
				}
				num = leastOrMost(leaves, leaf -> dpn.getNumIncoming(leaf));
			}
			if (num == 0) {
				error("Connectivity: unconnected output port '" + variable.getName() + "'", variable,
						Literals.NAMED__NAME, INSIGNIFICANT_INDEX, IssueCodes.ERR_OUTPUT_UNCONNECTED);
			} else if (num > 1) {
				error("Connectivity: output port '" + variable.getName()
						+ "' is connected too many times (expected 1, actual " + num + "): "
						+ num + " instances write it, and the generated HDL would drive one net"
						+ " from all of them. Connect exactly one writer.",
						variable, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
						IssueCodes.ERR_PORT_CONNECTED_TWICE);
			}
		}

		for (Inst inst : network.getInstances()) {
			Instance instance = instantiator.getMapping(dpn, inst);
			Instantiable entity = inst.getEntity();
			if (entity == null) {
				entity = inst.getTask();
			}

			if (instance == null) {
				continue;
			}
			for (Variable variable : CgUtil.getPorts(entity.getPortDecls(), DIR_IN)) {
				Port port = inputPort(instance, variable);
				int num;
				if (port != null) {
					num = dpn.getNumIncoming(instance, port);
				} else {
					// T265: a struct/array input has no single IR port, only leaves (`d$len`, `w_0`); it
					// used to be skipped, so a forgotten struct input was tied to 0 with Success in a design
					List<Port> leaves = instance.getEntity() == null ? null
							: instantiator.getAggregatePorts(instance.getEntity()).get(variable.getName());
					if (leaves == null || leaves.isEmpty()) {
						continue;
					}
					num = leastOrMost(leaves, leaf -> dpn.getNumIncoming(instance, leaf));
				}

				EObject source = inst.getTask() == null ? inst : variable;
				// T265: name the port as declared -- a struct port maps to its first leaf `d$len`
				String portName = variable.getName();

				if (num == 0) {
					// founder 11-11 (T259 part 3): every backend ties it to 0 -- a bug in a design,
					// a deliberate stub in a test harness (all 30 census sites are in tests)
					String what = "Connectivity: input port '" + portName + "' of '" + inst.getName()
							+ "' is not connected; the generated HDL ties it to 0";
					if (isTestNetwork(dpn)) {
						warning(what + ".", source, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
								IssueCodes.WARN_INPUT_UNCONNECTED_IN_TEST);
					} else {
						error(what + ", which in a design is almost always a forgotten wire. Connect it, e.g. `"
								+ inst.getName() + "." + portName + ".reads(src.out);`.", source,
								Literals.NAMED__NAME, INSIGNIFICANT_INDEX, IssueCodes.ERR_INPUT_UNCONNECTED);
					}
				} else if (num > 1) {
					error("Connectivity: input port '" + portName + "' of '" + inst.getName()
							+ "' is connected too many times (expected 1, actual " + num + "): an input"
							+ " reads from exactly one source. Remove all but one of its .reads/.writes.",
							source, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
							IssueCodes.ERR_PORT_CONNECTED_TWICE);
				}
			}
		}
	}

	/**
	 * The connection count of a struct/array port from its leaves: 0 when any leaf is unconnected
	 * (the port is not fully wired), else the largest count (any leaf read twice is too many).
	 */
	private static int leastOrMost(List<Port> leaves, java.util.function.ToIntFunction<Port> count) {
		int max = 0;
		for (Port leaf : leaves) {
			int n = count.applyAsInt(leaf);
			if (n == 0) {
				return 0;
			}
			max = Math.max(max, n);
		}
		return max;
	}

	/**
	 * The IR input port of {@code instance} that the AST port {@code variable} declares.
	 *
	 * <p>A std-library instance ({@code new std.fifo.SynchronousFIFO(...)}) gets its IR from the
	 * classpath, so its AST ports have no mapping and {@code getMapping} returns null; it is found by
	 * name instead. That null used to reach {@code port.getName()}, and the NullPointerException
	 * was swallowed by the validator's dispatcher: the network's type check, its instantiation
	 * errors and every entity after it in the file went unchecked, so `u8 + bool` in an inline
	 * task beside a FIFO built with "Success!" (TRAPS T256).
	 */
	private Port inputPort(Instance instance, Variable variable) {
		Entity irEntity = instance.getEntity();
		if (irEntity == null) {
			return null;
		}
		Port port = instantiator.getMapping(irEntity, variable);
		if (port == null && variable.getName() != null) {
			for (Port candidate : irEntity.getInputs()) {
				if (variable.getName().equals(candidate.getName())) {
					return candidate;
				}
			}
		}
		return port;
	}

	/**
	 * Checks that every connection wires two ports of the same data width. The
	 * DPN is already monomorphized, so a generic-width port (e.g.
	 * {@code out uint<W> o}) carries its concrete per-instance type here. A
	 * mismatch is reported rather than silently zero-extended/truncated by the
	 * bytecode sim and Verilog backend. See .claude/L3_GENERICS_DESIGN.md §3.4.
	 *
	 * @param network
	 *            source network. Used for error reporting.
	 * @param dpn
	 *            DPN
	 */
	/**
	 * TRAPS T316: the severity of a width mismatch at a BUILT-IN end (std.math.Multiply's p read as
	 * int<48>, a 16-bit producer into a width-8 FIFO). Between two plain tasks the same mismatch is the
	 * blocking ERR_PORT_WIDTH_MISMATCH; at a built-in it is, for now, a WARNING -- the founder's call
	 * (blocking like plain tasks, or a warning) is pending. Flip this to {@code true} to make it the
	 * blocking error: nothing else changes (same message, ERR_PORT_WIDTH_MISMATCH is already blocking).
	 */
	static final boolean BUILTIN_WIDTH_MISMATCH_BLOCKING = false;

	private void checkPortWidths(Network network, DPN dpn) {
		for (Edge edge : dpn.getGraph().getEdges()) {
			Connection connection = (Connection) edge;

			Endpoint source = connection.getSourceEndpoint();
			Endpoint target = connection.getTargetEndpoint();
			Port srcPort = source.getPort();
			Port tgtPort = target.getPort();
			if (srcPort == null || tgtPort == null) {
				continue;
			}
			// A std-library instance's IR port carries the library's baked default width (a FIFO's
			// din is 32 bits whatever its `width:`), so a built-in end is measured through
			// BuiltinPortTypeResolver.knownPortWidth: the width the instance's arguments give that port,
			// as the HDL and Fast Sim build it. Comparing the baked type once reported a FIFO of width 8
			// as "8-bit to 32-bit"; skipping built-in ends instead let Multiply's 64-bit p into an
			// int<48> say nothing (TRAPS T316). A width the resolver cannot tell (-1) is not judged.
			boolean srcBuiltin = isBuiltin(source);
			boolean tgtBuiltin = isBuiltin(target);

			int srcWidth;
			int tgtWidth;
			if (srcBuiltin || tgtBuiltin) {
				srcWidth = srcBuiltin ? BuiltinPortTypeResolver.knownPortWidth(source.getInstance(), srcPort)
						: plainWidth(srcPort);
				tgtWidth = tgtBuiltin ? BuiltinPortTypeResolver.knownPortWidth(target.getInstance(), tgtPort)
						: plainWidth(tgtPort);
				if (srcWidth <= 0 || tgtWidth <= 0 || srcWidth == tgtWidth) {
					continue;
				}
				String message = "Connection: width mismatch from '" + endpointName(source) + "' ("
						+ srcWidth + "-bit) to '" + endpointName(target) + "' (" + tgtWidth
						+ "-bit). Connected ports must have the same width" + builtinWidthHint(source, srcBuiltin)
						+ builtinWidthHint(target, tgtBuiltin) + ".";
				EObject where = reportSite(network, dpn, tgtBuiltin ? source : target);
				if (BUILTIN_WIDTH_MISMATCH_BLOCKING) {
					error(message, where, Literals.NAMED__NAME, INSIGNIFICANT_INDEX, IssueCodes.ERR_PORT_WIDTH_MISMATCH);
				} else {
					warning(message, where, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
							IssueCodes.WARN_BUILTIN_PORT_WIDTH_MISMATCH);
				}
				continue;
			}

			Type srcType = srcPort.getType();
			Type tgtType = tgtPort.getType();
			if (srcType == null || tgtType == null) {
				continue;
			}

			srcWidth = TypeUtil.getSize(srcType);
			tgtWidth = TypeUtil.getSize(tgtType);
			if (srcWidth != tgtWidth) {
				error("Connection: width mismatch from '" + endpointName(source) + "' ("
						+ srcWidth + "-bit) to '" + endpointName(target) + "' (" + tgtWidth
						+ "-bit). Connected ports must have the same width.", network,
						Literals.NAMED__NAME, IssueCodes.ERR_PORT_WIDTH_MISMATCH);
			}
		}
	}

	private static int plainWidth(Port port) {
		Type type = port.getType();
		if (type == null) {
			return -1;
		}
		int width = TypeUtil.getSize(type);
		return width > 0 ? width : -1;
	}

	/** Says where a built-in end's width comes from, e.g. " (std.math.Multiply width 32: p is 2 * width)". */
	private static String builtinWidthHint(Endpoint endpoint, boolean builtin) {
		if (!builtin) {
			return "";
		}
		Instance instance = endpoint.getInstance();
		String type = BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
		String simple = BuiltinPortTypeResolver.getSimpleName(type);
		int width = BuiltinPortTypeResolver.getArgumentValue(instance, "width", -1);
		String port = endpoint.getPort().getName();
		StringBuilder hint = new StringBuilder(" (").append(instance.getName()).append(" is ").append(type);
		hint.append(width > 0 ? " with width " + width : " with its default width");
		if ("Multiply".equals(simple) && "p".equals(port)) {
			hint.append(": its p is 2 * width bits");
		}
		return hint.append(")").toString();
	}

	/** The instance declaration of `endpoint` (where the warning is shown), else the network. */
	private EObject reportSite(Network network, DPN dpn, Endpoint endpoint) {
		if (endpoint.hasInstance()) {
			for (Inst inst : network.getInstances()) {
				if (instantiator.getMapping(dpn, inst) == endpoint.getInstance()) {
					return inst;
				}
			}
		}
		return network;
	}

	private static boolean isBuiltin(Endpoint endpoint) {
		return endpoint.hasInstance() && BuiltinPortTypeResolver
				.isBuiltinType(BuiltinPortTypeResolver.getEntityTypeFromInstance(endpoint.getInstance()));
	}

	private static boolean isMultiClockBuiltin(Instance instance) {
		String type = BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
		if (!BuiltinPortTypeResolver.isBuiltinType(type)) {
			return false;
		}
		Entity entity = instance.getEntity();
		if (entity == null) {
			entity = BuiltinPortTypeResolver.loadBuiltinEntity(type);
		}
		if (entity == null || entity.getProperties() == null) {
			return false;
		}
		JsonElement clocks = entity.getProperties().get(PROP_CLOCKS);
		return clocks != null && clocks.isJsonArray() && clocks.getAsJsonArray().size() >= 2;
	}

	private static String endpointName(Endpoint endpoint) {
		if (endpoint.hasInstance()) {
			return endpoint.getInstance().getName() + "." + endpoint.getPort().getName();
		}
		return endpoint.getPort().getName();
	}

	/** A test bench: the network has a `test:` property (the one the simulator and the testbench read). */
	private static boolean isTestNetwork(DPN dpn) {
		return dpn.getProperties() != null && dpn.getProperties().has(PROP_TEST);
	}

	/**
	 * TRAPS T284 (founder 11-19: a warning, positional wiring kept). A positional `reads()` takes the
	 * reader's still-unconnected inputs in declaration order, so `q.reads(s.b, s.a)` wires s.b to `a`
	 * and s.a to `b`. When the argument port names are exactly the names of the inputs they land on,
	 * but in another order, it is almost surely a mistake. Replays, by declared name, what
	 * {@code ExplicitConnector} does: a named `reads` removes its port, a positional one takes the next
	 * ones (a struct or array port is one declared name, as it is one argument).
	 */
	private void checkSwappedReads(Network network) {
		java.util.Map<Object, List<String>> remaining = new java.util.HashMap<>();
		for (com.neosyn.cg.cg.Connect connect : network.getConnects()) {
			if (!com.neosyn.cg.CgConstants.TYPE_READS.equals(connect.getType())) {
				continue;
			}
			Object key = connect.isThis() ? network : connect.getInstance();
			if (key == null) {
				continue;
			}
			List<String> inputs = remaining.get(key);
			if (inputs == null) {
				Instantiable reader = connect.isThis() ? network : readerOf(connect.getInstance());
				if (reader == null) {
					continue;
				}
				inputs = new java.util.ArrayList<>();
				for (Variable port : CgUtil.getPorts(reader.getPortDecls(), connect.isThis() ? DIR_OUT : DIR_IN)) {
					inputs.add(port.getName());
				}
				remaining.put(key, inputs);
			}
			if (connect.getPort() != null) {
				inputs.remove(connect.getPort());
				continue;
			}
			List<String> args = new java.util.ArrayList<>();
			List<String> texts = new java.util.ArrayList<>();
			for (com.neosyn.cg.cg.VarRef ref : connect.getPorts()) {
				if (ref.getVariable() == null || ref.getVariable().eIsProxy()) {
					args = null; // unresolved: the linker reports it
					break;
				}
				args.add(ref.getVariable().getName());
				org.eclipse.xtext.nodemodel.INode node = org.eclipse.xtext.nodemodel.util.NodeModelUtils.getNode(ref);
				texts.add(node == null ? ref.getVariable().getName()
						: org.eclipse.xtext.nodemodel.util.NodeModelUtils.getTokenText(node));
			}
			if (args == null || args.size() > inputs.size()) {
				inputs.subList(0, Math.min(args == null ? 0 : args.size(), inputs.size())).clear();
				continue;
			}
			List<String> targets = new java.util.ArrayList<>(inputs.subList(0, args.size()));
			inputs.subList(0, args.size()).clear();
			if (args.size() < 2 || args.equals(targets)
					|| !new java.util.TreeMap<>(counts(args)).equals(new java.util.TreeMap<>(counts(targets)))) {
				continue;
			}
			String readerName = connect.isThis() ? "this" : connect.getInstance().getName();
			StringBuilder wiring = new StringBuilder();
			StringBuilder named = new StringBuilder();
			for (int i = 0; i < args.size(); i++) {
				if (!args.get(i).equals(targets.get(i))) {
					wiring.append(wiring.length() == 0 ? "" : ", ").append("`").append(texts.get(i)).append("` -> `")
							.append(targets.get(i)).append("`");
					if (named.length() == 0) {
						named.append(readerName).append(".").append(targets.get(i)).append(".reads(").append(texts.get(i))
								.append(");");
					}
				}
			}
			warning("Connectivity: '" + readerName + ".reads' wires by POSITION, and its arguments are the names of"
					+ " the ports they land on in another order: " + wiring + ". If that is meant, connect those"
					+ " ports by name (`" + named + "`) to say so; otherwise give the arguments in the order of '"
					+ readerName + "'s ports: " + String.join(", ", targets) + ".", connect, Literals.CONNECT__PORTS,
					INSIGNIFICANT_INDEX, IssueCodes.WARN_READS_NAMES_SWAPPED);
		}
	}

	private static Instantiable readerOf(Inst inst) {
		if (inst == null) {
			return null;
		}
		return inst.getEntity() != null ? inst.getEntity() : inst.getTask();
	}

	private static java.util.Map<String, Integer> counts(List<String> names) {
		java.util.Map<String, Integer> map = new java.util.HashMap<>();
		for (String name : names) {
			map.merge(name, 1, Integer::sum);
		}
		return map;
	}

	/**
	 * TRAPS T311 (founder 11-28: a blocking error). A network that gets a testbench has its top
	 * module named {@code <network>_tb}, and an inline instance's module is {@code <network>_<instance>}
	 * -- so an inline instance called {@code tb} produced a second module of the testbench's name:
	 * "Success!", then iverilog refused the module instantiating itself and GHDL declared the entity
	 * twice. Compared on the generated entity name, so any instance that lands there is caught.
	 * Same test as the generator's testbench decision (HdlGenerationHandler).
	 */
	private void checkTestbenchName(Network network, DPN dpn) {
		if (!SimTargetSelector.isTestbench(dpn) && !SimTargetSelector.isTestByName(dpn)) {
			return;
		}
		String testbench = dpn.getSimpleName() + "_tb";
		for (Inst inst : network.getInstances()) {
			Instance instance = instantiator.getMapping(dpn, inst);
			Entity entity = instance == null ? null : instance.getEntity();
			if (entity != null && testbench.equals(entity.getSimpleName())) {
				error("Instance name '" + inst.getName() + "' is reserved here: its module would be named '"
						+ testbench + "', the name of the generated testbench of " + dpn.getSimpleName()
						+ ", and the HDL would not elaborate. Rename the instance (e.g. '" + inst.getName()
						+ "0' or 'harness').", inst, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
						IssueCodes.ERR_INSTANCE_NAME_RESERVED);
			}
		}
	}

	public void checkDPN(Network network, DPN dpn) {
		checkTestbenchName(network, dpn);
		checkSwappedReads(network);
		checkConnectivity(network, dpn);
		checkPortWidths(network, dpn);
		checkClockDomains(network, dpn);
	}

}
