/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import static com.neosyn.cg.cg.CgPackage.Literals.INST__ENTITY;
import static com.neosyn.core.util.DebugLogger.Category.IR;

import com.neosyn.cg.cg.Inst;
import com.neosyn.core.util.DebugLogger;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.util.BuiltinPortTypeResolver;
import java.util.List;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/** Support for instances of built-in entities (such as {@code std.mem.SinglePortRAM}) inside a network. */
class BuiltinInstances {

	private final InstantiatorData data;

	BuiltinInstances(InstantiatorData data) {
		this.data = data;
	}

	/**
	 * Registers the ports of a built-in entity under {@code "<instance>.<port>"} on the parent network, so inline
	 * tasks can resolve references like {@code line1.q.read()}.
	 *
	 * @param dpn the parent network
	 * @param inst the instance declaration in the source
	 * @param instance the IR instance
	 * @param builtinEntity the loaded built-in entity, with its port definitions
	 */
	void createPortMappings(DPN dpn, Inst inst, Instance instance, Entity builtinEntity) {
		DebugLogger.log(IR, "[Instantiator] createBuiltinPortMappings for " + inst.getName());

		// BuiltinPortTypeResolver is the single source of truth for parameterised port types.
		for (Port irPort : builtinEntity.getInputs()) {
			registerPort(dpn, inst, instance, irPort, "Input");
		}
		for (Port irPort : builtinEntity.getOutputs()) {
			registerPort(dpn, inst, instance, irPort, "Output");
		}
	}

	private void registerPort(DPN dpn, Inst inst, Instance instance, Port irPort, String direction) {
		String portKey = inst.getName() + "." + irPort.getName();
		Port resolvedPort = BuiltinPortTypeResolver.createResolvedPort(instance, irPort);
		DebugLogger.log(IR, "[Instantiator]   " + direction + ": " + portKey + " (size=" + getPortSize(resolvedPort)
				+ ")");
		data.putBuiltinPortMapping(dpn, portKey, resolvedPort);
	}

	private static String getPortSize(Port port) {
		Type type = port.getType();
		if (type instanceof TypeInt intType) {
			return String.valueOf(intType.getSize());
		}
		return "N/A";
	}

	/**
	 * Extracts the entity type name from the syntax tree, for a reference that did not resolve (a built-in such as
	 * {@code std.mem.SinglePortRAM} in standalone LSP mode).
	 *
	 * @param inst the instance with an unresolved entity reference
	 * @return the entity type name, or null if the syntax tree has none
	 */
	@SuppressWarnings("PMD.AvoidCatchingGenericException") // a syntax tree that cannot be read means "no name"
	static String entityTypeFromNodeModel(Inst inst) {
		try {
			List<INode> nodes = NodeModelUtils.findNodesForFeature(inst, INST__ENTITY);
			if (nodes.isEmpty()) {
				DebugLogger.log(IR, "[Instantiator] No nodes found for entity feature in Inst: " + inst.getName());
				return null;
			}

			// A qualified name has one node per segment: "std", "mem", "SinglePortRAM".
			StringBuilder name = new StringBuilder();
			for (INode node : nodes) {
				String text = NodeModelUtils.getTokenText(node);
				if (text != null && !text.isEmpty()) {
					if (name.length() > 0) {
						name.append(".");
					}
					name.append(text.trim());
				}
			}

			String result = name.toString();
			DebugLogger.log(IR, "[Instantiator] Extracted entity type from nodes: " + result + " (from " + nodes.size()
					+ " nodes)");
			return result.isEmpty() ? null : result;
		} catch (Exception e) {
			// A syntax tree that cannot be read just means "no type name"; the caller reports the unresolved entity.
			DebugLogger.log(IR, "[Instantiator] Error extracting entity type from node model: " + e.getMessage());
			return null;
		}
	}
}
