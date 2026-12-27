/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog.transformations;

import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/** Who reads and writes a variable, in a block and in the procedures it calls. */
final class VariableAccess {

	private VariableAccess() {
	}

	/**
	 * Whether a procedure called anywhere in {@code head} reads or writes the register {@code v} (a
	 * register default is hoisted only when no call can see it).
	 */
	static boolean callsTouch(BlockIf head, Var v) {
		Set<Procedure> seen = new HashSet<>();
		for (TreeIterator<EObject> it = EcoreUtil.getAllContents(head, true); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof InstCall && touches(((InstCall) o).getProcedure(), v, seen)) {
				return true;
			}
		}
		return false;
	}

	static boolean touches(Procedure callee, Var v, Set<Procedure> seen) {
		if (callee == null) {
			return true;
		}
		if (!seen.add(callee)) {
			return false;
		}
		if (reads(callee, v) || writes(callee, v)) {
			return true;
		}
		for (TreeIterator<EObject> it = EcoreUtil.getAllContents(callee, true); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof InstCall && touches(((InstCall) o).getProcedure(), v, seen)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Whether a call of {@code callee} leaves {@code r} alone: a procedure that is known, does not write
	 * {@code r}, and only calls such procedures (a function like {@code alu(...)} is pure, so the chain's
	 * calls no longer stop a register copy from moving before it).
	 */
	static boolean callLeaves(Procedure callee, Var r, Set<Procedure> seen) {
		if (callee == null) {
			return false;
		}
		if (!seen.add(callee)) {
			return true;
		}
		if (writes(callee, r)) {
			return false;
		}
		for (TreeIterator<EObject> it = EcoreUtil.getAllContents(callee, true); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof InstCall && !callLeaves(((InstCall) o).getProcedure(), r, seen)) {
				return false;
			}
		}
		return true;
	}

	/** Whether a condition of the chain reads {@code v}. */
	static boolean readsIn(List<BlockIf> chain, Var v) {
		for (BlockIf b : chain) {
			for (TreeIterator<EObject> it = EcoreUtil.getAllContents(b.getCondition(), true); it.hasNext();) {
				EObject o = it.next();
				if (o instanceof Use && ((Use) o).getVariable() == v) {
					return true;
				}
			}
		}
		return false;
	}

	static boolean reads(EObject root, Var v) {
		if (root instanceof Use) {
			return ((Use) root).getVariable() == v;
		}
		for (TreeIterator<EObject> it = EcoreUtil.getAllContents(root, true); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof Use && ((Use) o).getVariable() == v) {
				return true;
			}
		}
		return false;
	}

	static boolean writes(EObject root, Var v) {
		if (root instanceof Def) {
			return ((Def) root).getVariable() == v;
		}
		for (TreeIterator<EObject> it = EcoreUtil.getAllContents(root, true); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof Def && ((Def) o).getVariable() == v) {
				return true;
			}
		}
		return false;
	}
}
