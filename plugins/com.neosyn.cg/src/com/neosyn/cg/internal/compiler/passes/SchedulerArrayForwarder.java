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

import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * Makes a scheduler see the array elements its own statements write.
 *
 * <p>A developed {@code if} re-runs the statements before it in each branch action's scheduler. An
 * array they write is copied into a local by {@code StoreOnceTransformation}, and an element store
 * into that copy is an {@link InstStore} -- which {@link SideEffectRemover} deletes with the real side
 * effects, so the guard read the register's OLD element. Kept, the stores broke the back ends (a
 * bytecode scheduler cannot hold a local array; the copy loops cost every RAM its write port). So
 * they are FORWARDED instead, before they are deleted:
 *
 * <pre>
 *   local[k] = v;      becomes   k_n = k; v_n = v; on_n = true;        (on_n = false at the top)
 *   t = local[j];      gains     if (on_n &amp;&amp; k_n == j) { t = v_n; }   per earlier store, oldest first
 * </pre>
 *
 * <p>The flags make it exact on every path: a store on one arm of an {@code if} forwards only where
 * that arm ran. The copy keeps the shape every back end already handles (copied in, then read), and
 * the forward is an {@code if}, the form ArrayWritePort's forward already prints in both HDLs. A copy
 * written inside a loop, at several indexes, or used whole (other than the copy in and out) is left
 * alone.
 */
public class SchedulerArrayForwarder extends AbstractIrVisitor {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	@Override
	public Void caseProcedure(Procedure procedure) {
		this.procedure = procedure;
		for (Var local : new ArrayList<>(procedure.getLocals())) {
			if (local.getType() != null && local.getType().isArray()) {
				forward(procedure, local);
			}
		}
		return DONE;
	}

	/** The element stores and loads of one array copy, in program order. */
	private static final class ElementAccesses {
		final List<InstStore> stores = new ArrayList<>();
		final List<InstLoad> loads = new ArrayList<>();
	}

	private void forward(Procedure procedure, Var local) {
		List<Instruction> order = new ArrayList<>();
		flatten(procedure.getBlocks(), order);

		// Forward only when every access to the copy is one the rewrite handles exactly.
		ElementAccesses accesses = collectAccesses(order, local);
		if (accesses == null || accesses.stores.isEmpty() || accesses.loads.isEmpty() || !onlyElementUses(local)) {
			return;
		}

		// Position of each store / load in program order, taken before anything moves.
		List<Integer> storeAt = new ArrayList<>();
		for (InstStore store : accesses.stores) {
			storeAt.add(order.indexOf(store));
		}
		List<Integer> loadAt = new ArrayList<>();
		for (InstLoad load : accesses.loads) {
			loadAt.add(order.indexOf(load));
		}

		List<Var[]> forwards = recordStores(procedure, local, accesses.stores);
		forwardLoads(procedure, local, accesses.loads, forwards, storeAt, loadAt);
	}

	/**
	 * Returns the copy's element stores and loads in PROGRAM order, or null when one of them cannot be
	 * forwarded exactly (a store in a loop, a multi-index access, a load whose target is unknown).
	 */
	private static ElementAccesses collectAccesses(List<Instruction> order, Var local) {
		ElementAccesses accesses = new ElementAccesses();
		for (Instruction inst : order) {
			if (inst instanceof InstStore && ((InstStore) inst).getTarget().getVariable() == local) {
				InstStore store = (InstStore) inst;
				if (store.getIndexes().isEmpty()) {
					continue; // a whole-array store: the copy out, deleted with the side effects
				}
				if (store.getIndexes().size() != 1 || inLoop(store)) {
					return null;
				}
				accesses.stores.add(store);
			} else if (inst instanceof InstLoad && ((InstLoad) inst).getSource().getVariable() == local) {
				InstLoad load = (InstLoad) inst;
				if (load.getIndexes().size() != 1 || load.getTarget() == null || !inList(load)) {
					return null;
				}
				accesses.loads.add(load);
			}
		}
		return accesses;
	}

	/** Returns whether every use of the copy is an element load or the whole-array copy out. */
	private static boolean onlyElementUses(Var local) {
		// any other use of the copy (passed whole, assigned whole) and the forward is not exact
		for (Use use : local.getUses()) {
			EObject cter = use.eContainer();
			if (cter instanceof InstLoad) {
				continue; // an element load, collected above
			}
			if (cter instanceof ExprVar && cter.eContainer() instanceof InstStore
					&& ((InstStore) cter.eContainer()).getIndexes().isEmpty()) {
				continue; // the copy out
			}
			return false;
		}
		return true;
	}

	/**
	 * Replaces each element store by three assignments to fresh locals (on, index, value) and returns those
	 * locals, {on, k, v} per store, in program order.
	 */
	private List<Var[]> recordStores(Procedure procedure, Var local, List<InstStore> stores) {
		Type element = ((TypeArray) local.getType()).getElementType();
		List<Var[]> forwards = new ArrayList<>();
		BlockBasic first = procedure.getFirst();
		int n = 0;
		for (InstStore store : stores) {
			String base = "fwd_" + local.getName() + "_" + n++;
			Expression index = store.getIndexes().get(0);
			Var on = ir.newTempLocalVariable(procedure, ir.createTypeBool(), base + "_on");
			Var k = ir.newTempLocalVariable(procedure, typeOf(index), base + "_k");
			Var v = ir.newTempLocalVariable(procedure, EcoreUtil.copy(element), base + "_v");
			first.getInstructions().add(0, ir.createInstAssign(on, ir.createExprBool(false)));

			List<Instruction> list = EcoreHelper.getContainingList(store);
			int at = list.indexOf(store);
			InstAssign setK = ir.createInstAssign(k, index);
			InstAssign setV = ir.createInstAssign(v, store.getValue());
			InstAssign setOn = ir.createInstAssign(on, ir.createExprBool(true));
			for (InstAssign assign : new InstAssign[] { setK, setV, setOn }) {
				assign.setLineNumber(store.getLineNumber());
			}
			list.addAll(at, List.of(setK, setV, setOn));
			forwards.add(new Var[] { on, k, v });
			IrUtil.delete(store);
		}
		return forwards;
	}

	/** After each load, adds one {@code if (on && k == j) target = v;} per earlier store, oldest first. */
	private void forwardLoads(Procedure procedure, Var local, List<InstLoad> loads, List<Var[]> forwards,
			List<Integer> storeAt, List<Integer> loadAt) {
		for (int l = 0; l < loads.size(); l++) {
			InstLoad load = loads.get(l);
			List<Block> ifs = new ArrayList<>();
			Var j = null;
			for (int i = 0; i < forwards.size(); i++) {
				if (storeAt.get(i) > loadAt.get(l)) {
					continue; // a store after this load does not reach it
				}
				if (j == null) {
					j = ir.newTempLocalVariable(procedure, typeOf(load.getIndexes().get(0)),
							"fwd_" + local.getName() + "_j");
				}
				Var[] f = forwards.get(i);
				Expression hit = ir.createExprBinary(ir.createExprVar(f[0]), OpBinary.LOGIC_AND,
						ir.createExprBinary(ir.createExprVar(f[1]), OpBinary.EQ, ir.createExprVar(j)));
				ifs.add(forwardIf(load, hit, f[2]));
			}
			if (ifs.isEmpty()) {
				continue;
			}
			splitAfterLoad(load, j, ifs);
		}
	}

	/** Puts the index copy {@code j} before {@code load} and the {@code ifs} after it, splitting its block. */
	private static void splitAfterLoad(InstLoad load, Var j, List<Block> ifs) {
		BlockBasic block = (BlockBasic) load.eContainer();
		List<Instruction> rest = block.getInstructions();
		// the index as it is when the load runs (the load's target may be part of it)
		InstAssign setJ = ir.createInstAssign(j, IrUtil.copy(load.getIndexes().get(0)));
		setJ.setLineNumber(load.getLineNumber());
		rest.add(rest.indexOf(load), setJ);

		// split the block after the load: the block, the ifs, then the rest of the block
		BlockBasic after = ir.createBlockBasic();
		after.getInstructions().addAll(new ArrayList<>(rest.subList(rest.indexOf(load) + 1, rest.size())));
		List<Block> blocks = EcoreHelper.getContainingList(block);
		int pos = blocks.indexOf(block);
		blocks.addAll(pos + 1, ifs);
		blocks.add(pos + 1 + ifs.size(), after);
	}

	/** Returns {@code if (cond) <load's target> = value;} as an IR block. */
	private static BlockIf forwardIf(InstLoad load, Expression cond, Var value) {
		BlockIf blockIf = ir.createBlockIf();
		blockIf.setJoinBlock(ir.createBlockBasic());
		blockIf.setLineNumber(load.getLineNumber());
		blockIf.setCondition(cond);
		BlockBasic then = ir.createBlockBasic();
		InstAssign assign = ir.createInstAssign(load.getTarget().getVariable(), ir.createExprVar(value));
		assign.setLineNumber(load.getLineNumber());
		then.add(assign);
		blockIf.getThenBlocks().add(then);
		return blockIf;
	}

	/** Instructions in PROGRAM order: then, else, join. (EMF's own order is alphabetical.) */
	private static void flatten(List<Block> blocks, List<Instruction> order) {
		for (Block block : blocks) {
			if (block instanceof BlockBasic) {
				order.addAll(((BlockBasic) block).getInstructions());
			} else if (block instanceof BlockIf) {
				BlockIf blockIf = (BlockIf) block;
				flatten(blockIf.getThenBlocks(), order);
				flatten(blockIf.getElseBlocks(), order);
				if (blockIf.getJoinBlock() != null) {
					order.addAll(blockIf.getJoinBlock().getInstructions());
				}
			} else if (block instanceof BlockWhile) {
				BlockWhile blockWhile = (BlockWhile) block;
				if (blockWhile.getJoinBlock() != null) {
					order.addAll(blockWhile.getJoinBlock().getInstructions());
				}
				flatten(blockWhile.getBlocks(), order);
			}
		}
	}

	/** True if {@code load} sits in a basic block that is an element of a block list (not a join). */
	private static boolean inList(InstLoad load) {
		EObject block = load.eContainer();
		return block instanceof BlockBasic && block.eContainingFeature() != null
				&& block.eContainingFeature().isMany();
	}

	/** The type of an index expression, for the local that holds it (a 32-bit int if unknown). */
	private static Type typeOf(Expression expr) {
		Type type = TypeUtil.getType(expr);
		return type == null ? ir.createTypeInt(32, true) : EcoreUtil.copy(type);
	}

	private static boolean inLoop(EObject object) {
		for (EObject e = object.eContainer(); e != null; e = e.eContainer()) {
			if (e instanceof BlockWhile) {
				return true;
			}
			if (e instanceof Procedure) {
				return false;
			}
		}
		return false;
	}

}
