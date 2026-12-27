/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.core.util.DebugLogger;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import java.util.List;

/**
 * Resolves port references that point at another instance of the same network: a port of a sibling inline task
 * ({@code processor.input_val}) or of a built-in entity instance ({@code line1.q.read()}).
 *
 * <p>Both kinds are written as a reference with two objects, {@code [instance, port]}, and neither is known to the
 * ordinary variable-to-port mapping of the entity being compiled.
 */
class InlinePortLookup {

	/** A reference to a port of another instance has two objects: the instance, then the port. */
	private static final int INSTANCE_PORT_OBJECTS = 2;

	private final IInstantiator instantiator;

	private final InstantiatorData data;

	InlinePortLookup(IInstantiator instantiator, InstantiatorData data) {
		this.instantiator = instantiator;
		this.data = data;
	}

	/** Returns whether the reference has the shape {@code [instance, port]} that the lookups below handle. */
	static boolean isInstancePortReference(VarRef ref) {
		return ref.getObjects().size() >= INSTANCE_PORT_OBJECTS;
	}

	/**
	 * Looks up a port from another inline task within the same network, for references like
	 * {@code processor.input_val} where {@code processor} is an inline task.
	 *
	 * @param entity the entity being compiled (e.g. the tester task)
	 * @param ref the reference whose objects are {@code [instance, port]}
	 * @return the IR port, or null if this is not a cross-task port reference
	 */
	Port getCrossTaskPort(Entity entity, VarRef ref) {
		List<Named> objects = ref.getObjects();
		if (objects.size() < INSTANCE_PORT_OBJECTS) {
			return null;
		}

		// The first object must be an instance (e.g. processor).
		if (!(objects.get(0) instanceof Inst inst)) {
			return null;
		}

		// An instance without an embedded task is a built-in or external entity, not an inline task.
		if (inst.getTask() == null) {
			return null;
		}

		// The second object must be the port variable.
		if (!(objects.get(1) instanceof Variable portVar)) {
			return null;
		}

		// An inline task's entity is named <parent network>_<instance name>.
		String parentDpnName = extractParentDpnName(entity.getName());
		if (parentDpnName == null) {
			return null;
		}
		String instanceName = inst.getName();
		String targetEntityName = parentDpnName + "_" + instanceName;

		Entity targetEntity = data.getEntities().values().stream()
				.filter(e -> targetEntityName.equals(e.getName()))
				.findFirst()
				.orElse(null);
		if (targetEntity == null) {
			return null;
		}

		// The port mapping is registered on the target task's entity.
		Port targetPort = instantiator.getMapping(targetEntity, portVar);
		if (targetPort != null) {
			DebugLogger.log(DebugLogger.Category.IR, "[Instantiator] Found cross-task port: " + instanceName + "."
					+ portVar.getName() + " on entity " + targetEntityName);
		}
		return targetPort;
	}

	/**
	 * Looks up a port from a built-in entity instance, for references like {@code line1.q.read()}: the port of the
	 * built-in {@code SinglePortRAM}.
	 *
	 * @param entity the entity being compiled (e.g. the inline task)
	 * @param ref the reference whose objects are {@code [instance, port]}
	 * @return the IR port, or null if this is not a built-in port reference
	 */
	Port getBuiltinPort(Entity entity, VarRef ref) {
		List<Named> objects = ref.getObjects();
		if (objects.size() < INSTANCE_PORT_OBJECTS) {
			return null;
		}

		// The first object must be an instance (e.g. line1).
		if (!(objects.get(0) instanceof Inst inst)) {
			return null;
		}

		// The second object names the port (e.g. q); built-in ports are registered under "instance.port".
		String portKey = inst.getName() + "." + objects.get(1).getName();

		// The built-in ports are registered on the parent network, whose name is the task's entity name minus the
		// instance suffix ("support.LineBuffer_feed_line2" -> "support.LineBuffer").
		String parentDpnName = extractParentDpnName(entity.getName());
		if (parentDpnName == null) {
			return null;
		}
		Entity parentDpn = findDpnByName(parentDpnName);
		if (parentDpn == null) {
			return null;
		}

		Port builtinPort = data.getBuiltinPortMapping(parentDpn, portKey);
		if (builtinPort != null) {
			DebugLogger.log(DebugLogger.Category.IR,
					"[Instantiator] Found built-in port: " + portKey + " on parent DPN " + parentDpnName);
		}
		return builtinPort;
	}

	/** Returns the parent network name of an inline task's entity name, or null when there is no suffix. */
	private static String extractParentDpnName(String entityName) {
		int lastUnderscore = entityName.lastIndexOf('_');
		if (lastUnderscore <= 0) {
			return null;
		}
		return entityName.substring(0, lastUnderscore);
	}

	/** Returns the instantiated entity with the given fully qualified name, or null. */
	private Entity findDpnByName(String name) {
		for (Entity entity : data.getEntities().values()) {
			if (entity != null && name.equals(entity.getName())) {
				return entity;
			}
		}
		return null;
	}
}
