/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.common;

import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.Var;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.neosynide.internal.generators.BuiltinEntityHelper;

/**
 * An output port of a task that no action writes, setup included.
 *
 * <p>The idiom `out push u8 nowrite;`, wired to the data of a RAM port that only
 * reads, prints in the task as a register held at 0 (`nowrite_valid <= 1'b0` on reset and
 * every clock). Efinity 2026.1 (Titanium) does not see that register as a constant before it
 * infers the RAM: with the other port writing only (its q left open) it refuses the block,
 * EFX-0114 "WRITE_MODE='WRITE_FIRST', but read and write address ports are not driven by the
 * same signals". With a literal zero in the port map it maps. The network printers therefore
 * map such a port's data and IN companions (valid) as literal zeros. The value is the same --
 * the register never leaves 0 -- so only the text changes.
 */
public final class NeverWrittenOutput {

	private NeverWrittenOutput() {
	}

	/**
	 * Whether the source of a connection is an output of a C⏚ task that never writes it. An output of
	 * a BUILT-IN instance (RAM, FIFO, Divide...) never is: its entity loads as an Actor with no actions,
	 * so it would look unwritten -- the VHDL printer resolves the built-in's port and tied a RAM's `q`
	 * to 0 (app_rams, first run t280).
	 */
	public static boolean isNeverWritten(Endpoint source, Port port) {
		if (source == null || (source.hasInstance()
				&& BuiltinEntityHelper.isBuiltinType(BuiltinEntityHelper.getEntityType(source.getInstance())))) {
			return false;
		}
		return isNeverWritten(port);
	}

	/**
	 * Whether {@code port} is an output of a task that no action of that task writes.
	 * A port of a built-in entity or of a network is never one: its writers are not actions.
	 */
	static boolean isNeverWritten(Port port) {
		if (port == null || port.eIsProxy() || !(port.eContainer() instanceof Actor)) {
			return false;
		}
		if (port.getInitialValue() != null) {
			// a reset value other than 0 makes the held value observable; the wire carries it
			return false;
		}
		Actor actor = (Actor) port.eContainer();
		if (!actor.getOutputs().contains(port)) {
			return false;
		}
		for (Action action : actor.getActions()) {
			if (action.getOutputPattern() != null && action.getOutputPattern().getPorts().contains(port)) {
				return false;
			}
		}
		// A write is not always in an output pattern: `sum = v;` on a bare output is a store to the
		// port's variable (BareAssignTest; the first version of this check tied it to 0 and 20 pass
		// tests failed). Any definition anywhere in the task -- a store or an assign -- of the port (a Port
		// is a Var) or of a variable it owns (a companion) counts as a write.
		for (Def def : EcoreHelper.getObjects(actor, Def.class)) { // the target of every store and assign
			Var target = def.getVariable();
			if (target != null && (target == port || target.eContainer() == port)) {
				return false;
			}
		}
		return true;
	}
}
