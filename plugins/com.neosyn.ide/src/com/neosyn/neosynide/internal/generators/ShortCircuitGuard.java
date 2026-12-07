/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;

import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.ValueUtil;

/**
 * TRAPS T308. The IR is three-address: the front end hoists every array read into a local
 * BEFORE the expression that uses it, so `fi < 30 && FM[fi] == 5` reads FM[fi] even when the
 * left side decided -- with fi = 30 GHDL stopped on "index (30) out of bounds (0 to 29)" and Fast
 * Sim on "Array index out of range", where the source says the read never happens.
 *
 * <p>So a load whose only use sits on the RIGHT of `&&` / `||` (at any depth) runs only when
 * every such left side lets the right one be evaluated; otherwise its local gets 0 (never used:
 * the `&&` / `||` it feeds is already decided). The VHDL printer and Fast Sim both ask this class,
 * so the two cannot drift.
 *
 * <p>NARROW ON PURPOSE: only a load that CAN read past the end (variable index, array size not a
 * power of two -- the T223 test; a power-of-two array's index is truncated to its width), of a
 * bool or int, one def and one use, the use in the same block (or the condition of the `if`
 * right after it), with nothing in between that writes what the left sides read or calls a
 * function. Every other load is left alone.
 */
public final class ShortCircuitGuard {

	/** One left side the load waits on: `left` must hold (`&&`), or must not hold (`||`). */
	public static final class Term {
		public final Expression left;
		public final boolean negate;

		Term(Expression left, boolean negate) {
			this.left = left;
			this.negate = negate;
		}
	}

	private ShortCircuitGuard() {
	}

	/**
	 * A load whose index can encode a value past the end of the array: a variable index into an
	 * array whose size is not a power of two (the index is truncated to the size's width).
	 */
	public static boolean canReadPastEnd(InstLoad load) {
		Type type = load.getSource().getVariable().getType();
		if (!(type instanceof TypeArray) || load.getIndexes().isEmpty()) {
			return false;
		}
		boolean allConstant = true;
		for (Expression index : load.getIndexes()) {
			allConstant &= index instanceof ExprInt;
		}
		if (allConstant) {
			return false;
		}
		int size = 1;
		for (int dimension : ((TypeArray) type).getDimensions()) {
			size *= dimension;
		}
		return !ValueUtil.isPowerOfTwo(size);
	}

	/**
	 * The left sides the load must wait on, outermost first (all must let it run), or null when
	 * the load is not such a guarded read and is compiled as before.
	 */
	public static List<Term> of(InstLoad load) {
		Var target = load.getTarget().getVariable();
		if (!canReadPastEnd(load) || !(target.getType().isInt() || target.getType().isBool())
				|| target.getDefs().size() != 1 || target.getUses().size() != 1) {
			return null;
		}

		// walk from the use up to the instruction (or block) that holds it
		List<Term> terms = new ArrayList<>();
		EObject child = target.getUses().get(0).eContainer();
		EObject parent = child == null ? null : child.eContainer();
		while (parent instanceof Expression) {
			if (parent instanceof ExprBinary) {
				ExprBinary binary = (ExprBinary) parent;
				OpBinary op = binary.getOp();
				if ((op == OpBinary.LOGIC_AND || op == OpBinary.LOGIC_OR) && binary.getE2() == child) {
					terms.add(0, new Term(binary.getE1(), op == OpBinary.LOGIC_OR));
				}
			}
			child = parent;
			parent = parent.eContainer();
		}
		if (terms.isEmpty()) {
			return null;
		}

		// the use: a later instruction of the load's block, or the condition of the `if` after it
		List<Instruction> instructions = load.getBlock().getInstructions();
		int from = instructions.indexOf(load);
		int to;
		if (parent instanceof Instruction && ((Instruction) parent).getBlock() == load.getBlock()) {
			to = instructions.indexOf(parent);
			if (to <= from) {
				return null;
			}
		} else if (parent instanceof BlockIf && parent.eContainer() != null) {
			Object siblings = parent.eContainer().eGet(parent.eContainingFeature());
			if (!(siblings instanceof List)) {
				return null;
			}
			List<?> list = (List<?>) siblings;
			int i = list.indexOf(parent);
			if (i < 1 || list.get(i - 1) != load.getBlock()) {
				return null;
			}
			to = instructions.size();
		} else {
			return null;
		}

		// nothing between the load and its use may change what a left side reads
		Set<Var> read = new HashSet<>();
		for (Term term : terms) {
			if (term.left instanceof ExprVar) {
				read.add(((ExprVar) term.left).getUse().getVariable());
			}
			for (TreeIterator<EObject> it = term.left.eAllContents(); it.hasNext();) {
				EObject o = it.next();
				if (o instanceof Use) {
					read.add(((Use) o).getVariable());
				}
			}
		}
		for (int k = from + 1; k < to; k++) {
			Instruction instruction = instructions.get(k);
			if (instruction instanceof InstCall && !((InstCall) instruction).isAssert()
					&& !((InstCall) instruction).isPrint()) {
				return null;
			}
			for (Iterator<EObject> it = instruction.eAllContents(); it.hasNext();) {
				EObject o = it.next();
				if (o instanceof Def && read.contains(((Def) o).getVariable())) {
					return null;
				}
			}
		}
		return terms;
	}

}
