/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler.passes;

import static com.neosyn.models.util.SwitchUtil.DONE;

import java.util.Collection;
import java.util.List;

import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;
import com.neosyn.core.transformations.ProcedureTransformation;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.transform.UniqueNameComputer;
import com.neosyn.models.util.Void;

/**
 * This class visits all references to local variables, and each local variable which is found to be
 * used across more than one procedure is promoted to a state variable.
 * 
 */
public class VariablePromoter extends AbstractIrVisitor {

	private final UniqueNameComputer nameComputer;

	private final Multimap<Var, Procedure> procMap;

	private final List<Var> stateVars;

	/** The IR Vars made for each local declaration (T220); empty when the caller has none. */
	private final Collection<List<Var>> declarationCopies;

	public VariablePromoter(List<Var> stateVars) {
		this(stateVars, java.util.Collections.emptyList());
	}

	public VariablePromoter(List<Var> stateVars, Collection<List<Var>> declarationCopies) {
		this.declarationCopies = declarationCopies;
		this.stateVars = stateVars;
		nameComputer = new UniqueNameComputer(stateVars);
		procMap = LinkedHashMultimap.create();
	}

	@Override
	public Void caseInstLoad(InstLoad load) {
		Var variable = load.getSource().getVariable();
		if (variable.isLocal()) {
			procMap.put(variable, procedure);
		}

		return DONE;
	}

	@Override
	public Void caseInstStore(InstStore store) {
		Var variable = store.getTarget().getVariable();
		if (variable.isLocal()) {
			procMap.put(variable, procedure);
		}

		return DONE;
	}

	/**
	 * Visits the given actor, and promotes any local variable that is defined/used across more than
	 * one procedure.
	 * 
	 * @param actor
	 *            an actor
	 */
	public void visit(Actor actor) {
		new ProcedureTransformation(this).doSwitch(actor);

		for (Var variable : procMap.keySet()) {
			Collection<Procedure> procedures = procMap.get(variable);
			if (procedures.size() > 1) {
				// change name
				String procName = procedures.iterator().next().getName();
				String name = procName + "_" + variable.getName();
				variable.setName(nameComputer.getUniqueName(name));

				// must not be constant
				variable.setAssignable(true);

				// promotes to state variable
				stateVars.add(variable);
			}
		}
		unifyDeclarationCopies();
	}

	/**
	 * One local declaration can give several IR Vars: the scheduler copies the code before a
	 * multi-cycle `if` into each branch's transition, and each copy declares its own Var. A later
	 * state uses only ONE of them, so only that one is promoted to a register, and a branch whose
	 * copy stayed local never stores the value: `u8 c = word.read(); if (c[0]) { ...; fence; ... }
	 * ... if (c[1]) { ...; fence; ... } seen.write(c);` reported the PREVIOUS word after an odd one,
	 * in the simulator and the Verilog alike (TRAPS T220). When any copy of a declaration became a
	 * register, every copy now uses that register. A declaration none of whose copies is promoted is
	 * left alone, so code that was right keeps the same HDL.
	 */
	private void unifyDeclarationCopies() {
		for (List<Var> copies : declarationCopies) {
			if (copies.size() < 2) {
				continue;
			}
			Var register = null;
			for (Var copy : copies) {
				if (stateVars.contains(copy)) {
					register = copy;
					break;
				}
			}
			if (register == null) {
				continue;
			}
			for (Var copy : copies) {
				if (copy == register) {
					continue;
				}
				for (com.neosyn.models.ir.Use use : new java.util.ArrayList<>(copy.getUses())) {
					use.setVariable(register);
				}
				for (com.neosyn.models.ir.Def def : new java.util.ArrayList<>(copy.getDefs())) {
					def.setVariable(register);
				}
				org.eclipse.emf.ecore.util.EcoreUtil.remove(copy);
			}
		}
	}

}
