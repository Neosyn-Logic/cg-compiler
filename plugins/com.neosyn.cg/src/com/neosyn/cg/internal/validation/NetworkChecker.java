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
import static com.neosyn.cg.internal.validation.NetworkEndpoints.endpointName;
import static com.neosyn.cg.internal.validation.NetworkEndpoints.instOrNetwork;
import static com.neosyn.cg.internal.validation.NetworkEndpoints.isBuiltin;
import static com.neosyn.cg.internal.validation.NetworkEndpoints.positionalHint;
import static com.neosyn.core.IProperties.PROP_TEST;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.core.util.SimTargetSelector;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.graph.Edge;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.BuiltinPortTypeResolver;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * Checks of an instantiated network: connectivity, port widths, reserved instance names, and the rate
 * of push inputs. The clock-domain rules are in {@link ClockDomainChecks} and the {@code reads()}
 * order in {@link SwappedReadsChecker}.
 */
public class NetworkChecker extends Checker {

	/**
	 * The severity of a width mismatch at a BUILT-IN end (std.math.Multiply's p read as int&lt;48&gt;, a
	 * 16-bit producer into a width-8 FIFO). Between two plain tasks the same mismatch is the blocking
	 * ERR_PORT_WIDTH_MISMATCH; at a built-in it is, for now, a warning. Set to {@code true} to make it
	 * the blocking error: nothing else changes (same message, ERR_PORT_WIDTH_MISMATCH is already
	 * blocking).
	 */
	static final boolean BUILTIN_WIDTH_MISMATCH_BLOCKING = false;

	/** An output or input connected more often than this is wired from several sources. */
	private static final int MAX_CONNECTIONS_PER_PORT = 1;

	private final IInstantiator instantiator;

	private final ClockDomainChecks clockDomains;

	private final SwappedReadsChecker swappedReads;

	/** Creates a checker that reports to {@code acceptor} and maps AST ports to IR ports with {@code instantiator}. */
	public NetworkChecker(ValidationMessageAcceptor acceptor, IInstantiator instantiator) {
		super(acceptor);
		this.instantiator = instantiator;
		this.clockDomains = new ClockDomainChecks(acceptor, instantiator);
		this.swappedReads = new SwappedReadsChecker(acceptor);
	}

	/** Runs every network check on the given network and its instantiated DPN. */
	public void checkDPN(Network network, DPN dpn) {
		checkPushIntoSlowBuiltin(network, dpn);
		checkTestbenchName(network, dpn);
		swappedReads.check(network);
		checkConnectivity(network, dpn);
		checkPortWidths(network, dpn);
		clockDomains.check(network, dpn);
	}

	/**
	 * Checks the connectivity of the given DPN.
	 *
	 * @param network source network, used for error reporting
	 * @param dpn the instantiated network
	 */
	private void checkConnectivity(Network network, DPN dpn) {
		checkOutputConnectivity(network, dpn);

		for (Inst inst : network.getInstances()) {
			Instance instance = instantiator.getMapping(dpn, inst);
			if (instance != null) {
				checkInputConnectivity(dpn, inst, instance);
			}
		}
	}

	/** Every output of the network is driven by exactly one writer. */
	private void checkOutputConnectivity(Network network, DPN dpn) {
		for (Variable variable : CgUtil.getPorts(network.getPortDecls(), DIR_OUT)) {
			Port port = instantiator.getMapping(dpn, variable);
			int num;
			if (port != null) {
				num = dpn.getNumIncoming(port);
			} else {
				// A struct or array output has no single IR port, only leaves (`o$len`, `o_0`).
				List<Port> leaves = instantiator.getAggregatePorts(dpn).get(variable.getName());
				if (leaves == null || leaves.isEmpty()) {
					continue;
				}
				num = leastOrMost(leaves, leaf -> dpn.getNumIncoming(leaf));
			}

			if (num == 0) {
				error("Connectivity: unconnected output port '" + variable.getName() + "'", variable,
						Literals.NAMED__NAME, INSIGNIFICANT_INDEX, IssueCodes.ERR_OUTPUT_UNCONNECTED);
			} else if (num > MAX_CONNECTIONS_PER_PORT) {
				error("Connectivity: output port '" + variable.getName()
						+ "' is connected too many times (expected 1, actual " + num + "): "
						+ num + " instances write it, and the generated HDL would drive one net"
						+ " from all of them. Connect exactly one writer.",
						variable, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
						IssueCodes.ERR_PORT_CONNECTED_TWICE);
			}
		}
	}

	/** Every input of an instance is read from exactly one source. */
	private void checkInputConnectivity(DPN dpn, Inst inst, Instance instance) {
		Instantiable entity = inst.getEntity();
		if (entity == null) {
			entity = inst.getTask();
		}

		for (Variable variable : CgUtil.getPorts(entity.getPortDecls(), DIR_IN)) {
			int num = countIncoming(dpn, instance, variable);
			if (num < 0) {
				continue; // no IR port and no leaves: nothing to count
			}

			// The diagnostic lands on the instance, or on the port declaration of an inline task.
			EObject source = inst.getTask() == null ? inst : variable;
			// The port is named as declared: a struct port maps to its first leaf `d$len`.
			String portName = variable.getName();

			if (num == 0) {
				reportUnconnectedInput(dpn, inst, source, portName);
			} else if (num > MAX_CONNECTIONS_PER_PORT) {
				error("Connectivity: input port '" + portName + "' of '" + inst.getName()
						+ "' is connected too many times (expected 1, actual " + num + "): an input"
						+ " reads from exactly one source. Remove all but one of its .reads/.writes.",
						source, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
						IssueCodes.ERR_PORT_CONNECTED_TWICE);
			}
		}
	}

	/** Connections into one input of an instance; -1 when the input has neither an IR port nor leaves. */
	private int countIncoming(DPN dpn, Instance instance, Variable variable) {
		Port port = inputPort(instance, variable);
		if (port != null) {
			return dpn.getNumIncoming(instance, port);
		}

		// A struct or array input has no single IR port, only leaves (`d$len`, `w_0`): skipping it let
		// a forgotten struct input be tied to 0 in a design that reported success.
		List<Port> leaves = instance.getEntity() == null ? null
				: instantiator.getAggregatePorts(instance.getEntity()).get(variable.getName());
		if (leaves == null || leaves.isEmpty()) {
			return -1;
		}
		return leastOrMost(leaves, leaf -> dpn.getNumIncoming(instance, leaf));
	}

	/**
	 * Every backend ties an unconnected input to 0: a bug in a design, a deliberate stub in a test
	 * harness (all the sites found in the shipped designs are in tests).
	 */
	private void reportUnconnectedInput(DPN dpn, Inst inst, EObject source, String portName) {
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
	}

	/**
	 * The connection count of a struct/array port from its leaves: 0 when any leaf is unconnected
	 * (the port is not fully wired), else the largest count (any leaf read twice is too many).
	 */
	private static int leastOrMost(List<Port> leaves, ToIntFunction<Port> count) {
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
	 * name instead. A null reaching {@code port.getName()} threw a NullPointerException that the
	 * validator's dispatcher swallowed: the network's type check, its instantiation errors and every
	 * entity after it in the file went unchecked, so `u8 + bool` in an inline task beside a FIFO
	 * built with "Success!".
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
	 * Checks that every connection wires two ports of the same data width. The DPN is already
	 * monomorphized, so a generic-width port (e.g. {@code out uint<W> o}) carries its concrete
	 * per-instance type here. A mismatch is reported rather than silently zero-extended or truncated by
	 * the bytecode sim and the Verilog backend.
	 *
	 * @param network source network, used for error reporting
	 * @param dpn the instantiated network
	 */
	private void checkPortWidths(Network network, DPN dpn) {
		for (Edge edge : dpn.getGraph().getEdges()) {
			Connection connection = (Connection) edge;
			Endpoint source = connection.getSourceEndpoint();
			Endpoint target = connection.getTargetEndpoint();
			if (source.getPort() == null || target.getPort() == null) {
				continue;
			}

			if (isBuiltin(source) || isBuiltin(target)) {
				checkBuiltinWidth(network, dpn, source, target);
			} else {
				checkPlainWidth(network, source, target);
			}
		}
	}

	/**
	 * A std-library instance's IR port carries the library's baked default width (a FIFO's din is 32
	 * bits whatever its {@code width:}), so a built-in end is measured through
	 * {@link BuiltinPortTypeResolver#knownPortWidth}: the width the instance's arguments give that port,
	 * as the HDL and Fast Sim build it. Comparing the baked type reported a FIFO of width 8 as "8-bit to
	 * 32-bit"; skipping built-in ends let Multiply's 64-bit p into an int&lt;48&gt; say nothing. A width
	 * the resolver cannot tell (-1) is not judged.
	 */
	private void checkBuiltinWidth(Network network, DPN dpn, Endpoint source, Endpoint target) {
		boolean srcBuiltin = isBuiltin(source);
		boolean tgtBuiltin = isBuiltin(target);
		int srcWidth = srcBuiltin ? BuiltinPortTypeResolver.knownPortWidth(source.getInstance(), source.getPort())
				: plainWidth(source.getPort());
		int tgtWidth = tgtBuiltin ? BuiltinPortTypeResolver.knownPortWidth(target.getInstance(), target.getPort())
				: plainWidth(target.getPort());
		if (srcWidth <= 0 || tgtWidth <= 0 || srcWidth == tgtWidth) {
			return;
		}

		String message = "Connection: width mismatch from '" + endpointName(source) + "' (" + srcWidth
				+ "-bit) to '" + endpointName(target) + "' (" + tgtWidth
				+ "-bit). Connected ports must have the same width" + builtinWidthHint(source, srcBuiltin)
				+ builtinWidthHint(target, tgtBuiltin) + ".";
		EObject where = reportSite(network, dpn, tgtBuiltin ? source : target);
		if (BUILTIN_WIDTH_MISMATCH_BLOCKING) {
			error(message, where, Literals.NAMED__NAME, INSIGNIFICANT_INDEX, IssueCodes.ERR_PORT_WIDTH_MISMATCH);
		} else {
			warning(message, where, Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
					IssueCodes.WARN_BUILTIN_PORT_WIDTH_MISMATCH);
		}
	}

	/** Two plain tasks: the widths of the declared types must be equal. */
	private void checkPlainWidth(Network network, Endpoint source, Endpoint target) {
		Type srcType = source.getPort().getType();
		Type tgtType = target.getPort().getType();
		if (srcType == null || tgtType == null) {
			return;
		}

		int srcWidth = TypeUtil.getSize(srcType);
		int tgtWidth = TypeUtil.getSize(tgtType);
		if (srcWidth != tgtWidth) {
			error("Connection: width mismatch from '" + endpointName(source) + "' ("
					+ srcWidth + "-bit) to '" + endpointName(target) + "' (" + tgtWidth
					+ "-bit). Connected ports must have the same width." + positionalHint(network, source, target)
					+ positionalHint(network, target, source), network,
					Literals.NAMED__NAME, IssueCodes.ERR_PORT_WIDTH_MISMATCH);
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
			return instOrNetwork(instantiator, network, dpn, endpoint.getInstance());
		}
		return network;
	}

	/** A test bench: the network has a `test:` property (the one the simulator and the testbench read). */
	private static boolean isTestNetwork(DPN dpn) {
		return dpn.getProperties() != null && dpn.getProperties().has(PROP_TEST);
	}

	/**
	 * A network that gets a testbench has its top module named {@code <network>_tb}, and an inline
	 * instance's module is {@code <network>_<instance>}, so an inline instance called {@code tb}
	 * produced a second module of the testbench's name: the compile said "Success!", then iverilog
	 * refused the module instantiating itself and GHDL declared the entity twice. Compared on the
	 * generated entity name, so any instance that lands there is caught. Same test as the generator's
	 * testbench decision (HdlGenerationHandler).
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

	/**
	 * Warns about a push input that reaches std.math.Multiply or Divide. They take a pair only every 3
	 * clocks (Divide up to width + 6) and have no input FIFO. A {@code push} network input has no ready:
	 * its sender never waits, so a pair sent while the built-in is busy is lost, silently, in iverilog
	 * and GHDL. Warned when the input reaches such a built-in directly or through one task (the usual
	 * feeder). Fix: declare the input {@code in stream} so the built-in's back-pressure reaches the
	 * sender, or put a FIFO in front.
	 */
	private void checkPushIntoSlowBuiltin(Network network, DPN dpn) {
		Set<String> done = new HashSet<>();
		for (Edge edge : dpn.getGraph().getEdges()) {
			Endpoint target = ((Connection) edge).getTargetEndpoint();
			Endpoint source = ((Connection) edge).getSourceEndpoint();
			if (!target.hasInstance() || !isSlowBuiltin(target.getInstance())) {
				continue;
			}

			Instance builtin = target.getInstance();
			for (Port push : networkInputsFeeding(dpn, source)) {
				boolean isPush = push != null && push.getInterface() == InterfaceType.SYNC;
				if (isPush && done.add(builtin.getName() + "/" + push.getName())) {
					reportPushIntoSlowBuiltin(network, dpn, builtin, push);
				}
			}
		}
	}

	/** The network inputs that reach the endpoint directly, or through the one task that feeds it. */
	private static List<Port> networkInputsFeeding(DPN dpn, Endpoint source) {
		List<Port> inputs = new ArrayList<>();
		if (!source.hasInstance()) {
			inputs.add(source.getPort());
		} else if (!isBuiltin(source)) {
			for (Connection in : dpn.getIncoming(source.getInstance())) {
				Endpoint origin = in.getSourceEndpoint();
				if (!origin.hasInstance()) {
					inputs.add(origin.getPort());
				}
			}
		}
		return inputs;
	}

	private void reportPushIntoSlowBuiltin(Network network, DPN dpn, Instance builtin, Port push) {
		String type = BuiltinPortTypeResolver
				.getSimpleName(BuiltinPortTypeResolver.getEntityTypeFromInstance(builtin));
		warning("Rate: push input '" + push.getName() + "' reaches std.math." + type + " '"
				+ builtin.getName() + "', which takes one pair only every few clocks and has no input"
				+ " FIFO. A push input has no ready, so a pair sent while it is busy is lost (in the"
				+ " HDL and in Fast Sim). Declare the input `in stream` so the back-pressure reaches"
				+ " the sender, or put a std.fifo.SynchronousFIFO in front.",
				instOrNetwork(instantiator, network, dpn, builtin), Literals.NAMED__NAME, INSIGNIFICANT_INDEX,
				IssueCodes.WARN_PUSH_INTO_SLOW_BUILTIN);
	}

	private static boolean isSlowBuiltin(Instance instance) {
		String type = BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
		if (!BuiltinPortTypeResolver.isBuiltinType(type)) {
			return false;
		}
		String simple = BuiltinPortTypeResolver.getSimpleName(type);
		return "Multiply".equals(simple) || "Divide".equals(simple);
	}
}
