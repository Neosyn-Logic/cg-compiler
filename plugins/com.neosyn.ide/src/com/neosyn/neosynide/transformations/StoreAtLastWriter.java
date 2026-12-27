/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import static com.neosyn.models.util.SwitchUtil.DONE;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.neosyn.core.IProperties;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DpnPackage;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;

/**
 * Writes a state variable's next value in the branch that computes it; a branch that keeps the
 * value writes nothing. This makes the generated HDL read like the source. For example:
 *
 * <pre>
 * if (up) begin next_level = level + 3'h1; end else begin next_level = level; end
 * level &lt;= next_level;
 * </pre>
 *
 * <p>The pair becomes {@code if (up) begin level <= level + 3'h1; end}. Verilog pipeline only, on
 * the clocked body of an action (printed with {@code <=}), right after {@link CopyCoalescer}.
 *
 * <p>Exact, for a store {@code x <= t;} when all of these hold:
 * <ul>
 * <li>{@code x} is a scalar state variable or port, and this is the procedure's only store to it;
 * so no other write to {@code x} in this body can come between a moved write and the old one;</li>
 * <li>{@code t} is a scalar local of the procedure (not a parameter) of {@code x}'s type, and this
 * store is its only read;</li>
 * <li>every definition of {@code t} is an assignment, or a load of a scalar variable, and lies in
 * the statements before the store in the store's own list; no loop there;</li>
 * <li>{@code t} is defined <em>exactly once on every path</em> through those statements. So each
 * path writes {@code x} once with the value the store would have written, at a point where the
 * value is the same: a non-blocking write is seen by no read of the same cycle, wherever it is;</li>
 * <li>a definition {@code t = x} (the branch keeps the value) is deleted, never printed as
 * {@code x <= x}: the register holds by itself. That needs that nothing else in the clocked
 * process writes {@code x} before the body, so {@code x} is not one of the signals the printer
 * gives a default there (a port's {@code valid}, a RAM write port's {@code we}, the stall flag, a
 * skid buffer's registers);</li>
 * <li>no deleted statement carries a source comment;</li>
 * <li>the body does not both store into and load from one state array: the printer forwards such a
 * store to the load until the next scalar store or load, and a write added or a load deleted
 * between them would change what the load reads.</li>
 * </ul>
 *
 * <p>An {@code if} left with nothing in either arm goes when it has no comment of its own (its
 * condition is an expression: no side effect).
 */
public class StoreAtLastWriter extends AbstractIrVisitor {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/** What one scan of an action body finds: its stores, per-variable store counts and the state arrays it touches. */
	private static final class BodyScan {
		final List<InstStore> stores = new ArrayList<>();
		final Map<Var, Integer> count = new HashMap<>();
		final Set<Var> arraysStored = new HashSet<>();
		final Set<Var> arraysLoaded = new HashSet<>();

		BodyScan(Procedure procedure) {
			for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
				EObject o = it.next();
				if (o instanceof InstStore store) {
					noteStore(store);
				} else if (o instanceof InstLoad load && !load.getIndexes().isEmpty()) {
					arraysLoaded.add(load.getSource().getVariable());
				}
				if (o instanceof Instruction) {
					it.prune();
				}
			}
		}

		private void noteStore(InstStore store) {
			stores.add(store);
			count.merge(store.getTarget().getVariable(), 1, Integer::sum);
			if (!store.getIndexes().isEmpty() && !store.getTarget().getVariable().isLocal()) {
				arraysStored.add(store.getTarget().getVariable());
			}
		}

		/** Whether the body both stores into and loads from one state array. */
		boolean storesAndLoadsAnArray() {
			Set<Var> both = new HashSet<>(arraysStored);
			both.retainAll(arraysLoaded);
			return !both.isEmpty();
		}
	}

	@Override
	public Void caseProcedure(Procedure procedure) {
		if (procedure == null || procedure.eContainingFeature() != DpnPackage.Literals.ACTION__BODY) {
			return DONE;
		}
		Actor actor = EcoreHelper.getContainerOfType(procedure, Actor.class);
		if (actor == null || clocks(actor) == 0) {
			return DONE;
		}

		// The printer forwards a (non-blocking) state array store to a later load of the same
		// array, until the next scalar store or load (the Verilog printer's write-forwarding): a
		// store added or a load deleted between the two would change what the load reads.
		BodyScan scan = new BodyScan(procedure);
		if (scan.storesAndLoadsAnArray()) {
			return DONE;
		}

		Set<Var> defaulted = null;
		Set<BlockIf> touched = new HashSet<>();
		for (InstStore store : scan.stores) {
			Var x = store.getTarget().getVariable();
			if (!isSinkCandidate(store, x, scan.count)) {
				continue;
			}
			if (defaulted == null) {
				defaulted = defaulted(actor);
			}
			sink(procedure, actor, store, x, defaulted.contains(x), touched);
		}

		for (BlockIf block : touched) {
			pruneEmpty(actor, block);
		}
		return DONE;
	}

	/** A store of a local copied into the only scalar store of a state variable or port. */
	private static boolean isSinkCandidate(InstStore store, Var x, Map<Var, Integer> count) {
		if (x == null || x.isLocal() || !store.getIndexes().isEmpty() || count.get(x) != 1) {
			return false;
		}
		return store.getValue() instanceof ExprVar && scalar(x.getType());
	}

	private static int clocks(Actor actor) {
		if (actor.getProperties() == null) {
			return 0;
		}
		JsonArray clocks = actor.getProperties().getAsJsonArray(IProperties.PROP_CLOCKS);
		return clocks == null ? 0 : clocks.size();
	}

	private static boolean scalar(Type t) {
		return t instanceof TypeInt || t.isBool();
	}

	private static boolean sameType(Type t1, Type t2) {
		if (t1.isBool() && t2.isBool()) {
			return true;
		}
		if (t1 instanceof TypeInt && t2 instanceof TypeInt) {
			TypeInt i1 = (TypeInt) t1;
			TypeInt i2 = (TypeInt) t2;
			return i1.getSize() == i2.getSize() && i1.isSigned() == i2.isSigned();
		}
		return false;
	}

	/**
	 * The variables the clocked process may write before an action's body: each port's additional
	 * outputs (its {@code valid}, defaulted to 0 or held), a RAM write port's signals, and, by name,
	 * those later passes create (the stall flag, skid-buffer registers).
	 */
	private static Set<Var> defaulted(Actor actor) {
		Set<Var> vars = new HashSet<>();
		Set<String> names = new HashSet<>();
		List<Port> ports = new ArrayList<>(actor.getInputs());
		ports.addAll(actor.getOutputs());
		for (Port port : ports) {
			vars.addAll(port.getAdditionalOutputs());
			vars.addAll(port.getAdditionalInputs());
			for (Var v : port.getAdditionalOutputs()) {
				names.add(v.getName());
			}
		}
		for (ArrayWritePort.RamPort ram : ArrayWritePort.ports(actor)) {
			vars.add(ram.we);
			vars.add(ram.waddr);
			vars.add(ram.wdata);
		}
		for (Var v : actor.getVariables()) {
			String n = v.getName();
			if (n != null && (names.contains(n) || "stall".equals(n) || n.startsWith("internal_"))) {
				vars.add(v);
			}
		}
		return vars;
	}

	/**
	 * Moves the write of {@code x} into the branches that define the local {@code t} stored at
	 * {@code store}, when the conditions in the class comment hold; otherwise leaves the body alone.
	 */
	private void sink(Procedure procedure, Actor actor, InstStore store, Var x, boolean defaulted,
			Set<BlockIf> touched) {
		Var t = ((ExprVar) store.getValue()).getUse().getVariable();
		if (!isSinkableLocal(procedure, store, x, t)) {
			return;
		}

		BlockBasic bb = (BlockBasic) store.eContainer();
		int at = bb.getInstructions().indexOf(store);
		List<Block> list = EcoreHelper.getContainingList(bb);
		int p = list == null ? -1 : list.indexOf(bb);
		if (p < 0) {
			return;
		}

		List<Instruction> defs = definitionsBefore(t, list, p, bb, at);
		if (defs == null || !definedOncePerPath(t, list, p, bb, at)) {
			return;
		}
		if (!deletionsAreSafe(actor, store, x, defaulted, defs)) {
			return;
		}

		for (Instruction def : defs) {
			recordEnclosingIfs(def, procedure, touched);
			moveWrite(def, x);
		}
		IrUtil.delete(store);
		procedure.getLocals().remove(t);
	}

	/** {@code t} is a local of {@code x}'s type whose only read is {@code store}. */
	private static boolean isSinkableLocal(Procedure procedure, InstStore store, Var x, Var t) {
		if (t == null || !procedure.getLocals().contains(t) || !scalar(t.getType())) {
			return false;
		}
		boolean readOnlyHere = t.getUses().size() == 1 && !t.getDefs().isEmpty();
		return readOnlyHere && sameType(t.getType(), x.getType()) && store.eContainer() instanceof BlockBasic;
	}

	/** The definitions of {@code t}, or null when one is not a plain assignment/load or lies after the store. */
	private static List<Instruction> definitionsBefore(Var t, List<Block> list, int p, BlockBasic bb, int at) {
		List<Instruction> defs = new ArrayList<>();
		for (Def def : t.getDefs()) {
			EObject inst = def.eContainer();
			if (!(inst instanceof Instruction) || !inRegion(inst, list, p, bb, at)) {
				return null;
			}
			if (inst instanceof InstAssign || isScalarLoad(inst)) {
				defs.add((Instruction) inst);
			} else {
				return null;
			}
		}
		return defs;
	}

	private static boolean isScalarLoad(EObject inst) {
		return inst instanceof InstLoad load && load.getIndexes().isEmpty()
				&& !load.getSource().getVariable().getType().isArray();
	}

	/** No loop in the region, and exactly one definition of {@code t} on every path through it. */
	private static boolean definedOncePerPath(Var t, List<Block> list, int p, BlockBasic bb, int at) {
		int min = 0;
		int max = 0;
		for (int i = 0; i < p; i++) {
			int[] n = paths(list.get(i), t);
			if (n == null) {
				return false;
			}
			min += n[0];
			max += n[1];
		}
		for (int i = 0; i < at; i++) {
			int n = defines(bb.getInstructions().get(i), t);
			min += n;
			max += n;
		}
		return min == 1 && max == 1;
	}

	/** A kept value is deleted only when nothing else in the process writes x first, and no comment is lost. */
	private static boolean deletionsAreSafe(Actor actor, InstStore store, Var x, boolean defaulted,
			List<Instruction> defs) {
		for (Instruction def : defs) {
			if (holds(def, x) && defaulted) {
				return false;
			}
		}
		if (hasComments(actor, store.getLineNumber())) {
			return false;
		}
		for (Instruction def : defs) {
			if (holds(def, x) && hasComments(actor, def.getLineNumber())) {
				return false;
			}
		}
		return true;
	}

	/** Remembers the ifs around {@code def}: they may be left empty. */
	private static void recordEnclosingIfs(Instruction def, Procedure procedure, Set<BlockIf> touched) {
		for (EObject c = def.eContainer(); c != null && c != procedure; c = c.eContainer()) {
			if (c instanceof BlockIf) {
				touched.add((BlockIf) c);
			}
		}
	}

	/** Replaces the definition of the local by a write of {@code x}, or deletes it when it only keeps x's value. */
	private static void moveWrite(Instruction def, Var x) {
		if (holds(def, x)) {
			IrUtil.delete(def);
			return;
		}

		Expression value;
		if (def instanceof InstAssign) {
			value = ((InstAssign) def).getValue();
		} else {
			value = ir.createExprVar(((InstLoad) def).getSource().getVariable());
		}
		InstStore write = ir.createInstStore(def.getLineNumber(), x, value);
		BlockBasic owner = (BlockBasic) def.eContainer();
		owner.getInstructions().add(owner.getInstructions().indexOf(def), write);
		IrUtil.delete(def);
	}

	/** {@code t = x}: the definition keeps x's value. */
	private static boolean holds(Instruction def, Var x) {
		if (def instanceof InstLoad) {
			return ((InstLoad) def).getSource().getVariable() == x;
		}
		Expression value = ((InstAssign) def).getValue();
		return value instanceof ExprVar && ((ExprVar) value).getUse().getVariable() == x;
	}

	/** Whether {@code inst} lies before the store: in an earlier block of {@code list}, or earlier in {@code bb}. */
	private static boolean inRegion(EObject inst, List<Block> list, int p, BlockBasic bb, int at) {
		EObject child = inst;
		EObject parent = inst.eContainer();
		while (parent != null) {
			if (parent == bb) {
				int i = bb.getInstructions().indexOf(child);
				return i >= 0 && i < at;
			}
			if (child instanceof Block && list.contains(child)) {
				return list.indexOf(child) < p;
			}
			child = parent;
			parent = parent.eContainer();
		}
		return false;
	}

	private static int defines(Instruction inst, Var t) {
		int n = 0;
		for (EObject c : inst.eContents()) {
			if (c instanceof Def && ((Def) c).getVariable() == t) {
				n++;
			}
		}
		return n;
	}

	/** The least and the most definitions of {@code t} on a path through {@code block}; null with a loop. */
	private static int[] paths(Block block, Var t) {
		if (block instanceof BlockBasic) {
			int n = 0;
			for (Instruction inst : ((BlockBasic) block).getInstructions()) {
				n += defines(inst, t);
			}
			return new int[] { n, n };
		}
		if (block instanceof BlockIf) {
			BlockIf b = (BlockIf) block;
			int[] th = pathsOfList(b.getThenBlocks(), t);
			int[] el = pathsOfList(b.getElseBlocks(), t);
			int[] jn = b.getJoinBlock() == null ? new int[] { 0, 0 } : paths(b.getJoinBlock(), t);
			if (th == null || el == null || jn == null) {
				return null;
			}
			return new int[] { Math.min(th[0], el[0]) + jn[0], Math.max(th[1], el[1]) + jn[1] };
		}
		return null; // a loop
	}

	private static int[] pathsOfList(List<Block> blocks, Var t) {
		int min = 0;
		int max = 0;
		for (Block block : blocks) {
			int[] n = paths(block, t);
			if (n == null) {
				return null;
			}
			min += n[0];
			max += n[1];
		}
		return new int[] { min, max };
	}

	private static boolean hasComments(Actor actor, int line) {
		if (line <= 0 || actor.getProperties() == null) {
			return false;
		}
		JsonObject comments = actor.getProperties().getAsJsonObject(IProperties.PROP_COMMENTS);
		if (comments == null) {
			return false;
		}
		JsonArray lines = comments.getAsJsonArray(String.valueOf(line));
		return lines != null && lines.size() != 0;
	}

	/** Deletes {@code block} and then its enclosing ifs while they hold nothing; stops at a comment. */
	private static void pruneEmpty(Actor actor, BlockIf block) {
		BlockIf cur = block;
		while (cur != null && cur.eContainer() != null && empty(cur) && !hasComments(actor, cur.getLineNumber())) {
			EObject parent = cur.eContainer();
			IrUtil.delete(cur);
			cur = parent instanceof BlockIf ? (BlockIf) parent : null;
		}
	}

	private static boolean empty(Block block) {
		if (block instanceof BlockBasic) {
			return ((BlockBasic) block).getInstructions().isEmpty();
		}
		if (block instanceof BlockIf) {
			BlockIf b = (BlockIf) block;
			return emptyList(b.getThenBlocks()) && emptyList(b.getElseBlocks())
					&& (b.getJoinBlock() == null || empty(b.getJoinBlock()));
		}
		return false;
	}

	private static boolean emptyList(List<Block> blocks) {
		for (Block block : blocks) {
			if (!empty(block)) {
				return false;
			}
		}
		return true;
	}
}
