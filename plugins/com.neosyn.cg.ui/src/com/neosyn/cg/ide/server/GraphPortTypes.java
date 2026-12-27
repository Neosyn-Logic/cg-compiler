/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.ide.server.GraphData.PortData;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.util.BuiltinPortTypeResolver;

/** Turns the type and interface of a compiled port into the vocabulary of the view (bool/bus/custom, push/stream). */
final class GraphPortTypes {

	/** The kinds of signal {@link #classifyType} tells apart. */
	private static final int KIND_BOOL = 0;
	private static final int KIND_BUS = 1;
	private static final int KIND_CUSTOM = 2;

	private GraphPortTypes() {
		// Static helpers only.
	}

	/**
	 * Build a {@link PortData} from a compiled IR port, carrying its width,
	 * signal classification and interface type for the renderer.
	 */
	static PortData toPortData(Instance inst, Port port, String direction) {
		PortData data = new PortData(port.getName(), direction);
		int[] classified = classifyType(inst, port);
		data.setSignalType(signalTypeName(classified[0]));
		data.setWidth(classified[1]);
		data.setInterfaceType(interfaceName(port.getInterface()));
		return data;
	}

	/**
	 * Classify a port's type into a {@code [signalKind, width]} pair where
	 * signalKind is 0=bool, 1=bus, 2=custom and width is the bus width in bits
	 * (-1 when not a sized integer).
	 *
	 * <p>A std element (FIFO, RAM, synchroniser) loaded from builtin IR declares its data ports at a
	 * placeholder width (32 on a FIFO's din/dout); the instance's `width:` / `size:` give the real
	 * one. That is read through BuiltinPortTypeResolver, the same call the instantiator makes, so
	 * the view labels an 8-bit FIFO's edge u8 and not u32. Read-only: it returns a new type and
	 * changes nothing in the DPN.
	 */
	static int[] classifyType(Instance inst, Port port) {
		Type type = port.getType();
		if (inst != null) {
			type = instanceResolvedType(inst, port, type);
		}
		if (type instanceof TypeBool) {
			return new int[] { KIND_BOOL, -1 };
		}
		if (type instanceof TypeInt) {
			return new int[] { KIND_BUS, ((TypeInt) type).getSize() };
		}
		return new int[] { KIND_CUSTOM, -1 };
	}

	/** Returns the type the instance gives a builtin's port, or {@code declared} when it has no say. */
	private static Type instanceResolvedType(Instance inst, Port port, Type declared) {
		try {
			boolean isBuiltin = BuiltinPortTypeResolver.isBuiltinType(
					BuiltinPortTypeResolver.getEntityTypeFromInstance(inst));
			if (isBuiltin) {
				Type resolved = BuiltinPortTypeResolver.resolvePortType(inst, port);
				if (resolved != null) {
					return resolved;
				}
			}
		} catch (RuntimeException e) {
			// Keep the declared type: a label, never a reason to lose the graph.
		}
		return declared;
	}

	/** Returns the view's name for a signal kind of {@link #classifyType}. */
	static String signalTypeName(int kind) {
		switch (kind) {
			case KIND_BOOL:
				return "bool";
			case KIND_BUS:
				return "bus";
			default:
				return "custom";
		}
	}

	/**
	 * Map the IR {@link InterfaceType} to the client's
	 * connection-coloring vocabulary (bare/push/stream/confirm).
	 */
	static String interfaceName(InterfaceType iface) {
		if (iface == null) {
			return "bare";
		}
		switch (iface) {
			case SYNC:
				return "push";
			case SYNC_READY:
				return "stream";
			case SYNC_ACK:
				return "confirm";
			case BARE:
			default:
				return "bare";
		}
	}
}
