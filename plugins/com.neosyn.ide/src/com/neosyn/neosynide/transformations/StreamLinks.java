/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neosyn.core.util.CoreUtil;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.neosynide.internal.generators.BuiltinEntityHelper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Shared graph walking and property bookkeeping for {@link StreamLinkMarker}: what sits at the end of
 * a link, how a link is followed through sub-networks, and how a port name is recorded on an actor.
 */
final class StreamLinks {

	/** Bound on nested network boundaries followed for one link (guards a malformed cyclic graph). */
	static final int MAX_DEPTH = 64;

	/**
	 * Built-ins whose HDL is a HELD endpoint on both sides: they present a value and hold it until it
	 * is taken, and accept a value only on valid && ready. A task reading their result must keep the
	 * held handshake, otherwise a reader that pauses between reads loses every other result on both
	 * back ends. AsynchronousFIFO is not listed: its Verilog does not build yet.
	 */
	private static final Set<String> HELD_BUILTINS = Set.of("std.fifo.SynchronousFIFO",
			"std.math.Divide", "std.math.Multiply");

	/** What sits at one end of a stream link, as far as the handshake is concerned. */
	enum Kind {
		/** A plain generated task: holds its output until taken, and can be marked. */
		TASK,
		/** A built-in whose HDL holds its output until taken; never marked itself. */
		HELD_BUILTIN,
		/** Anything else -- another built-in, an external entity, or an unresolved one. */
		NON_HELD
	}

	private StreamLinks() {
	}

	/** A plain generated task: a resolved Actor with no implementation property (see kindOf). */
	static boolean isTask(Entity entity) {
		return entity instanceof Actor && !entity.eIsProxy() && CoreUtil.getImplementation(entity) == null;
	}

	/** True when both ends of a link are instances (not the enclosing network's own ports). */
	static boolean bothOnInstances(Endpoint source, Endpoint target) {
		return source != null && target != null && source.hasInstance() && target.hasInstance();
	}

	/** Names of the entities that some network among {@code entities} instantiates. */
	static Set<String> instantiatedNames(Iterable<? extends Entity> entities) {
		Set<String> instantiated = new HashSet<>();
		for (Entity entity : entities) {
			if (entity instanceof DPN) {
				addChildNames((DPN) entity, instantiated);
			}
		}
		return instantiated;
	}

	private static void addChildNames(DPN network, Set<String> names) {
		for (Instance instance : network.getInstances()) {
			Entity child = instance.getEntity();
			if (child != null && child.getName() != null) {
				names.add(child.getName());
			}
		}
	}

	/** The real port behind a built-in's proxy port, or the port itself. */
	static Port resolved(Port port) {
		Port real = BuiltinEntityHelper.resolveBuiltinPort(port);
		return real != null ? real : port;
	}

	static Kind kindOf(Endpoint endpoint) {
		Instance instance = endpoint.getInstance();
		// A plain task is checked FIRST: BuiltinEntityHelper.getEntityType falls back to the entity's
		// own name, so it is non-null for every task too and cannot tell a task from a built-in.
		if (isTask(instance.getEntity())) {
			return Kind.TASK;
		}
		// Otherwise a built-in -- identified by its `entityType` property (a proxy entity) or its
		// resolved name -- or an external entity.
		String type = BuiltinEntityHelper.getEntityType(instance);
		if (type != null && HELD_BUILTINS.contains(type)) {
			return Kind.HELD_BUILTIN;
		}
		return Kind.NON_HELD;
	}

	/**
	 * Follows a stream output down through sub-networks to the leaf instance that drives it, or
	 * returns {@code null} when the driver is not a leaf inside the hierarchy (e.g. a sub-network
	 * output wired straight to one of its own inputs).
	 */
	static Endpoint resolveProducer(Endpoint endpoint) {
		Endpoint current = endpoint;
		for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
			if (!current.hasInstance()) {
				return null;
			}
			Entity entity = current.getInstance().getEntity();
			if (!(entity instanceof DPN)) {
				return current;
			}
			if (current.getPort().eContainer() != entity) {
				return null;
			}
			current = ((DPN) entity).getIncoming(current.getPort());
		}
		return null;
	}

	/**
	 * Follows a stream input down through sub-networks to the leaf instance(s) that consume it.
	 * Returns empty when some path does not end at a leaf inside the hierarchy.
	 */
	static Optional<List<Endpoint>> resolveConsumers(Endpoint endpoint, int depth) {
		if (endpoint == null || !endpoint.hasInstance() || depth >= MAX_DEPTH) {
			return Optional.empty();
		}
		Entity entity = endpoint.getInstance().getEntity();
		List<Endpoint> leaves = new ArrayList<>();
		if (!(entity instanceof DPN)) {
			leaves.add(endpoint);
			return Optional.of(leaves);
		}
		if (endpoint.getPort().eContainer() != entity) {
			return Optional.empty();
		}
		for (Endpoint inner : targetsOf((DPN) entity, endpoint.getPort())) {
			Optional<List<Endpoint>> found = resolveConsumers(inner, depth + 1);
			if (found.isEmpty()) {
				return Optional.empty();
			}
			leaves.addAll(found.get());
		}
		return Optional.of(leaves);
	}

	/** The target endpoints of the connections leaving {@code port} inside {@code network}. */
	static List<Endpoint> targetsOf(DPN network, Port port) {
		return network.getOutgoing(port).stream().map(Connection::getTargetEndpoint).toList();
	}

	/** Records {@code portName} under {@code key} in the actor's properties, once. */
	static void addPortName(Entity actor, String key, String portName) {
		if (actor == null || portName == null) {
			return;
		}
		JsonObject properties = actor.getProperties();
		if (properties == null) {
			properties = new JsonObject();
			actor.setProperties(properties);
		}
		JsonArray names = properties.getAsJsonArray(key);
		if (names == null) {
			names = new JsonArray();
			properties.add(key, names);
		}
		if (!containsName(names, portName)) {
			names.add(new JsonPrimitive(portName));
		}
	}

	/** True when {@code portName} is recorded under {@code key} in the actor's properties. */
	static boolean isRecorded(Entity actor, String key, String portName) {
		if (actor == null || portName == null) {
			return false;
		}
		JsonObject properties = actor.getProperties();
		if (properties == null) {
			return false;
		}
		JsonArray names = properties.getAsJsonArray(key);
		return names != null && containsName(names, portName);
	}

	private static boolean containsName(JsonArray names, String portName) {
		for (JsonElement element : names) {
			if (portName.equals(element.getAsString())) {
				return true;
			}
		}
		return false;
	}
}
