/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.CgConstants.DIR_IN;
import static com.neosyn.cg.internal.validation.NetworkEndpoints.endpointName;
import static com.neosyn.cg.internal.validation.NetworkEndpoints.instOrNetwork;
import static com.neosyn.cg.internal.validation.NetworkEndpoints.isMultiClockBuiltin;
import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.google.common.base.Objects;
import com.google.gson.JsonArray;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.graph.Edge;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * The clock-domain rules of a network: a connection may not cross clocks, neither directly, nor
 * through combinational instances, nor by a network input read in two clocks.
 */
class ClockDomainChecks extends Checker {

	/** A network with fewer clocks than this has nothing to cross. */
	private static final int MIN_CLOCKS_FOR_CROSSING = 2;

	private final IInstantiator instantiator;

	ClockDomainChecks(ValidationMessageAcceptor acceptor, IInstantiator instantiator) {
		super(acceptor);
		this.instantiator = instantiator;
	}

	/**
	 * Checks the clock domains of the given DPN.
	 *
	 * @param network source network, used for error reporting
	 * @param dpn the instantiated network
	 */
	void check(Network network, DPN dpn) {
		JsonArray clocks = dpn.getProperties().getAsJsonArray(PROP_CLOCKS);
		if (clocks.size() < MIN_CLOCKS_FOR_CROSSING) {
			return;
		}

		ClockDomainComputer cdc = new ClockDomainComputer();
		for (Edge edge : dpn.getGraph().getEdges()) {
			checkDirectConnection(network, cdc, (Connection) edge);
		}

		checkCombinationalDomains(network, dpn, cdc);
		checkInputDomains(network, dpn, cdc);
	}

	/** A connection between two clocked instances must stay in one clock domain. */
	private void checkDirectConnection(Network network, ClockDomainComputer cdc, Connection connection) {
		Endpoint source = connection.getSourceEndpoint();
		Endpoint target = connection.getTargetEndpoint();
		if (!source.hasInstance() || !target.hasInstance()) {
			return;
		}

		// A combinational instance has no clock of its own; checkCombinationalDomains judges those.
		Instance srcInst = source.getInstance();
		Instance tgtInst = target.getInstance();
		if (cdc.isCombinational(srcInst) || cdc.isCombinational(tgtInst)) {
			return;
		}

		// A std-library element with two clocks (SynchronizerMux, a dual-port RAM) IS the crossing. Its
		// IR names its clocks but not which port runs on which, so the computer puts every port on one
		// clock and would report the crossing it makes.
		if (isMultiClockBuiltin(srcInst) || isMultiClockBuiltin(tgtInst)) {
			return;
		}

		String sourceClock = cdc.getClockDomain(source);
		String targetClock = cdc.getClockDomain(target);
		if (!Objects.equal(sourceClock, targetClock)) {
			error("Clock domain: illegal crossing from '" + srcInst.getName() + "." + source.getPort().getName()
					+ "' " + clockLabel(sourceClock, "source") + " to '" + tgtInst.getName() + "."
					+ target.getPort().getName() + "' " + clockLabel(targetClock, "target"), network,
					Literals.NAMED__NAME, INSIGNIFICANT_INDEX, IssueCodes.ERR_CLOCK_DOMAIN_CROSSING);
		}
	}

	private static String clockLabel(String clock, String role) {
		return clock == null ? "(unknown " + role + ")" : "(clock '" + clock + "')";
	}

	/**
	 * Checks the paths through combinational instances. The direct check skips every connection that
	 * touches one, so clk_a -&gt; combinational -&gt; clk_b would compile with no word while the direct
	 * wire is refused. A combinational instance takes the domain of its inputs' drivers, transitively
	 * through chains of combinational instances. Inputs from two domains are a crossing inside the
	 * combinational block; its output read in another clock is the same illegal crossing as the direct
	 * wire, with the path named.
	 *
	 * <p>READ-ONLY on the design: domains are asked of CLOCKED endpoints only, never of a combinational
	 * instance, because {@link ClockDomainComputer} caches its answer in the entity's properties, which
	 * the HDL generator walks afterwards. A driver whose clock is not known here (a network input, a
	 * multi-clock std element, an unpaired instance) adds no domain.
	 */
	private void checkCombinationalDomains(Network network, DPN dpn, ClockDomainComputer cdc) {
		Map<Instance, Map<String, String>> memo = new HashMap<>();
		checkMixedInputs(network, dpn, cdc, memo);
		checkOutputsIntoOtherClocks(network, dpn, cdc, memo);
	}

	/** A combinational instance whose inputs come from two or more clocks. */
	private void checkMixedInputs(Network network, DPN dpn, ClockDomainComputer cdc,
			Map<Instance, Map<String, String>> memo) {
		for (Instance instance : dpn.getInstances()) {
			if (!isCombinational(cdc, instance)) {
				continue;
			}

			Map<String, String> domains = combinationalDomains(dpn, cdc, instance, memo, new HashSet<>());
			boolean mixesClocks = domains.size() >= MIN_CLOCKS_FOR_CROSSING;
			if (mixesClocks && !mixedUpstream(dpn, cdc, instance, memo)) {
				error("Clock domain: illegal crossing inside combinational instance '" + instance.getName()
						+ "': its inputs come from " + domains.size() + " clocks, " + describeDomains(domains)
						+ ". A combinational block has no clock of its own; cross first with a synchronizer "
						+ "(std.lib.SynchronizerMux) or a std.fifo.AsynchronousFIFO.",
						instOrNetwork(instantiator, network, dpn, instance), Literals.NAMED__NAME,
						INSIGNIFICANT_INDEX, IssueCodes.ERR_CLOCK_DOMAIN_CROSSING);
			}
		}
	}

	/** "path (clock 'a') and path (clock 'b')", in the order the domains were found. */
	private static String describeDomains(Map<String, String> domains) {
		StringBuilder text = new StringBuilder();
		for (Entry<String, String> domain : domains.entrySet()) {
			text.append(text.length() == 0 ? "" : " and ").append(domain.getValue()).append(" (clock '")
					.append(domain.getKey()).append("')");
		}
		return text.toString();
	}

	/** A combinational instance that carries one clock into a clocked instance running on another. */
	private void checkOutputsIntoOtherClocks(Network network, DPN dpn, ClockDomainComputer cdc,
			Map<Instance, Map<String, String>> memo) {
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

			// Unknown (no clocked driver) or mixed: the mixed case is reported by checkMixedInputs.
			Map<String, String> domains = memo.get(srcInst);
			if (domains == null || domains.size() != 1) {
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
						+ origin + " -> " + endpointName(target),
						instOrNetwork(instantiator, network, dpn, tgtInst), Literals.NAMED__NAME,
						INSIGNIFICANT_INDEX, IssueCodes.ERR_CLOCK_DOMAIN_CROSSING);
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
				Map<String, String> domains = memo.get(source.getInstance());
				if (domains != null && domains.size() >= MIN_CLOCKS_FOR_CROSSING) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * A network input read by instances in two different clocks (directly or through combinational
	 * logic) reaches at least one of them asynchronously. Its code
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

			if (readers.size() >= MIN_CLOCKS_FOR_CROSSING) {
				error("Clock domain: network input '" + variable.getName() + "' is read in " + readers.size()
						+ " clocks, " + describeReaders(readers) + ", with no synchronizer: at least one of them "
						+ "samples it asynchronously. Read it in one clock and cross with std.lib.SynchronizerMux "
						+ "or a std.fifo.AsynchronousFIFO.", variable, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
						IssueCodes.ERR_CLOCK_DOMAIN_INPUT_SPLIT);
			}
		}
	}

	/** "clock 'a' (path) and clock 'b' (path)". */
	private static String describeReaders(Map<String, String> readers) {
		StringBuilder text = new StringBuilder();
		for (Entry<String, String> reader : readers.entrySet()) {
			text.append(text.length() == 0 ? "" : " and ").append("clock '").append(reader.getKey()).append("' (")
					.append(reader.getValue()).append(")");
		}
		return text.toString();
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
			// A multi-clock std element IS the crossing; its IR does not say which port is where.
			return null;
		}
		return cdc.getClockDomain(endpoint);
	}

	private static boolean isCombinational(ClockDomainComputer cdc, Instance instance) {
		return instance != null && instance.getEntity() != null && cdc.isCombinational(instance);
	}
}
