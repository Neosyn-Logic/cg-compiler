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

import com.google.gson.JsonElement;
import com.neosyn.cg.cg.Connect;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.BuiltinPortTypeResolver;
import java.util.List;
import org.eclipse.emf.ecore.EObject;

/** Questions about the endpoints and instances of a network that several network checks ask. */
final class NetworkEndpoints {

	private NetworkEndpoints() {
	}

	/** The endpoint as the user reads it: {@code instance.port}, or the bare port of the network. */
	static String endpointName(Endpoint endpoint) {
		if (endpoint.hasInstance()) {
			return endpoint.getInstance().getName() + "." + endpoint.getPort().getName();
		}
		return endpoint.getPort().getName();
	}

	/** True when the endpoint belongs to an instance of a standard-library (built-in) entity. */
	static boolean isBuiltin(Endpoint endpoint) {
		return endpoint.hasInstance() && BuiltinPortTypeResolver
				.isBuiltinType(BuiltinPortTypeResolver.getEntityTypeFromInstance(endpoint.getInstance()));
	}

	/** True for a built-in with two or more clocks: it IS the crossing, so no crossing is reported on it. */
	static boolean isMultiClockBuiltin(Instance instance) {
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

	/** The source instance statement of the given IR instance, for the diagnostic's line; else the network. */
	static EObject instOrNetwork(IInstantiator instantiator, Network network, DPN dpn, Instance instance) {
		for (Inst inst : network.getInstances()) {
			if (instantiator.getMapping(dpn, inst) == instance) {
				return inst;
			}
		}
		return network;
	}

	/**
	 * When {@code end} is an instance port that a positional statement ({@code dut.writes(y)}, no port name)
	 * bound by declaration order among several ports of its direction, says so and names the port that fits
	 * {@code other} (a width match) as the fix. Empty when the binding was named or the choice was unique.
	 */
	static String positionalHint(Network network, Endpoint end, Endpoint other) {
		if (!end.hasInstance() || end.getInstance().getEntity() == null) {
			return "";
		}
		boolean isOutput = end.getInstance().getEntity().getOutputs().contains(end.getPort());
		String verb = isOutput ? "writes" : "reads";
		String name = end.getInstance().getName();
		List<Port> ports = isOutput ? end.getInstance().getEntity().getOutputs()
				: end.getInstance().getEntity().getInputs();
		if (ports.size() < 2 || !isPositional(network, name, verb)) {
			return "";
		}
		String fix = portOfWidth(ports, TypeUtil.getSize(other.getPort().getType()));
		return " `" + name + "." + verb + "(...)` binds by declaration order to '" + endpointName(end)
				+ "'; name the port: `" + name + "." + fix + "." + verb + "(" + endpointName(other) + ")`.";
	}

	/** True when the network has a {@code name.verb(...)} statement with no port name. */
	private static boolean isPositional(Network network, String name, String verb) {
		for (Connect connect : network.getConnects()) {
			if (connect.getPort() == null && connect.getInstance() != null
					&& name.equals(connect.getInstance().getName()) && verb.equals(connect.getType())) {
				return true;
			}
		}
		return false;
	}

	/** The name of the first port of the given width, else a {@code <port>} placeholder. */
	private static String portOfWidth(List<Port> ports, int width) {
		for (Port port : ports) {
			if (port.getType() != null && TypeUtil.getSize(port.getType()) == width) {
				return port.getName();
			}
		}
		return "<port>";
	}
}
