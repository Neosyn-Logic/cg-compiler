/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.StoreOnceTransformation;
import com.neosyn.models.util.EcoreHelper;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.ecore.EObject;

/**
 * Decides whether an array can take {@link ArrayWritePort}'s single registered write port, and
 * finds the accesses the rewrite has to treat specially.
 *
 * <p>An array qualifies only when that rewrite is exact: one dimension; every access indexed;
 * written only in action bodies, at most once per path and never inside a loop. Anything else is
 * left to the existing code, which is correct, only large.
 */
final class ArrayWriteQualifier {

	/** Below this depth an array written on several exclusive arms is left to StoreOnce. */
	private static final int MIN_DEPTH_FOR_SEVERAL_STORES = 8;

	private final boolean skipConstantIndexReads;

	ArrayWriteQualifier(boolean skipConstantIndexReads) {
		this.skipConstantIndexReads = skipConstantIndexReads;
	}

	/** Whether {@code array} can be rewritten to use one write port; see the class comment. */
	boolean qualifies(Var array, List<Procedure> bodies, List<Procedure> procedures) {
		if (!array.isAssignable() || !array.getType().isArray()
				|| ((TypeArray) array.getType()).getDimensions().size() != 1) {
			return false;
		}
		return onlyIndexedReads(array, bodies) && onlyIndexedWrites(array)
				&& writesAreOnePerPath(array, bodies, procedures);
	}

	/**
	 * Every reference is an indexed load, or a whole-array copy that is only ever read by index;
	 * nothing else touches the array.
	 */
	private boolean onlyIndexedReads(Var array, List<Procedure> bodies) {
		for (Use use : array.getUses()) {
			if (detached(use)) {
				continue;
			}
			if (!(use.eContainer() instanceof InstLoad)) {
				return false;
			}
			InstLoad load = (InstLoad) use.eContainer();
			boolean indexedOk;
			if (load.getIndexes().isEmpty()) {
				indexedOk = isIndexedOnlyCopy(load, bodies);
			} else {
				indexedOk = load.getIndexes().size() == 1;
			}
			if (!indexedOk) {
				return false;
			}
			if (skipConstantIndexReads && ArrayIndexConstants.readsConstantIndex(load)) {
				return false;
			}
		}
		return true;
	}

	/** Every write is an indexed store, and there is at least one: a table nothing writes is a ROM. */
	private static boolean onlyIndexedWrites(Var array) {
		boolean written = false;
		for (Def def : array.getDefs()) {
			if (detached(def)) {
				continue;
			}
			if (!(def.eContainer() instanceof InstStore) || ((InstStore) def.eContainer()).getIndexes().size() != 1) {
				return false;
			}
			written = true;
		}
		return written;
	}

	/** The stores are only in action bodies, outside loops, and no path runs two of them. */
	private static boolean writesAreOnePerPath(Var array, List<Procedure> bodies, List<Procedure> procedures) {
		for (Procedure procedure : procedures) {
			if (procedure == null) {
				continue;
			}
			List<Instruction> order = new ArrayList<>();
			flatten(procedure.getBlocks(), order);
			List<InstStore> stores = new ArrayList<>();
			for (Instruction inst : order) {
				if (!(inst instanceof InstStore store) || store.getTarget().getVariable() != array) {
					continue;
				}
				if (!bodies.contains(procedure) || inLoop(inst) || !canJoinStores(array, stores, store)) {
					return false;
				}
				stores.add(store);
			}
			// A read AFTER the write must see the new value: ArrayWritePort gives it a same-cycle forward.
		}
		return true;
	}

	/**
	 * One write port is one write a cycle. Several stores in one action are fine when no path runs
	 * two of them (the then and else arms of an if): an action that merged the arms of a developed
	 * if still writes once. They are accepted only for an array deep enough to become a RAM: a
	 * shallow one stays flip-flops either way, so its port would be pure cost; 8 deep and more maps
	 * to LUTRAM in every core measured. An array with ONE store per action is ported whatever its
	 * depth.
	 */
	private static boolean canJoinStores(Var array, List<InstStore> earlierStores, InstStore store) {
		if (earlierStores.isEmpty()) {
			return true;
		}
		if (((TypeArray) array.getType()).getDimensions().get(0) < MIN_DEPTH_FOR_SEVERAL_STORES) {
			return false;
		}
		for (InstStore earlier : earlierStores) {
			if (StoreOnceTransformation.precedesOnAPath(earlier, store)
					|| StoreOnceTransformation.precedesOnAPath(store, earlier)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * The loads of the store's array that can run after {@code store} on a path through its body --
	 * a load on the other arm of an if from the store never sees it.
	 */
	static List<InstLoad> loadsAfterTheStore(InstStore store, Procedure body) {
		Var array = store.getTarget().getVariable();
		List<Instruction> order = new ArrayList<>();
		flatten(body.getBlocks(), order);
		List<InstLoad> late = new ArrayList<>();
		for (Instruction inst : order) {
			if (inst instanceof InstLoad load && load.getSource().getVariable() == array
					&& StoreOnceTransformation.precedesOnAPath(store, inst)) {
				late.add(load);
			}
		}
		return late;
	}

	/** Instructions in PROGRAM order: then, else, join. (EMF's own order is alphabetical.) */
	private static void flatten(List<Block> blocks, List<Instruction> order) {
		for (Block block : blocks) {
			if (block instanceof BlockBasic basic) {
				order.addAll(basic.getInstructions());
			} else if (block instanceof BlockIf blockIf) {
				flatten(blockIf.getThenBlocks(), order);
				flatten(blockIf.getElseBlocks(), order);
				if (blockIf.getJoinBlock() != null) {
					order.addAll(blockIf.getJoinBlock().getInstructions());
				}
			} else if (block instanceof BlockWhile blockWhile) {
				flatten(blockWhile.getBlocks(), order);
				if (blockWhile.getJoinBlock() != null) {
					order.addAll(blockWhile.getJoinBlock().getInstructions());
				}
			}
		}
	}

	private static boolean inLoop(Instruction inst) {
		for (EObject o = inst.eContainer(); o != null; o = o.eContainer()) {
			if (o instanceof BlockWhile) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Every task whose `if` is developed into several actions carries uses of its arrays that belong
	 * to no procedure at all: ExprVar objects with no container, still registered on the variable.
	 * They cannot reach the generated code, so they do not count.
	 */
	static boolean detached(EObject ref) {
		return EcoreHelper.getContainerOfType(ref, Procedure.class) == null;
	}

	/**
	 * A scheduler function starts by copying the state it reads into locals -- for an array, the
	 * WHOLE array ({@code local_regs = regs}), later read by index. When that local is assigned
	 * nowhere else and read only by index, each read is a read of the array itself.
	 */
	private static boolean isIndexedOnlyCopy(InstLoad load, List<Procedure> bodies) {
		Var local = load.getTarget().getVariable();
		if (bodies.contains(EcoreHelper.getContainerOfType(load, Procedure.class)) || !local.isLocal()
				|| local.getDefs().size() != 1) {
			return false;
		}
		for (Use use : local.getUses()) {
			if (!(use.eContainer() instanceof InstLoad) || ((InstLoad) use.eContainer()).getIndexes().size() != 1) {
				return false;
			}
		}
		return true;
	}
}
