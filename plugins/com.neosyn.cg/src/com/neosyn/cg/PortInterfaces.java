/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg;

import com.neosyn.cg.cg.MultiPortDecl;
import com.neosyn.cg.cg.PortDef;
import com.neosyn.cg.cg.SinglePortDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.dpn.InterfaceType;
import java.util.List;
import org.eclipse.emf.common.util.ECollections;
import org.eclipse.emf.ecore.EObject;

/**
 * What a port declaration says about its handshake: the interface (bare, push, stream, confirm) and whether
 * the stream is framed. A port declared without a type of its own takes both from the nearest previous port of
 * its declaration that has one ({@code in push u3 reg, r_m;} makes {@code r_m} push).
 *
 * <p>Preferred keywords: {@code push} is valid-only, fire-and-forget (SYNC); {@code stream} has backpressure
 * (SYNC_READY); {@code confirm} gives delivery confirmation (SYNC_ACK). Deprecated: {@code sync} (SYNC),
 * {@code sync ready} / {@code ready} (SYNC_READY), {@code sync ack} / {@code ack} (SYNC_ACK).
 */
final class PortInterfaces {

	private PortInterfaces() {
	}

	/** The interface type (bare, push, stream, confirm) of the given port variable. */
	static InterfaceType interfaceOf(Variable port) {
		PortDef def = (PortDef) port.eContainer();
		EObject container = def.eContainer().eContainer();
		MultiPortDecl decl = container instanceof MultiPortDecl ? (MultiPortDecl) container : null;

		InterfaceType declared = declaredBy(def, decl);
		if (declared != null) {
			return declared;
		}

		// The search must stop at the port the TYPE comes from, even when that port carries no modifier.
		// Searching on for the first previous port that has an interface would skip the one actually
		// inherited from and pull a modifier across unrelated ports. In
		//
		//     out u8 ttl, protocol, ipv4 srcIp, dstIp, u8 dout (push), bool end_of_header, busy;
		//
		// `busy` takes its type from `end_of_header` (bare), so it is bare too: it must not take its interface
		// from `dout (push)` four elements earlier, which would wire a bare port to a push one.
		if (port.getType() == null) {
			PortDef typeDef = typeSource(def);
			if (typeDef != null) {
				InterfaceType inherited = declaredBy(typeDef, null);
				if (inherited != null) {
					return inherited;
				}
			}
		}
		return InterfaceType.BARE;
	}

	/**
	 * The interface a port definition asks for itself or through the declaration that lists it; null when it
	 * asks for none. Acknowledge wins over stream, and stream (or framed, a stream that also carries
	 * {@code last}) over push.
	 */
	private static InterfaceType declaredBy(PortDef def, MultiPortDecl decl) {
		boolean acknowledged = def.isConfirm() || def.isConfirmOld() || def.isAck() || def.isAckOld()
				|| decl != null && (decl.isConfirm() || decl.isAck());
		if (acknowledged) {
			return InterfaceType.SYNC_ACK;
		}

		boolean withBackpressure = def.isStream() || def.isStreamOld() || def.isFramed() || def.isReady()
				|| def.isReadyOld() || decl != null && (decl.isStream() || decl.isFramed() || decl.isReady());
		if (withBackpressure) {
			return InterfaceType.SYNC_READY;
		}

		boolean validOnly = def.isPush() || def.isPushOld() || def.isSync() || def.isSyncOld()
				|| decl != null && (decl.isPush() || decl.isSync());
		return validOnly ? InterfaceType.SYNC : null;
	}

	/**
	 * Whether the port was declared {@code framed}: its stream carries a frame boundary, written as
	 * {@code write(v, last)} and read as {@code port.last}. Like the interface, a port without a type of its own
	 * takes it from the nearest previous port that has one.
	 */
	static boolean isFramed(Variable port) {
		if (!(port.eContainer() instanceof PortDef)) {
			return false;
		}

		PortDef def = (PortDef) port.eContainer();
		EObject container = def.eContainer() == null ? null : def.eContainer().eContainer();
		boolean framedHere = def.isFramed()
				|| container instanceof MultiPortDecl && ((MultiPortDecl) container).isFramed();
		if (framedHere) {
			return true;
		}

		if (port.getType() == null) {
			PortDef typeDef = typeSource(def);
			return typeDef != null && typeDef.isFramed();
		}
		return false;
	}

	/**
	 * The last port definition at or before {@code portDef} in its declaration that has a type of its own, or
	 * null: the port a typeless one inherits its type from.
	 */
	static PortDef typeSource(PortDef portDef) {
		SinglePortDecl portDecl = (SinglePortDecl) portDef.eContainer();
		List<PortDef> defs = portDecl.getPorts();

		for (int i = ECollections.indexOf(defs, portDef, 0); i >= 0; i--) {
			if (defs.get(i).getVar().getType() != null) {
				return defs.get(i);
			}
		}
		return null;
	}
}
