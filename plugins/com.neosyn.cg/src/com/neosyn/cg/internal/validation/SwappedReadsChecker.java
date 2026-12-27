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
import static com.neosyn.cg.CgConstants.DIR_OUT;
import static com.neosyn.cg.CgConstants.TYPE_READS;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.Connect;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.validation.IssueCodes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * Warns when a positional {@code reads()} wires the right port names in the wrong order.
 *
 * <p>A positional {@code reads()} takes the reader's still-unconnected inputs in declaration order,
 * so {@code q.reads(s.b, s.a)} wires s.b to {@code a} and s.a to {@code b}. When the argument port
 * names are exactly the names of the inputs they land on, but in another order, it is almost surely
 * a mistake. The behaviour (positional wiring) is kept: it is a warning.
 */
class SwappedReadsChecker extends Checker {

	/** One argument is never "swapped": two are the least that can be in the wrong order. */
	private static final int MIN_ARGUMENTS_TO_SWAP = 2;

	SwappedReadsChecker(ValidationMessageAcceptor acceptor) {
		super(acceptor);
	}

	/**
	 * Replays, by declared name, what {@code ExplicitConnector} does: a named {@code reads} removes
	 * its port, a positional one takes the next ones (a struct or array port is one declared name, as
	 * it is one argument).
	 */
	void check(Network network) {
		// Per reader (an instance, or the network itself): the input names no connection took yet.
		Map<Object, List<String>> remaining = new HashMap<>();
		for (Connect connect : network.getConnects()) {
			if (!TYPE_READS.equals(connect.getType())) {
				continue;
			}

			Object key = connect.isThis() ? network : connect.getInstance();
			if (key == null) {
				continue;
			}

			List<String> inputs = remaining.get(key);
			if (inputs == null) {
				inputs = declaredPorts(network, connect);
				if (inputs == null) {
					continue;
				}
				remaining.put(key, inputs);
			}

			if (connect.getPort() != null) {
				inputs.remove(connect.getPort());
				continue;
			}
			checkPositional(connect, inputs);
		}
	}

	/** The names of the ports a {@code reads} of this reader fills, or null when the reader is unknown. */
	private static List<String> declaredPorts(Network network, Connect connect) {
		Instantiable reader = connect.isThis() ? network : readerOf(connect.getInstance());
		if (reader == null) {
			return null;
		}

		List<String> names = new ArrayList<>();
		for (Variable port : CgUtil.getPorts(reader.getPortDecls(), connect.isThis() ? DIR_OUT : DIR_IN)) {
			names.add(port.getName());
		}
		return names;
	}

	/** Takes the next inputs for a positional {@code reads} and warns when it permutes their names. */
	private void checkPositional(Connect connect, List<String> inputs) {
		List<String> args = new ArrayList<>();
		List<String> texts = new ArrayList<>();
		boolean resolved = collectArguments(connect, args, texts);
		if (!resolved || args.size() > inputs.size()) {
			// Unresolved arguments are the linker's to report and take no input; too many arguments
			// use up every input that is left.
			int taken = resolved ? args.size() : 0;
			inputs.subList(0, Math.min(taken, inputs.size())).clear();
			return;
		}

		List<String> targets = new ArrayList<>(inputs.subList(0, args.size()));
		inputs.subList(0, args.size()).clear();

		boolean samePortsOtherOrder = args.size() >= MIN_ARGUMENTS_TO_SWAP && !args.equals(targets)
				&& new TreeMap<>(counts(args)).equals(new TreeMap<>(counts(targets)));
		if (samePortsOtherOrder) {
			warnSwapped(connect, args, texts, targets);
		}
	}

	/**
	 * Fills the argument names and their source text; false when one of them did not resolve.
	 */
	private static boolean collectArguments(Connect connect, List<String> args, List<String> texts) {
		for (VarRef ref : connect.getPorts()) {
			if (ref.getVariable() == null || ref.getVariable().eIsProxy()) {
				args.clear();
				return false;
			}
			args.add(ref.getVariable().getName());
			INode node = NodeModelUtils.getNode(ref);
			texts.add(node == null ? ref.getVariable().getName() : NodeModelUtils.getTokenText(node));
		}
		return true;
	}

	private void warnSwapped(Connect connect, List<String> args, List<String> texts, List<String> targets) {
		String readerName = connect.isThis() ? "this" : connect.getInstance().getName();
		StringBuilder wiring = new StringBuilder();
		StringBuilder named = new StringBuilder();
		for (int i = 0; i < args.size(); i++) {
			if (args.get(i).equals(targets.get(i))) {
				continue;
			}
			wiring.append(wiring.length() == 0 ? "" : ", ").append("`").append(texts.get(i)).append("` -> `")
					.append(targets.get(i)).append("`");
			if (named.length() == 0) {
				named.append(readerName).append(".").append(targets.get(i)).append(".reads(").append(texts.get(i))
						.append(");");
			}
		}

		warning("Connectivity: '" + readerName + ".reads' wires by POSITION, and its arguments are the names of"
				+ " the ports they land on in another order: " + wiring + ". If that is meant, connect those"
				+ " ports by name (`" + named + "`) to say so; otherwise give the arguments in the order of '"
				+ readerName + "'s ports: " + String.join(", ", targets) + ".", connect, Literals.CONNECT__PORTS,
				INSIGNIFICANT_INDEX, IssueCodes.WARN_READS_NAMES_SWAPPED);
	}

	private static Instantiable readerOf(Inst inst) {
		if (inst == null) {
			return null;
		}
		return inst.getEntity() != null ? inst.getEntity() : inst.getTask();
	}

	private static Map<String, Integer> counts(List<String> names) {
		Map<String, Integer> map = new HashMap<>();
		for (String name : names) {
			map.merge(name, 1, Integer::sum);
		}
		return map;
	}
}
