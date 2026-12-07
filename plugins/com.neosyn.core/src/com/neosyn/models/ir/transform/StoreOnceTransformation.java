/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.transform;

import static com.neosyn.models.util.SwitchUtil.DONE;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com.google.common.collect.HashMultiset;
import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;
import com.google.common.collect.Multiset;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.Void;

/**
 * This class defines an actor transformation that transforms code so that at most it contains at
 * most one store per variable per cycle.
 * 
 */
public class StoreOnceTransformation extends AbstractIrVisitor {

	/**
	 * This class updates loads and stores. Loads of scalars are removed, stores of scalars that
	 * need to be transformed are replaced by assigns. Loads/stores of arrays that need to be
	 * transformed are updated to use a local copy of the array.
	 * 
	 */
	private class LoadStoreUpdater extends AbstractIrVisitor {

		private final Map<Var, Var> localMap;

		public LoadStoreUpdater(Map<Var, Var> localMap) {
			this.localMap = localMap;
		}

		@Override
		public Void caseInstLoad(InstLoad load) {
			Var global = load.getSource().getVariable();
			if (load.getIndexes().isEmpty()) {
				delete(load);
			} else if (needTransformation(global)) {
				// replace global array by local array
				Var local = localMap.get(global);
				load.getSource().setVariable(local);
			}

			return DONE;
		}

		@Override
		public Void caseInstStore(InstStore store) {
			Var global = store.getTarget().getVariable();
			if (needTransformation(global)) {
				Var local = localMap.get(global);
				if (store.getIndexes().isEmpty()) {
					// replace store by assign (removes store from parent block in the process)
					InstAssign assign = ir.createInstAssign(local, store.getValue());
					replace(store, assign);

					// remove this store from global's defs
					store.getTarget().setVariable(null);
				} else {
					// replace global array by local array
					store.getTarget().setVariable(local);
				}
			}

			return DONE;
		}
	}

	/**
	 * This class fills the multiLocalMap table, which maps from each global variable to the local
	 * variables that loads it.
	 * 
	 */
	private class MapFiller extends AbstractIrVisitor {

		/**
		 * mapping from global variable to the local variables that loads it
		 */
		private final Multimap<Var, Var> multiLocalMap;

		public MapFiller() {
			multiLocalMap = LinkedHashMultimap.create();
		}

		@Override
		public Void caseInstLoad(InstLoad load) {
			if (load.getIndexes().isEmpty()) {
				Var global = load.getSource().getVariable();
				Var local = load.getTarget().getVariable();

				// registers mapping of scalar variable
				multiLocalMap.put(global, local);
			}

			return DONE;
		}

		@Override
		public Void caseInstStore(InstStore store) {
			Var global = store.getTarget().getVariable();
			if (needTransformation(global)) {
				if (!multiLocalMap.containsKey(global)) {
					// adds new local variable
					String name = "local_" + global.getName();
					Var local = ir.newTempLocalVariable(procedure, global.getType(), name);
					multiLocalMap.put(global, local);
				}
			}

			return DONE;
		}

		/**
		 * Returns the multi map from global variable to local variables.
		 * 
		 * @return the multi map from global variable to local variables
		 */
		public Multimap<Var, Var> getMultiLocalMap() {
			return multiLocalMap;
		}

	}

	/**
	 * This class counts the number of Load/Store of each global variable.
	 * 
	 */
	private class UseCounter extends AbstractIrVisitor {

		@Override
		public Void caseInstLoad(InstLoad load) {
			loaded.add(load.getSource().getVariable());
			if (!load.getIndexes().isEmpty()) {
				accesses.put(load.getSource().getVariable(), load);
			}
			return DONE;
		}

		@Override
		public Void caseInstStore(InstStore store) {
			Var var = store.getTarget().getVariable();
			stored.add(var);
			if (!store.getIndexes().isEmpty()) {
				accesses.put(var, store);
				if (isInLoop(store)) {
					storedInLoop.add(var);
				}
			}
			// Stores inside loops execute multiple times — count them as 2 so the
			// array gets the local-copy transformation. Without this, a shift loop
			// followed by a load on the same array would read stale values from the
			// non-blocking writes that haven't taken effect yet.
			if (isInLoop(store)) {
				stored.add(var);
			}
			return DONE;
		}

		private boolean isInLoop(InstStore store) {
			org.eclipse.emf.ecore.EObject obj = store.eContainer();
			while (obj != null) {
				if (obj instanceof BlockWhile) {
					return true;
				}
				obj = obj.eContainer();
			}
			return false;
		}

	}

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/**
	 * mapping from global variable to the number of times it is loaded
	 */
	private Multiset<Var> loaded;

	/**
	 * mapping from global variable to the number of times it is stored
	 */
	private Multiset<Var> stored;

	/** Every indexed load and store of each array, in visit order (path-sensitive mode only). */
	private Multimap<Var, com.neosyn.models.ir.Instruction> accesses;

	/** Arrays stored inside a loop: the body repeats, so any access after it may see the store. */
	private java.util.Set<Var> storedInLoop;

	/**
	 * When true (the HDL pipelines), an array gets its whole local copy only if a store can be
	 * followed IN THE SAME CYCLE ON THE SAME PATH by another access to it -- see
	 * {@link #storeFollowedByAccess}. The bytecode pipeline keeps the old rule.
	 */
	private final boolean pathSensitiveArrays;

	public StoreOnceTransformation() {
		this(false);
	}

	public StoreOnceTransformation(boolean pathSensitiveArrays) {
		this.pathSensitiveArrays = pathSensitiveArrays;
	}

	/**
	 * Adds load instructions at the beginning of the given procedure.
	 * 
	 * @param procedure
	 *            procedure
	 * @param localMap
	 *            map from global to local
	 */
	private void addLoads(Procedure procedure, Map<Var, Var> localMap) {
		List<Block> blocks = new ArrayList<>();
		for (Entry<Var, Var> entry : localMap.entrySet()) {
			Var global = entry.getKey();
			Var local = entry.getValue();
			BlockBasic basic = IrUtil.getLast(blocks);

			// A push output's flags (valid, last) are cleared at the start of EVERY cycle by the
			// HDL printers (resetPortFlags), so a path that does not write the port must leave 0
			// -- never the register's value from the previous cycle. Loading the register here
			// made a write on ONE arm of an if keep the valid up for a second cycle: a phantom
			// push the consumer took as a new value (T268, found by option B's merged actions).
			if (isPerCycleFlag(global)) {
				InstAssign assign = ir.createInstAssign(local, ir.createExprBool(false));
				local.getDefs().remove(assign.getTarget());
				local.getDefs().add(0, assign.getTarget());
				basic.add(assign);
				continue;
			}

			// add def at the beginning of local's definitions
			Def def = ir.createDef();
			local.getDefs().add(0, def);

			// create load
			InstLoad load = ir.createInstLoad(def, global);
			basic.add(load);
		}

		// insert blocks at the beginning of the procedure
		procedure.getBlocks().addAll(0, blocks);
	}

	/**
	 * Adds Store instructions at the end of the given procedure. One Store is added for each global
	 * variable referenced in the localMap that needs to be transformed.
	 * 
	 * @param procedure
	 *            procedure
	 * @param localMap
	 *            map from global to local
	 * @see #needTransformation(Var)
	 */
	private void addStores(Procedure procedure, Map<Var, Var> localMap) {
		for (Entry<Var, Var> entry : localMap.entrySet()) {
			Var global = entry.getKey();
			Var local = entry.getValue();

			if (needTransformation(global)) {
				InstStore store = ir.createInstStore(global, ir.createExprVar(local));
				procedure.getLast().add(store);
			}
		}
	}

	@Override
	public Void caseProcedure(Procedure procedure) {
		loaded = HashMultiset.create();
		accesses = com.google.common.collect.ArrayListMultimap.create();
		storedInLoop = new java.util.HashSet<>();
		stored = HashMultiset.create();

		// computes loaded and stored multisets
		new UseCounter().doSwitch(procedure);

		// fills multimap
		MapFiller filler = new MapFiller();
		filler.doSwitch(procedure);

		// removes duplicate local variables
		Map<Var, Var> localMap = removeDuplicates(filler.getMultiLocalMap());

		// updates loads/stores
		new LoadStoreUpdater(localMap).doSwitch(procedure);

		if (!localMap.isEmpty()) {
			// if there are at least one local mapping
			// add loads at the beginning of the procedure
			addLoads(procedure, localMap);

			// and stores at the bottom of the procedure
			addStores(procedure, localMap);
		}

		return DONE;
	}

	/**
	 * True for a handshake/boundary flag of a push output (an output port with no ready input):
	 * the printers clear those to 0 at the start of every cycle, so that is their value on entry.
	 * A stream output's valid is HELD until taken, so its register value stays the entry value.
	 */
	private static boolean isPerCycleFlag(Var global) {
		if (!(global.eContainer() instanceof com.neosyn.models.dpn.Port)) {
			return false;
		}
		com.neosyn.models.dpn.Port port = (com.neosyn.models.dpn.Port) global.eContainer();
		return port.getDirection() == com.neosyn.models.dpn.Direction.OUTPUT
			&& port.getAdditionalOutputs().contains(global)
			&& port.getAdditionalInputs().isEmpty();
	}

	/**
	 * Returns <code>true</code> if Load/Store of the given variable should be transformed.
	 * 
	 * @param global
	 *            a global variable
	 * @return <code>true</code> if a transformation is needed
	 */
	private boolean needTransformation(Var global) {
		int numLoads = loaded.count(global);
		int numStores = stored.count(global);

		if (global.getType().isArray() && pathSensitiveArrays) {
			// TRAPS T45: the copy (in at the top, out at the bottom, every element, every cycle) is
			// needed only when a non-blocking store would be read back -- or overwritten -- later in
			// the same cycle. A load and a store on the two arms of one `if` never both run: plain
			// non-blocking writes are exact there. Copying anyway put two 64K-element loops in each
			// merged action of an 8088 test fabric, and stops synthesis from inferring the RAM.
			return storedInLoop.contains(global) || storeFollowedByAccess(global);
		}
		if (global.getType().isArray()) {
			// Local copy needed when:
			// 1. Multiple stores (shift + enqueue pattern), OR
			// 2. At least one store AND one load in the same procedure.
			//    Non-blocking writes don't commit until end-of-cycle, so a
			//    blocking load in the same action reads stale values without
			//    the local-copy + write-forwarding transformation.
			return numStores >= 2 || (numStores > 0 && numLoads > 0);
		}

		// For scalars: transform if loaded+stored, or stored at least twice.
		// We replace multiple stores to scalars by multiple assigns + 1 store
		// this way the assigns may be inlined by the code cleaner
		return numStores > 0 && numLoads > 0 || numStores >= 2;
	}

	/** True if some store of {@code array} can be followed, on a path that runs both, by another access. */
	private boolean storeFollowedByAccess(Var array) {
		java.util.Collection<com.neosyn.models.ir.Instruction> all = accesses.get(array);
		for (com.neosyn.models.ir.Instruction a : all) {
			if (!(a instanceof InstStore)) {
				continue;
			}
			for (com.neosyn.models.ir.Instruction b : all) {
				if (a != b && precedesOnAPath(a, b)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Whether {@code a} runs before {@code b} on some path through the procedure. False when they
	 * sit on different arms of one BlockIf (then vs else). Anything this does not recognise --
	 * a join block, a condition -- answers true: the copy is always correct, only slower.
	 * (Also used by ArrayWritePort: two stores no path runs both are one write a cycle.)
	 */
	public static boolean precedesOnAPath(org.eclipse.emf.ecore.EObject a, org.eclipse.emf.ecore.EObject b) {
		List<org.eclipse.emf.ecore.EObject> ca = chain(a), cb = chain(b);
		int k = 0;
		while (k < ca.size() && k < cb.size() && ca.get(k) == cb.get(k)) {
			k++;
		}
		if (k == 0 || k >= ca.size() || k >= cb.size()) {
			return true;
		}
		org.eclipse.emf.ecore.EObject parent = ca.get(k - 1), xa = ca.get(k), xb = cb.get(k);
		org.eclipse.emf.ecore.EStructuralFeature fa = xa.eContainingFeature(), fb = xb.eContainingFeature();
		if (parent instanceof com.neosyn.models.ir.BlockIf && fa != fb) {
			String na = fa.getName(), nb = fb.getName();
			boolean arms = ("thenBlocks".equals(na) && "elseBlocks".equals(nb))
					|| ("elseBlocks".equals(na) && "thenBlocks".equals(nb));
			return !arms; // then vs else: never both; anything else (join): be safe
		}
		if (fa != fb || !fa.isMany()) {
			return true;
		}
		List<?> list = (List<?>) parent.eGet(fa);
		return list.indexOf(xa) < list.indexOf(xb);
	}

	/** {@code o} and its containers, outermost first. */
	private static List<org.eclipse.emf.ecore.EObject> chain(org.eclipse.emf.ecore.EObject o) {
		List<org.eclipse.emf.ecore.EObject> c = new ArrayList<>();
		for (org.eclipse.emf.ecore.EObject e = o; e != null; e = e.eContainer()) {
			c.add(0, e);
		}
		return c;
	}

	/**
	 * Creates a new map where there is exactly one mapping from each global to a local variable
	 * (which is why it's called removeDuplicates). The given multi map may have several local
	 * variables associated with any given global scalar variable because it may be loaded more than
	 * once.
	 * 
	 * @param multiMap
	 * @return
	 */
	private Map<Var, Var> removeDuplicates(Multimap<Var, Var> multiMap) {
		Map<Var, Var> localMap = new LinkedHashMap<Var, Var>();
		for (Var global : multiMap.keySet()) {
			Iterator<Var> it = multiMap.get(global).iterator();
			if (!it.hasNext()) {
				continue;
			}

			Var local = it.next();
			while (it.hasNext()) {
				Var duplicate = it.next();
				for (Def def : new ArrayList<>(duplicate.getDefs())) {
					def.setVariable(local);
				}

				for (Use use : new ArrayList<>(duplicate.getUses())) {
					use.setVariable(local);
				}

				// just remove from container
				EcoreUtil.remove(duplicate);
			}

			localMap.put(global, local);
		}
		return localMap;
	}

}
