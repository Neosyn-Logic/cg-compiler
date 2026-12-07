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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com.google.common.collect.Multimap;
import com.google.inject.Inject;
import com.neosyn.cg.cg.Connect;
import com.neosyn.cg.cg.CgPackage.Literals;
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

/**
 * This class defines an helper class that creates Connections.
 * 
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
	 * @param typeSrc
	 * @param typeTgt
	 * @param source
	 * @param feature
	 * @param index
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
		// A std-library port carries the library's baked DEFAULTS -- a FIFO's din is a 32-bit
		// stream whatever its `width:` -- so comparing against it reported "from u8 to u32" for a
		// FIFO of width 8 and an interface mismatch for a push producer, which is supported (T107).
		// These markers never reached anyone before T256: the network's validation crashed before
		// printing them. Built-in ends keep that behaviour; the HDL back ends resolve their widths.
		if (isBuiltinPort(sourcePort) || isBuiltinPort(targetPort)) {
			return;
		}
		// get port types
		Type srcType = sourcePort.getType();
		Type tgtType = targetPort.getType();

		// check assign
		INode node = NodeModelUtils.getNode(ref);
		String srcName = "'" + NodeModelUtils.getTokenText(node) + "'";
		checkAssign(srcName, srcType, tgtType, connect, Literals.CONNECT__PORTS, index);

		boolean reads = TYPE_READS.equals(connect.getType());
		Port reader = reads ? targetPort : sourcePort;
		Port writer = reads ? sourcePort : targetPort;

		// check ports have the same interface type. One mix is legal (decision 2026-11-09, T256):
		// an `out push` read by a bare `in` reads the LAST VALUE PUSHED -- measured identical on
		// the simulator, iverilog and GHDL (UDP's ProtoTop relies on it). Pushes between two reads
		// are not seen; that is what a bare input means.
		boolean pushIntoBare = writer.getInterface() == InterfaceType.SYNC
				&& reader.getInterface() == InterfaceType.BARE;
		if (sourcePort.getInterface() != targetPort.getInterface() && !pushIntoBare) {
			// Carries an issue code so it can BLOCK. Without one it was demoted to a
			// non-blocking `warning:` and the simulator went on to run the broken graph and
			// report success -- the consumer reading a constant 0 for the whole run (T24).
			addError(new ErrorMarker("Port mismatch: incompatible interface type between "
					+ srcName + " and '" + targetPort.getName() + "'", connect,
					Literals.CONNECT__PORTS, index, IssueCodes.ERR_PORT_INTERFACE_MISMATCH));
		}

		// TRAPS T58: a framed input must be fed by a framed output. From an unframed stream its
		// `last` would be a wire nothing drives -- floating in the HDL. The other way round is
		// fine: the reader simply ignores the boundary. `reads`: the target port is the reader;
		// `writes`: the source is.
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
	 * The port a NAMED connection wires (`dut.x.reads(src.y)`, `this.y.reads(dut.o)`,
	 * `dut.o.writes(...)`), as its IR ports: one for a scalar port, one per leaf for a struct or array
	 * port (T265), or null after reporting why there is none. Redesign #6: the named form says which
	 * port, so a design no longer depends on the ORDER of an entity's ports.
	 */
	private List<Port> namedPorts(Connect connect, ConnectionInfo info) {
		String name = connect.getPort();
		boolean reads = TYPE_READS.equals(connect.getType());
		// reads: an instance's INPUT (the network's OUTPUT for `this`); writes: the other way round
		List<Port> candidates;
		Entity owner;
		if (connect.isThis()) {
			candidates = reads ? dpn.getOutputs() : dpn.getInputs();
			owner = dpn;
		} else {
			Instance instance = info.getInstance();
			if (instance == null) {
				return null; // the instance itself did not resolve: reported by the linker
			}
			candidates = reads ? instance.getEntity().getInputs() : instance.getEntity().getOutputs();
			owner = instance.getEntity();
		}
		String kind = reads ? (connect.isThis() ? "output" : "input") : (connect.isThis() ? "input" : "output");
		if (connect.getPorts().size() != 1) {
			addError(new ErrorMarker("Connectivity: a named connection wires ONE port: write `"
					+ info.getName() + "." + name + "." + connect.getType() + "(x);`, one per port",
					connect, Literals.CONNECT__PORTS, 1, IssueCodes.ERR_CONNECT_PORT));
			return null;
		}
		// T265: a struct/array port is flattened to leaf ports (`d$len`, `w_0`); match and list it by
		// the name it was declared with
		java.util.Map<Port, String> declaredName = new java.util.HashMap<>();
		if (owner != null) {
			for (java.util.Map.Entry<String, List<Port>> e : instantiator.getAggregatePorts(owner).entrySet()) {
				for (Port leaf : e.getValue()) {
					declaredName.put(leaf, e.getKey());
				}
			}
		}
		List<Port> ports = new ArrayList<>();
		java.util.Set<String> names = new java.util.LinkedHashSet<>();
		for (Port p : candidates) {
			String declared = declaredName.getOrDefault(p, p.getName());
			names.add(declared);
			if (name.equals(declared)) {
				ports.add(p);
			}
		}
		if (ports.isEmpty()) {
			addError(new ErrorMarker("Connectivity: '" + info.getName() + "' has no " + kind + " port `"
					+ name + "`; its " + kind + " ports: " + (names.isEmpty() ? "none" : String.join(", ", names)),
					connect, Literals.CONNECT__PORT, -1, IssueCodes.ERR_CONNECT_PORT));
			return null;
		}
		EObject key = connect.isThis() ? dpn : info.getInstance();
		if (reads) {
			for (Port port : ports) {
				if (!portMap.containsEntry(key, port)) {
					addError(new ErrorMarker("Connectivity: " + info.getName() + "." + name
							+ " is already connected: an input reads ONE source", connect, Literals.CONNECT__PORT, -1,
							IssueCodes.ERR_CONNECT_PORT));
					return null;
				}
			}
		}
		return ports;
	}

	/**
	 * Translates the connect statement. By definition, "target" refers to the dpn/instance that
	 * appears on the left of the .reads/writes. "target port" refers to a port that belongs to that
	 * target.
	 * 
	 * @param connect
	 */
	private void makeConnection(Connect connect) {
		ConnectionInfo info = new ConnectionInfo(instantiator, portMap, dpn, connect);

		Iterator<Port> it = info.iterator();
		if (connect.getPort() != null) {
			List<Port> named = namedPorts(connect, info);
			if (named == null) {
				return; // reported
			}
			it = named.iterator();
		}
		List<Port> targetPorts = new ArrayList<>();
		int index = 0;
		int used = 0; // IR target ports consumed: a struct/array argument consumes one per leaf (T265)
		for (VarRef ref : connect.getPorts()) {
			List<Endpoint> fan = fanOutEndpoints(ref); // non-null only for a struct or array port (T265)
			if (fan != null) {
				if (!connectFanOut(connect, info, it, index, fan, targetPorts)) {
					return; // reported
				}
				if (connect.getPort() != null && it.hasNext()) {
					// T265: the named port has more fields than the argument
					addError(new ErrorMarker("Connectivity: `" + info.getName() + "." + connect.getPort()
							+ "` has more fields than `" + ref.getVariable().getName() + "` (" + fan.size()
							+ "): pass a port of the same struct/array type", connect, Literals.CONNECT__PORTS, index,
							IssueCodes.ERR_CONNECT_PORT));
					return;
				}
				used += fan.size();
				index++;
				continue;
			}
			Endpoint sourceEndpoint = helper.getEndpoint(dpn, ref);
			if (used >= info.getNumPorts()) {
				if (TYPE_READS.equals(connect.getType())) {
					String kind = connect.isThis() ? "output" : "input";
					// T259 part 3: a coded, blocking error. The 11 census sites (an inline checker task with no
					// input, reading the DUT's ports directly) were deleted -- byte-identical HDL (cores, 11-11)
					addError(new ErrorMarker("Connectivity: no more ports available, all " + kind
							+ " ports of '" + info.getName() + "' are already connected (a task that reads"
							+ " another instance's ports directly needs no .reads line) -- delete this .reads or"
							+ " give it fewer ports", connect, null, INSIGNIFICANT_INDEX, IssueCodes.ERR_CONNECT_NO_MORE_PORTS));
				} else {
					addError(new ErrorMarker("Connectivity: too many ports given to '"
							+ info.getName() + ".writes', expected at most " + info.getNumPorts()
							+ ", got " + connect.getPorts().size(), connect, null,
							INSIGNIFICANT_INDEX, IssueCodes.ERR_CONNECT_TOO_MANY_PORTS));
				}
				break;
			}

			Port targetPort = it.next();
			used++;
			targetPorts.add(targetPort);
			if (sourceEndpoint != null && connect.getPort() != null && it.hasNext()) {
				// T265: a single port given to a named struct/array port
				addError(new ErrorMarker("Connectivity: `" + info.getName() + "." + connect.getPort()
						+ "` is a struct or array port, but `" + ref.getVariable().getName()
						+ "` is a single port: pass a port of the same struct/array type", connect,
						Literals.CONNECT__PORTS, index, IssueCodes.ERR_CONNECT_PORT));
				return;
			}
			if (sourceEndpoint != null && connect.getPort() == null && targetPort.getName().indexOf('$') >= 0) {
				// T265: a scalar argument at the position of a struct port would fill only its first field
				addError(new ErrorMarker("Connectivity: argument " + (index + 1) + " of '" + info.getName()
						+ ".reads' is a single port, but at that position '" + info.getName() + "' has the struct port `"
						+ targetPort.getName().substring(0, targetPort.getName().indexOf('$'))
						+ "`: pass a struct port of the same type, or connect by name", connect,
						Literals.CONNECT__PORTS, index, IssueCodes.ERR_CONNECT_PORT));
				return;
			}

			Endpoint targetEndpoint;
			if (connect.isThis()) {
				targetEndpoint = new Endpoint(dpn, targetPort);
			} else {
				Instance instance = info.getInstance();
				if (instance == null) {
					continue;
				}
				targetEndpoint = new Endpoint(instance, targetPort);
			}

			if (sourceEndpoint == null) {
				continue;
			}

			// removes sourcePort from portMap
			// this is done for any combination of this/instance and reads/writes
			// for ports other than (instance, input) and (dpn, output) this is a no-op
			if (sourceEndpoint.hasInstance()) {
				portMap.remove(sourceEndpoint.getInstance(), sourceEndpoint.getPort());
			} else {
				portMap.remove(dpn, sourceEndpoint.getPort());
			}

			checkPortAssociation(connect, index, ref, sourceEndpoint.getPort(), targetPort);

			if (TYPE_READS.equals(connect.getType())) {
				dpn.getGraph().add(eINSTANCE.createConnection(sourceEndpoint, targetEndpoint));
			} else {
				dpn.getGraph().add(eINSTANCE.createConnection(targetEndpoint, sourceEndpoint));
			}

			index++;
		}

		// removes target ports accessed by "reads"
		if (TYPE_READS.equals(connect.getType())) {
			EObject key = connect.isThis() ? dpn : info.getInstance();
			for (Port port : targetPorts) {
				portMap.remove(key, port);
			}
		}
	}


	/**
	 * The endpoints a struct- or array-typed port argument stands for, one per IR port it was
	 * flattened into (`d$len`, `d$chk`; `w_0`, `w_1`) in declaration order, or null when {@code ref}
	 * is not such a port. T265: the positional matcher used to look up the AST port by name, found no
	 * IR port `d`, skipped the argument AFTER consuming one target port, and so shifted every later
	 * argument by one field: `q.reads(drv.d, drv.y)` wired drv.y to d$chk and tied d$len and y to 0,
	 * in the simulator and in the generated HDL, with no message on 3.5.2.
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
		List<Port> ports = null;
		java.util.Map<String, Port> fields = instantiator.getStructPortFields(entity, ref);
		if (fields != null && !fields.isEmpty()) {
			ports = new ArrayList<>(fields.values());
		} else {
			List<Port> elements = instantiator.getArrayPortElements(entity, ref);
			if (elements != null && !elements.isEmpty()) {
				ports = elements;
			}
		}
		if (ports == null) {
			return null;
		}
		List<Endpoint> endpoints = new ArrayList<>();
		for (Port port : ports) {
			endpoints.add(inst != null ? new Endpoint(inst, port) : new Endpoint(dpn, port));
		}
		return endpoints;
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
			String leaf = source.getPort().getName().substring(srcName.length()); // `$len`, `_0`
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
						+ "' at that position (`" + targetPort.getName() + "`) is not its field `" + leaf.substring(1)
						+ "`: pass a port of the same struct/array type there, or connect by name", connect,
						Literals.CONNECT__PORTS, index, IssueCodes.ERR_CONNECT_PORT));
				return false;
			}
			targetPorts.add(targetPort);
			Instance instance = info.getInstance();
			if (!connect.isThis() && instance == null) {
				continue;
			}
			Endpoint target = connect.isThis() ? new Endpoint(dpn, targetPort) : new Endpoint(instance, targetPort);
			if (source.hasInstance()) {
				portMap.remove(source.getInstance(), source.getPort());
			} else {
				portMap.remove(dpn, source.getPort());
			}
			checkPortAssociation(connect, index, ref, source.getPort(), targetPort);
			if (TYPE_READS.equals(connect.getType())) {
				dpn.getGraph().add(eINSTANCE.createConnection(source, target));
			} else {
				dpn.getGraph().add(eINSTANCE.createConnection(target, source));
			}
		}
		return true;
	}
}
