/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import com.google.inject.Inject;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;

/**
 * Looks up the endpoints (instance or network, and port) that port references in connections stand for.
 */
public class ConnectorHelper {

	@Inject
	private IInstantiator instantiator;

	/**
	 * Returns the endpoint associated with the port associated with the given reference.
	 * 
	 * @param dpn
	 *            the network that contains the reference
	 * @param ref
	 *            reference to a port in another instance or in the containing network
	 * @return an endpoint, or null when the reference does not resolve to a port
	 */
	public Endpoint getEndpoint(DPN dpn, VarRef ref) {
		Variable cxPort = ref.getVariable();
		// A reference to a port that does not exist (`checker.reads(dut.y)` where dut has no y): the linker has
		// already said "y cannot be resolved". The instance branch below would dereference it and print a
		// NullPointerException after that message. Callers skip a null endpoint.
		if (cxPort == null || cxPort.eIsProxy()) {
			return null;
		}
		Instance otherInst = getInstance(dpn, ref);
		if (otherInst == null) {
			Port otherPort = instantiator.getMapping(dpn, cxPort);
			if (otherPort == null) {
				// may happen if link refers to a non-existent port
				return null;
			}

			return new Endpoint(dpn, otherPort);
		} else {
			if (otherInst.getEntity() == null) {
				return null;
			}

			Port otherPort = instantiator.getMapping(otherInst.getEntity(), cxPort);
			if (otherPort == null) {
				// Built-in entity ports are not in the regular mapping: look the port up by name.
				otherPort = findPortByName(otherInst.getEntity(), cxPort.getName());
				if (otherPort == null) {
					// may happen if link refers to a non-existent port
					return null;
				}
			}

			return new Endpoint(otherInst, otherPort);
		}
	}

	/** Returns the input, else the output, of the entity with the given name, or null. */
	private static Port findPortByName(Entity entity, String portName) {
		for (Port port : entity.getInputs()) {
			if (portName.equals(port.getName())) {
				return port;
			}
		}

		for (Port port : entity.getOutputs()) {
			if (portName.equals(port.getName())) {
				return port;
			}
		}
		return null;
	}

	/**
	 * If the given port reference refers to a port in an instance, returns that instance.
	 * Otherwise, if the reference is that of a simple port (no instance), returns null.
	 *
	 * @param dpn
	 *            dpn
	 * @param ref
	 *            a port reference
	 * @return an instance
	 */
	public Instance getInstance(DPN dpn, VarRef ref) {
		if (ref.getObjects().get(0) instanceof Inst inst) {
			return instantiator.getMapping(dpn, inst);
		}

		return null;
	}

}
