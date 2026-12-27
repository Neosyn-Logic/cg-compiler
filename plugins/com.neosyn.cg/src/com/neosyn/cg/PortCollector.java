/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg;

import static com.neosyn.models.util.SwitchUtil.DONE;
import static com.neosyn.models.util.SwitchUtil.visit;

import com.neosyn.cg.cg.MultiPortDecl;
import com.neosyn.cg.cg.PortDecl;
import com.neosyn.cg.cg.PortDef;
import com.neosyn.cg.cg.SinglePortDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.cg.util.CgSwitch;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.List;

/** Collects the port variables of a list of port declarations, in source order. */
final class PortCollector extends CgSwitch<Void> {

	private final List<Variable> variables = new ArrayList<>();

	/** The variables of all the ports in {@code portDecls}. */
	static Iterable<Variable> portsOf(Iterable<PortDecl> portDecls) {
		PortCollector collector = new PortCollector();
		visit(collector, portDecls);
		return collector.variables;
	}

	@Override
	public Void caseMultiPortDecl(MultiPortDecl decl) {
		return visit(this, decl.getDecls());
	}

	@Override
	public Void casePortDef(PortDef portDef) {
		variables.add(portDef.getVar());
		return DONE;
	}

	@Override
	public Void caseSinglePortDecl(SinglePortDecl decl) {
		return visit(this, decl.getPorts());
	}
}
