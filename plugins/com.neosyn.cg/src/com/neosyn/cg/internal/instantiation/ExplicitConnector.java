/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import static com.neosyn.cg.CgConstants.TYPE_READS;
import static com.neosyn.models.dpn.DpnFactory.eINSTANCE;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.google.common.collect.Multimap;
import com.google.inject.Inject;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.Connect;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.ErrorMarker;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.util.TypePrinter;
import com.neosyn.models.util.BuiltinPortTypeResolver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/**
 * Creates the connections of a network from its {@code connect} statements ({@code dut.reads(a, b)},
 * {@code this.writes(x)}, and the named form {@code dut.p.reads(src.y)}), and reports the statements that do not
 * line up with the ports of the entities they connect.
 */
public class ExplicitConnector {

	private DPN dpn;

	@Inject
	private ConnectorHelper helper;

	@Inject
	private IInstantiator instantiator;

	/**
	 * A map whose keys are Instance or DPN, and whose values are ports that can be written to
	 * (input ports for instance, output ports for DPN).
	 */
	private Multimap<EObject, Port> portMap;

	private void addError(ErrorMarker marker) {
		Network network = (Network) marker.getSource().eContainer();
		network.getErrors().add(marker);
	}

	/**
	 * Checks the assignment from <code>typeSrc</code> to <code>typeTgt</code>.
	 *
	 * @param sourceText
	 *            the source as the user wrote it, for the message
	 * @param typeSrc
	 *            type of the source port
	 * @param typeTgt
	 *            type of the target port
	 * @param source
	 *            the connect statement that gets the error
	 * @param feature
	 *            feature of the statement the error is attached to
	 * @param index
	 *            index of the argument in that feature
	 */
	private void checkAssign(String sourceText, Type typeSrc, Type typeTgt, Connect source,
			EStructuralFeature feature, int index) {
		if (typeSrc == null || typeTgt == null) {
			return;
		}

		if (!EcoreUtil.equals(typeSrc, typeTgt)) {
			addError(new ErrorMarker("Type mismatch: cannot convert " + sourceText + " from "
					+ new TypePrinter().toString(typeSrc) + " to "
					+ new TypePrinter().toString(typeTgt), source, feature, index));
		}
	}

	private void checkPortAssociation(Connect connect, int index, VarRef ref, Port sourcePort,
			Port targetPort) {
		// A std-library port carries the library's baked defaults (a FIFO's din is a 32-bit stream whatever its
		// `width:`), so comparing against it reported "from u8 to u32" for a FIFO of width 8 and an interface
		// mismatch for a push producer, which is supported. The HDL back ends resolve the built-in widths.
		if (isBuiltinPort(sourcePort) || isBuiltinPort(targetPort)) {
			return;
		}

		Type srcType = sourcePort.getType();
		Type tgtType = targetPort.getType();

		INode node = NodeModelUtils.getNode(ref);
		String srcName = "'" + NodeModelUtils.getTokenText(node) + "'";
		checkAssign(srcName, srcType, tgtType, connect, Literals.CONNECT__PORTS, index);

		boolean reads = TYPE_READS.equals(connect.getType());
		Port reader = reads ? targetPort : sourcePort;
		Port writer = reads ? sourcePort : targetPort;

		// Both ports must have the same interface type, with one legal mix: an `out push` read by a bare `in`
		// reads the last value pushed (identical on the simulator, iverilog and GHDL; the UDP stack relies on it).
		// Pushes between two reads are not seen: that is what a bare input means.
		boolean pushIntoBare = writer.getInterface() == InterfaceType.SYNC
				&& reader.getInterface() == InterfaceType.BARE;
		if (sourcePort.getInterface() != targetPort.getInterface() && !pushIntoBare) {
			// The issue code makes the error blocking. Without one it was demoted to a non-blocking warning and
			// the simulator ran the broken graph and reported success, the consumer reading a constant 0.
			addError(new ErrorMarker("Port mismatch: incompatible interface type between "
					+ srcName + " and '" + targetPort.getName() + "'", connect,
					Literals.CONNECT__PORTS, index, IssueCodes.ERR_PORT_INTERFACE_MISMATCH));
		}

		// A framed input must be fed by a framed output: from an unframed stream its `last` would be a wire
		// nothing drives, floating in the HDL. The other way round is fine, the reader ignores the boundary.
		// With `reads` the target port is the reader; with `writes` the source is.
		if (reader.isFramed() && !writer.isFramed()) {
			addError(new ErrorMarker("Port mismatch: '" + reader.getName() + "' is framed but "
					+ (reads ? srcName : "'" + writer.getName() + "'") + " is not: a framed input needs"
					+ " a framed output, which writes the frame boundary (`write(v, last)`)", connect,
					Literals.CONNECT__PORTS, index, IssueCodes.ERR_FRAMED_MISUSE));
		}
	}

	private static boolean isBuiltinPort(Port port) {
		EObject owner = port.eContainer();
		return owner instanceof Entity && BuiltinPortTypeResolver.isBuiltinType(((Entity) owner).getName());
	}

	/**
	 * Makes the connections of the given network's {@code connect} statements.
	 *
	 * @param portMap
	 *            the ports still to be connected, by instance (inputs) or network (outputs); connected ports are
	 *            removed
	 * @param network
	 *            the network in the source
	 * @param dpn
	 *            the IR network that receives the connections
	 */
	public void connect(Multimap<EObject, Port> portMap, Network network, DPN dpn) {
		this.portMap = portMap;
		this.dpn = dpn;

		for (Connect connect : network.getConnects()) {
			makeConnection(connect);
		}

		this.dpn = null;
		this.portMap = null;
	}

	/**
	 * The port a named connection wires ({@code dut.x.reads(src.y)}, {@code this.y.reads(dut.o)},
	 * {@code dut.o.writes(...)}), as its IR ports: one for a scalar port, one per leaf for a struct or array port,
	 * or null after reporting why there is none. The named form says which port, so a design does not depend on
	 * the order of an entity's ports.
	 */
	private List<Port> namedPorts(Connect connect, ConnectionInfo info) {
		String name = connect.getPort();
		boolean reads = TYPE_READS.equals(connect.getType());

		Entity owner;
		if (connect.isThis()) {
			owner = dpn;
		} else {
			Instance instance = info.getInstance();
			if (instance == null) {
				// The instance itself did not resolve: the linker reported it.
				return null;
			}
			owner = instance.getEntity();
		}

		// An instance's input is read, the network's output is read: `reads` wires an input of an instance but an
		// output of `this`, and `writes` the other way round.
		boolean wiresInputs = reads != connect.isThis();
		String kind = wiresInputs ? "input" : "output";
		List<Port> candidates = wiresInputs ? owner.getInputs() : owner.getOutputs();

		if (connect.getPorts().size() != 1) {
			addError(new ErrorMarker("Connectivity: a named connection wires ONE port: write `"
					+ info.getName() + "." + name + "." + connect.getType() + "(x);`, one per port",
					connect, Literals.CONNECT__PORTS, 1, IssueCodes.ERR_CONNECT_PORT));
			return null;
		}

		// A struct or array port is flattened to leaf ports (`d$len`, `w_0`): match and list it by the name it
		// was declared with.
		Map<Port, String> declaredName = declaredNames(owner);
		List<Port> ports = new ArrayList<>();
		Set<String> names = new LinkedHashSet<>();
		for (Port candidate : candidates) {
			String declared = declaredName.getOrDefault(candidate, candidate.getName());
			names.add(declared);
			if (name.equals(declared)) {
				ports.add(candidate);
			}
		}
		if (ports.isEmpty()) {
			addError(new ErrorMarker("Connectivity: '" + info.getName() + "' has no " + kind + " port `"
					+ name + "`; its " + kind + " ports: " + (names.isEmpty() ? "none" : String.join(", ", names)),
					connect, Literals.CONNECT__PORT, -1, IssueCodes.ERR_CONNECT_PORT));
			return null;
		}

		if (reads && isAlreadyConnected(connect, info, ports)) {
			return null;
		}
		return ports;
	}

	/** Maps each leaf port of a struct or array port to the name the port was declared with. */
	private Map<Port, String> declaredNames(Entity owner) {
		Map<Port, String> declaredName = new HashMap<>();
		for (Map.Entry<String, List<Port>> e : instantiator.getAggregatePorts(owner).entrySet()) {
			for (Port leaf : e.getValue()) {
				declaredName.put(leaf, e.getKey());
			}
		}
		return declaredName;
	}

	/** Reports and returns true if one of the ports an input reads from is already taken: it reads ONE source. */
	private boolean isAlreadyConnected(Connect connect, ConnectionInfo info, List<Port> ports) {
		EObject key = connect.isThis() ? dpn : info.getInstance();
		for (Port port : ports) {
			if (!portMap.containsEntry(key, port)) {
				addError(new ErrorMarker("Connectivity: " + info.getName() + "." + connect.getPort()
						+ " is already connected: an input reads ONE source", connect, Literals.CONNECT__PORT, -1,
						IssueCodes.ERR_CONNECT_PORT));
				return true;
			}
		}
		return false;
	}

	/**
	 * Translates the connect statement. By definition, "target" refers to the dpn/instance that
	 * appears on the left of the .reads/writes. "target port" refers to a port that belongs to that
	 * target.
	 *
	 * @param connect
	 *            the statement
	 */
	private void makeConnection(Connect connect) {
		ConnectionInfo info = new ConnectionInfo(instantiator, portMap, dpn, connect);

		Iterator<Port> it = info.iterator();
		if (connect.getPort() != null) {
			List<Port> named = namedPorts(connect, info);
			if (named == null) {
				// Reported by namedPorts.
				return;
			}
			it = named.iterator();
		}

		List<Port> targetPorts = new ArrayList<>();
		int index = 0;
		// IR target ports consumed: a struct or array argument consumes one per leaf.
		int used = 0;
		for (VarRef ref : connect.getPorts()) {
			// Non-null only for a struct or array port.
			List<Endpoint> fan = fanOutEndpoints(ref);
			if (fan != null) {
				if (!connectFanOut(connect, info, it, index, fan, targetPorts)) {
					return;
				}
				if (connect.getPort() != null && it.hasNext()) {
					reportNamedPortHasMoreFields(connect, info, ref, fan, index);
					return;
				}
				used += fan.size();
				index++;
				continue;
			}

			Endpoint sourceEndpoint = helper.getEndpoint(dpn, ref);
			if (used >= info.getNumPorts()) {
				reportNoMorePorts(connect, info);
				break;
			}

			Port targetPort = it.next();
			used++;
			targetPorts.add(targetPort);
			if (sourceEndpoint != null && isScalarArgumentMismatch(connect, info, it, ref, targetPort, index)) {
				return;
			}

			Endpoint targetEndpoint = targetEndpoint(connect, info, targetPort);
			if (targetEndpoint == null || sourceEndpoint == null) {
				continue;
			}

			connectPorts(connect, index, ref, sourceEndpoint, targetEndpoint);
			index++;
		}

		// A port that a `reads` fed is no longer free.
		if (TYPE_READS.equals(connect.getType())) {
			EObject key = connect.isThis() ? dpn : info.getInstance();
			for (Port port : targetPorts) {
				portMap.remove(key, port);
			}
		}
	}

	private void reportNamedPortHasMoreFields(Connect connect, ConnectionInfo info, VarRef ref, List<Endpoint> fan,
			int index) {
		addError(new ErrorMarker("Connectivity: `" + info.getName() + "." + connect.getPort()
				+ "` has more fields than `" + ref.getVariable().getName() + "` (" + fan.size()
				+ "): pass a port of the same struct/array type", connect, Literals.CONNECT__PORTS, index,
				IssueCodes.ERR_CONNECT_PORT));
	}

	/** Reports an argument for which the entity has no port left; a coded, blocking error. */
	private void reportNoMorePorts(Connect connect, ConnectionInfo info) {
		if (TYPE_READS.equals(connect.getType())) {
			String kind = connect.isThis() ? "output" : "input";
			addError(new ErrorMarker("Connectivity: no more ports available, all " + kind
					+ " ports of '" + info.getName() + "' are already connected (a task that reads"
					+ " another instance's ports directly needs no .reads line) -- delete this .reads or"
					+ " give it fewer ports", connect, null, INSIGNIFICANT_INDEX,
					IssueCodes.ERR_CONNECT_NO_MORE_PORTS));
		} else {
			addError(new ErrorMarker("Connectivity: too many ports given to '"
					+ info.getName() + ".writes', expected at most " + info.getNumPorts()
					+ ", got " + connect.getPorts().size(), connect, null,
					INSIGNIFICANT_INDEX, IssueCodes.ERR_CONNECT_TOO_MANY_PORTS));
		}
	}

	/**
	 * Reports and returns true if a single (scalar) argument lands on a struct or array port: it would fill only
	 * the first field.
	 */
	private boolean isScalarArgumentMismatch(Connect connect, ConnectionInfo info, Iterator<Port> it, VarRef ref,
			Port targetPort, int index) {
		if (connect.getPort() != null && it.hasNext()) {
			// A single port given to a named struct or array port.
			addError(new ErrorMarker("Connectivity: `" + info.getName() + "." + connect.getPort()
					+ "` is a struct or array port, but `" + ref.getVariable().getName()
					+ "` is a single port: pass a port of the same struct/array type", connect,
					Literals.CONNECT__PORTS, index, IssueCodes.ERR_CONNECT_PORT));
			return true;
		}

		boolean atStructPort = connect.getPort() == null && targetPort.getName().indexOf('$') >= 0;
		if (atStructPort) {
			addError(new ErrorMarker("Connectivity: argument " + (index + 1) + " of '" + info.getName()
					+ ".reads' is a single port, but at that position '" + info.getName()
					+ "' has the struct port `"
					+ targetPort.getName().substring(0, targetPort.getName().indexOf('$'))
					+ "`: pass a struct port of the same type, or connect by name", connect,
					Literals.CONNECT__PORTS, index, IssueCodes.ERR_CONNECT_PORT));
			return true;
		}
		return false;
	}

	/** Returns the endpoint of a target port, or null when the instance it belongs to did not resolve. */
	private Endpoint targetEndpoint(Connect connect, ConnectionInfo info, Port targetPort) {
		if (connect.isThis()) {
			return new Endpoint(dpn, targetPort);
		}

		Instance instance = info.getInstance();
		if (instance == null) {
			return null;
		}
		return new Endpoint(instance, targetPort);
	}

	/** Checks the two ports against each other, takes the source out of the free ports and adds the connection. */
	private void connectPorts(Connect connect, int index, VarRef ref, Endpoint sourceEndpoint,
			Endpoint targetEndpoint) {
		removeFromPortMap(sourceEndpoint);

		checkPortAssociation(connect, index, ref, sourceEndpoint.getPort(), targetEndpoint.getPort());

		addConnection(connect, sourceEndpoint, targetEndpoint);
	}

	/**
	 * Removes the source port from the free ports. This is done for any combination of this/instance and
	 * reads/writes; for ports other than (instance, input) and (dpn, output) it is a no-op.
	 */
	private void removeFromPortMap(Endpoint source) {
		if (source.hasInstance()) {
			portMap.remove(source.getInstance(), source.getPort());
		} else {
			portMap.remove(dpn, source.getPort());
		}
	}

	/** Adds the connection, from the source to the target for `reads` and the other way round for `writes`. */
	private void addConnection(Connect connect, Endpoint source, Endpoint target) {
		if (TYPE_READS.equals(connect.getType())) {
			dpn.getGraph().add(eINSTANCE.createConnection(source, target));
		} else {
			dpn.getGraph().add(eINSTANCE.createConnection(target, source));
		}
	}

	/**
	 * The endpoints a struct- or array-typed port argument stands for, one per IR port it was flattened into
	 * (`d$len`, `d$chk`; `w_0`, `w_1`) in declaration order, or null when {@code ref} is not such a port.
	 *
	 * <p>Looking the AST port up by name finds no IR port `d`: the argument would be skipped after consuming one
	 * target port, shifting every later argument by one field (`q.reads(drv.d, drv.y)` wired drv.y to d$chk and
	 * tied d$len and y to 0) with no message.
	 */
	private List<Endpoint> fanOutEndpoints(VarRef ref) {
		if (ref.getVariable() == null || ref.getVariable().eIsProxy()) {
			return null;
		}
		Instance inst = helper.getInstance(dpn, ref);
		Entity entity = inst != null ? inst.getEntity() : dpn;
		if (entity == null) {
			return null;
		}

		List<Port> ports = aggregateLeafPorts(entity, ref);
		if (ports.isEmpty()) {
			return null;
		}

		List<Endpoint> endpoints = new ArrayList<>();
		for (Port port : ports) {
			endpoints.add(inst != null ? new Endpoint(inst, port) : new Endpoint(dpn, port));
		}
		return endpoints;
	}

	/** Returns the leaf ports of a struct or array port, or an empty list when {@code ref} is neither. */
	private List<Port> aggregateLeafPorts(Entity entity, VarRef ref) {
		Map<String, Port> fields = instantiator.getStructPortFields(entity, ref);
		if (fields != null && !fields.isEmpty()) {
			return new ArrayList<>(fields.values());
		}

		List<Port> elements = instantiator.getArrayPortElements(entity, ref);
		if (elements != null && !elements.isEmpty()) {
			return elements;
		}
		return Collections.emptyList();
	}

	/**
	 * Connects one struct/array argument to the next {@code fan.size()} target ports, leaf to leaf.
	 * Each target must be the same leaf (`$len`, `_0`) of a port at that position; otherwise the
	 * argument does not line up with the target's ports, and that is an error rather than a guess.
	 * Returns false after reporting.
	 */
	private boolean connectFanOut(Connect connect, ConnectionInfo info, Iterator<Port> it, int index,
			List<Endpoint> fan, List<Port> targetPorts) {
		VarRef ref = connect.getPorts().get(index);
		String srcName = ref.getVariable().getName();
		String what = info.getName() + "." + connect.getType();
		for (Endpoint source : fan) {
			// `$len`, `_0`
			String leaf = source.getPort().getName().substring(srcName.length());
			if (!it.hasNext()) {
				addError(new ErrorMarker("Connectivity: argument " + (index + 1) + " of '" + what + "' is `"
						+ srcName + "`, a port of " + fan.size() + " fields, but '" + info.getName()
						+ "' has no port left for its field `" + leaf.substring(1) + "`", connect,
						Literals.CONNECT__PORTS, index, IssueCodes.ERR_CONNECT_NO_MORE_PORTS));
				return false;
			}

			Port targetPort = it.next();
			if (!targetPort.getName().endsWith(leaf) || targetPort.getName().length() == leaf.length()) {
				addError(new ErrorMarker("Connectivity: argument " + (index + 1) + " of '" + what + "' is `"
						+ srcName + "`, a port of " + fan.size() + " fields, but the port of '" + info.getName()
						+ "' at that position (`" + targetPort.getName() + "`) is not its field `"
						+ leaf.substring(1)
						+ "`: pass a port of the same struct/array type there, or connect by name", connect,
						Literals.CONNECT__PORTS, index, IssueCodes.ERR_CONNECT_PORT));
				return false;
			}
			targetPorts.add(targetPort);

			Endpoint target = targetEndpoint(connect, info, targetPort);
			if (target == null) {
				continue;
			}
			removeFromPortMap(source);
			checkPortAssociation(connect, index, ref, source.getPort(), targetPort);
			addConnection(connect, source, target);
		}
		return true;
	}
}
