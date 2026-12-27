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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com.neosyn.models.dpn.DpnPackage;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;

/**
 * Merges the copy-only temporaries that leaving SSA leaves behind, and names the one that holds a
 * state variable's next value {@code next_<var>} (HDL readability).
 *
 * <p>{@code PhiRemoval} turns each phi into one copy per arm, so a chain of nested {@code if}s
 * reads
 *
 * <pre>
 * if (...) begin counter_0_5 = counter - 2'h1; end else begin counter_0_5 = counter; end
 * counter_0_3 = counter_0_5;
 * ...
 * counter &lt;= counter_0_3;
 * </pre>
 *
 * and becomes {@code next_counter = counter - 2'h1; ... next_counter = counter; ... counter <= next_counter;}.
 *
 * <p><b>Merge</b> -- a copy {@code a = b;} goes, and every definition of {@code b} defines
 * {@code a} instead, when all of these hold (the copy is then {@code a = a;}, so dropping it
 * changes no value on any path):
 * <ul>
 * <li>{@code a} and {@code b} are two scalar locals of this procedure, of the same type (bool, or
 * int of the same width and signedness), neither a parameter, and every reference to either is
 * inside the procedure;</li>
 * <li>the copy is the compiler's (line 0: no source line, no comment to carry) and the only read of
 * {@code b};</li>
 * <li>every definition of {@code b} is a whole-value one (assign, load, call target, or a store
 * without an index) and lies in the <em>region</em>: the statements of the copy's own list before
 * it;</li>
 * <li>{@code b} is assigned on every path through the region (an {@code if} counts when both its
 * arms assign it; a loop never counts) -- else the copy could read the value {@code b} kept from
 * an earlier activation, which a renamed {@code a} would not;</li>
 * <li>{@code a} is neither read nor written anywhere in the region, so its old value is dead from
 * the first definition of {@code b} to the copy.</li>
 * </ul>
 *
 * <p><b>Rename</b> -- a local {@code t} named after a state variable or port {@code x}
 * ({@code x_0_3}, {@code local_x_7}) that is the value of the procedure's only store to {@code x}
 * ({@code x <= t;}) is renamed {@code next_x}, when no name in the entity is {@code next_x} and no
 * port's name is a prefix of it followed by '_' (a port {@code next} has a companion {@code next_valid}), compared
 * without case (VHDL folds it); see {@link #entityWideLocals} for which locals count. A rename
 * changes no behaviour; a local an assert or print reads keeps its name (the message quotes it).
 *
 * <p>Runs right after {@code SSAVariableRenamer}, before the type adapters: later passes see fewer
 * locals, and {@code ResizeExtractor} collects names after this, so its temporaries step over
 * {@code next_x}. Schedulers (guards) are left alone.
 */
public class CopyCoalescer extends AbstractIrVisitor {

	/**
	 * Whether a local's name must be unique in the whole entity. VHDL: every action's locals are
	 * variables of ONE process, and two of the same name and type are one variable
	 * (VhdlGeneratorUtil.computeVarMap), so a {@code next_x} in two actions would share it. Verilog:
	 * each action body declares its locals in its own named block, so only this procedure's locals
	 * and the module's own names (ports, state, functions, states) count.
	 */
	private final boolean entityWideLocals;

	public CopyCoalescer(boolean entityWideLocals) {
		this(entityWideLocals, false);
	}

	/**
	 * With {@code namesOnly}, only names next values ({@code next_<register>}, merging the copies
	 * of branches that never run together): run again after StoreAtLastWriter, which moves a
	 * register's write into each branch that computes it.
	 */
	public CopyCoalescer(boolean entityWideLocals, boolean namesOnly) {
		this(entityWideLocals, namesOnly, false);
	}

	/**
	 * With {@code mergeVersions} too, versions of one variable that follow each other share it (see
	 * mergeSequentialVersions). Run it after the passes that fold a once-read temporary into where it
	 * is read: a merged temporary is read more than once, and stays.
	 */
	public CopyCoalescer(boolean entityWideLocals, boolean namesOnly, boolean mergeVersions) {
		this.entityWideLocals = entityWideLocals;
		this.namesOnly = namesOnly;
		this.mergeVersions = mergeVersions;
	}

	private final boolean namesOnly;

	private final boolean mergeVersions;

	@Override
	public Void caseProcedure(Procedure procedure) {
		if (procedure == null || procedure.eContainingFeature() == DpnPackage.Literals.ACTION__SCHEDULER) {
			return DONE;
		}
		if (namesOnly) {
			renameNextValues(procedure);
			if (mergeVersions) {
				mergeSequentialVersions(procedure);
			}
			plainNames(procedure);
			return DONE;
		}
		boolean changed = true;
		while (changed) {
			changed = false;
			for (InstAssign copy : copies(procedure)) {
				// a copy an earlier merge in this sweep deleted is no longer in the procedure
				if (EcoreUtil.isAncestor(procedure, copy) && merge(procedure, copy)) {
					changed = true;
				}
			}
		}
		renameNextValues(procedure);
		return DONE;
	}

	private static List<InstAssign> copies(Procedure procedure) {
		List<InstAssign> copies = new ArrayList<>();
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof InstAssign && ((InstAssign) o).getValue() instanceof ExprVar) {
				copies.add((InstAssign) o);
			}
			if (o instanceof Instruction) {
				it.prune();
			}
		}
		return copies;
	}

	private static boolean merge(Procedure procedure, InstAssign copy) {
		Var a = copy.getTarget().getVariable();
		Var b = ((ExprVar) copy.getValue()).getUse().getVariable();
		if (a == null || b == null || a == b || copy.getLineNumber() > 0 || !(copy.eContainer() instanceof BlockBasic)
				|| !plainLocal(procedure, a) || !plainLocal(procedure, b) || !sameType(a.getType(), b.getType())) {
			return false;
		}
		if (b.getUses().size() != 1 || b.getUses().get(0).eContainer() != copy.getValue()) {
			return false;
		}
		BlockBasic bb = (BlockBasic) copy.eContainer();
		int at = bb.getInstructions().indexOf(copy);
		List<Block> list = EcoreHelper.getContainingList(bb);
		int p = list.indexOf(bb);
		if (p < 0) {
			return false;
		}

		// every definition of b: whole-value, and in the region; the region starts at the earliest
		int start = p;
		for (Def def : b.getDefs()) {
			if (!wholeValue(def)) {
				return false;
			}
			int where = regionIndex(def, list, p, bb, at);
			if (where < 0) {
				return false;
			}
			start = Math.min(start, where);
		}
		if (b.getDefs().isEmpty()) {
			return false;
		}

		// a is not referenced in the region
		for (Use use : a.getUses()) {
			if (inRegion(use, list, start, p, bb, at)) {
				return false;
			}
		}
		for (Def def : a.getDefs()) {
			if (def != copy.getTarget() && inRegion(def, list, start, p, bb, at)) {
				return false;
			}
		}

		// b is assigned on every path through the region; no loop in it
		boolean assigned = false;
		for (int i = start; i <= p; i++) {
			Block block = list.get(i);
			if (block instanceof BlockWhile || containsWhile(block)) {
				return false;
			}
			if (i < p) {
				assigned |= assigns(block, b);
			}
		}
		for (int i = 0; i < at; i++) {
			assigned |= assigns(bb.getInstructions().get(i), b);
		}
		if (!assigned) {
			return false;
		}

		// rename every definition of b to a, drop the copy and b
		for (Def def : new ArrayList<>(b.getDefs())) {
			def.setVariable(a);
		}
		IrUtil.delete(copy);
		procedure.getLocals().remove(b);
		return true;
	}

	/** A local of this procedure (not a parameter), scalar, all of whose references are inside it. */
	private static boolean plainLocal(Procedure procedure, Var v) {
		if (!procedure.getLocals().contains(v)) {
			return false;
		}
		Type t = v.getType();
		if (!(t instanceof TypeInt) && !t.isBool()) {
			return false;
		}
		for (Use use : v.getUses()) {
			if (!EcoreUtil.isAncestor(procedure, use)) {
				return false;
			}
		}
		for (Def def : v.getDefs()) {
			if (!EcoreUtil.isAncestor(procedure, def)) {
				return false;
			}
		}
		return true;
	}

	private static boolean sameType(Type t1, Type t2) {
		if (t1.isBool() && t2.isBool()) {
			return true;
		}
		if (t1 instanceof TypeInt && t2 instanceof TypeInt) {
			TypeInt i1 = (TypeInt) t1, i2 = (TypeInt) t2;
			return i1.getSize() == i2.getSize() && i1.isSigned() == i2.isSigned();
		}
		return false;
	}

	private static boolean wholeValue(Def def) {
		EObject inst = def.eContainer();
		if (inst instanceof InstAssign || inst instanceof InstLoad || inst instanceof InstCall) {
			return true;
		}
		return inst instanceof InstStore && ((InstStore) inst).getIndexes().isEmpty();
	}

	/**
	 * Where {@code ref} lies relative to the copy: the index in {@code list} of the block holding it
	 * when that block is before {@code p}, or {@code p} itself when it is an instruction of
	 * {@code bb} before {@code at}; -1 anywhere else.
	 */
	private static int regionIndex(EObject ref, List<Block> list, int p, BlockBasic bb, int at) {
		EObject child = ref;
		EObject parent = ref.eContainer();
		while (parent != null) {
			if (parent == bb) {
				int i = bb.getInstructions().indexOf(child);
				return i >= 0 && i < at ? p : -1;
			}
			if (child instanceof Block && list.contains(child)) {
				int i = list.indexOf(child);
				return i < p ? i : -1;
			}
			child = parent;
			parent = parent.eContainer();
		}
		return -1;
	}

	private static boolean inRegion(EObject ref, List<Block> list, int start, int p, BlockBasic bb, int at) {
		int i = regionIndex(ref, list, p, bb, at);
		return i >= start;
	}

	private static boolean containsWhile(Block block) {
		for (TreeIterator<EObject> it = block.eAllContents(); it.hasNext();) {
			if (it.next() instanceof BlockWhile) {
				return true;
			}
		}
		return false;
	}

	/** Whether {@code b} is assigned (whole) on every path through {@code o}. */
	private static boolean assigns(EObject o, Var b) {
		if (o instanceof Instruction) {
			for (EObject c : o.eContents()) {
				if (c instanceof Def && ((Def) c).getVariable() == b) {
					return wholeValue((Def) c);
				}
			}
			return false;
		}
		if (o instanceof BlockBasic) {
			for (Instruction inst : ((BlockBasic) o).getInstructions()) {
				if (assigns(inst, b)) {
					return true;
				}
			}
			return false;
		}
		if (o instanceof BlockIf) {
			BlockIf block = (BlockIf) o;
			return assignsAll(block.getThenBlocks(), b) && assignsAll(block.getElseBlocks(), b)
					|| block.getJoinBlock() != null && assigns(block.getJoinBlock(), b);
		}
		return false;
	}

	private static boolean assignsAll(List<Block> blocks, Var b) {
		for (Block block : blocks) {
			if (assigns(block, b)) {
				return true;
			}
		}
		return false;
	}

	// ---------------------------------------------------------------- next_<var>

	private void renameNextValues(Procedure procedure) {
		Entity entity = EcoreHelper.getContainerOfType(procedure, Entity.class);
		if (entity == null) {
			return;
		}
		// the stores to each global, by target
		List<InstStore> stores = new ArrayList<>();
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof InstStore) {
				stores.add((InstStore) o);
			}
			if (o instanceof Instruction) {
				it.prune();
			}
		}
		mergeExclusiveNextValues(procedure, stores);
		Set<String> names = null;
		for (InstStore store : stores) {
			Var x = store.getTarget().getVariable();
			if (x == null || x.isLocal() || !store.getIndexes().isEmpty() || !(store.getValue() instanceof ExprVar)
					|| x.getName() == null || x.getName().startsWith("_") || x.getName().endsWith("_")) {
				continue;
			}
			Var t = ((ExprVar) store.getValue()).getUse().getVariable();
			if (t == null || !procedure.getLocals().contains(t) || t.getName() == null
					|| !Pattern.matches("(local_)?" + Pattern.quote(x.getName()) + "(_\\d+)+", t.getName())) {
				continue;
			}
			if (quoted(t)) {
				continue;
			}
			// every write of x is of t (one write, or the branches' copies merged above)
			boolean onlyT = true;
			for (InstStore other : stores) {
				if (other.getTarget().getVariable() == x && !(other.getValue() instanceof ExprVar
						&& ((ExprVar) other.getValue()).getUse().getVariable() == t)) {
					onlyT = false;
				}
			}
			if (!onlyT || !t.getName().matches(".*\\d")) {
				continue;
			}
			if (names == null) {
				names = namesOf(entity, entityWideLocals ? null : procedure);
			}
			String next = "next_" + x.getName();
			if (taken(names, entity, next)) {
				continue;
			}
			names.remove(t.getName().toLowerCase(Locale.ROOT));
			t.setName(next);
			names.add(next.toLowerCase(Locale.ROOT));
		}
	}

	// ---------------------------------------------------------------- versions in sequence

	/**
	 * The SSA form gives each write of a designer's variable its own version: {@code x_1 = a;
	 * x_2 = x_1 + 1; y = x_2;}. A person writes one variable, {@code x = a; x = x + 1; y = x;}.
	 * Versions of one name and one type are merged when, in program order, every write and read of
	 * one comes before the first of the next (the next one's first write may read it: {@code x = x
	 * + 1}). The code is loop-free here (a version used in a loop is left alone), so program order
	 * is an order of the paths: no path reads the earlier version after the later one is written.
	 *
	 * <p>Two references in opposite branches of one {@code if} are on no common path, so their
	 * program order does not matter: {@code if (s) g_3 = g_1 | F; else g_3 = g_1;} merges into
	 * {@code if (s) g = g | F;}, the copy {@code g = g;} the merge leaves in the else branch going
	 * (it changes no value). The check is pairwise: every reference of the earlier version comes
	 * before every reference of the later one on each path that holds both, or is the read in the
	 * same instruction that writes the later one.
	 */
	private void mergeSequentialVersions(Procedure procedure) {
		java.util.Map<EObject, Integer> at = new java.util.HashMap<>();
		Set<Var> inLoop = new HashSet<>();
		int[] counter = { 0 };
		walk(procedure.getBlocks(), false, at, inLoop, counter);
		Set<Var> merged = new java.util.LinkedHashSet<>();
		java.util.Map<String, List<Var>> byBase = new java.util.LinkedHashMap<>();
		for (Var v : procedure.getLocals()) {
			// a compiler temporary -- `tmp_if`, a call's `f_ret`, an operator's `x_shl_1` -- is left for
			// the passes that fold a once-read one into where it is read (IfToTernary, call inlining)
			if (v.getName() != null && !v.getType().isArray() && !inLoop.contains(v) && !quoted(v)
					&& v.getName().matches(".*_\\d+") && !compilerTemporary(base(v.getName()))) {
				byBase.computeIfAbsent(base(v.getName()), k -> new ArrayList<>()).add(v);
			}
		}
		for (List<Var> versions : byBase.values()) {
			if (versions.size() < 2) {
				continue;
			}
			List<int[]> spans = new ArrayList<>();
			List<Var> placed = new ArrayList<>();
			for (Var v : versions) {
				int[] span = span(v, at);
				if (span != null) {
					spans.add(span);
					placed.add(v);
				}
			}
			// by first reference; then each version joins the one before when it starts after it ends
			Integer[] order = new Integer[placed.size()];
			for (int i = 0; i < order.length; i++) {
				order[i] = i;
			}
			java.util.Arrays.sort(order, (i, j) -> Integer.compare(spans.get(i)[0], spans.get(j)[0]));
			Var rep = null;
			for (int k : order) {
				Var v = placed.get(k);
				if (rep != null && sameType(rep.getType(), v.getType()) && before(refs(rep), refs(v), at)) {
					for (Def def : new ArrayList<>(v.getDefs())) {
						def.setVariable(rep);
					}
					for (Use use : new ArrayList<>(v.getUses())) {
						use.setVariable(rep);
					}
					procedure.getLocals().remove(v);
					merged.add(rep);
				} else {
					rep = v;
				}
			}
		}
		// `g = g;` -- what a merge leaves of the copy that kept the earlier version -- changes nothing
		for (Var v : merged) {
			for (Def def : new ArrayList<>(v.getDefs())) {
				if (def.eContainer() instanceof InstAssign) {
					InstAssign assign = (InstAssign) def.eContainer();
					if (assign.getValue() instanceof ExprVar && ((ExprVar) assign.getValue()).getUse().getVariable() == v
							&& assign.getTarget() == def) {
						IrUtil.delete(assign);
					}
				}
			}
		}
	}

	/**
	 * Whether every reference in {@code earlier} comes before every one in {@code later} on each path
	 * that holds both: a later position, opposite branches of one if (no common path), or the same
	 * instruction reading the earlier version and writing the later one.
	 */
	private static boolean before(List<EObject> earlier, List<EObject> later, java.util.Map<EObject, Integer> at) {
		for (EObject r : earlier) {
			for (EObject x : later) {
				int pr = at.get(r), px = at.get(x);
				if (pr < px || oppositeBranches(r, x)) {
					continue;
				}
				if (pr == px && r instanceof Use && x instanceof Def) {
					continue;
				}
				return false;
			}
		}
		return true;
	}

	/** Whether some if holds {@code a} in one branch and {@code b} in the other. */
	private static boolean oppositeBranches(EObject a, EObject b) {
		List<EObject> one = java.util.Collections.singletonList(a), two = java.util.Collections.singletonList(b);
		for (EObject up = a.eContainer(); up != null; up = up.eContainer()) {
			if (up instanceof BlockIf) {
				int sa = side(one, (BlockIf) up), sb = side(two, (BlockIf) up);
				if (sa != 0 && sb != 0 && sa != sb) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean compilerTemporary(String base) {
		return base.startsWith("tmp") || base.matches(".*_(ret|shl|shr|and|or|xor|plus|minus|times|not|div|mod|neg)");
	}

	/** Numbers every instruction (and if condition) in program order; marks variables used in a loop. */
	private static void walk(List<Block> blocks, boolean loop, java.util.Map<EObject, Integer> at, Set<Var> inLoop,
			int[] counter) {
		for (Block block : blocks) {
			if (block instanceof com.neosyn.models.ir.BlockBasic) {
				for (Instruction inst : ((com.neosyn.models.ir.BlockBasic) block).getInstructions()) {
					mark(inst, ++counter[0], loop, at, inLoop);
				}
			} else if (block instanceof BlockIf) {
				BlockIf b = (BlockIf) block;
				mark(b.getCondition(), ++counter[0], loop, at, inLoop);
				walk(b.getThenBlocks(), loop, at, inLoop, counter);
				walk(b.getElseBlocks(), loop, at, inLoop, counter);
				if (b.getJoinBlock() != null) {
					walk(java.util.Collections.singletonList(b.getJoinBlock()), loop, at, inLoop, counter);
				}
			} else if (block instanceof com.neosyn.models.ir.BlockWhile) {
				com.neosyn.models.ir.BlockWhile w = (com.neosyn.models.ir.BlockWhile) block;
				mark(w.getCondition(), ++counter[0], true, at, inLoop);
				walk(w.getBlocks(), true, at, inLoop, counter);
				if (w.getJoinBlock() != null) {
					walk(java.util.Collections.singletonList(w.getJoinBlock()), true, at, inLoop, counter);
				}
			}
		}
	}

	private static void mark(EObject root, int position, boolean loop, java.util.Map<EObject, Integer> at,
			Set<Var> inLoop) {
		if (root == null) {
			return;
		}
		List<EObject> all = new ArrayList<>();
		all.add(root);
		root.eAllContents().forEachRemaining(all::add);
		for (EObject o : all) {
			Var v = o instanceof Def ? ((Def) o).getVariable() : o instanceof Use ? ((Use) o).getVariable() : null;
			if (v != null) {
				at.put(o, position);
				if (loop) {
					inLoop.add(v);
				}
			}
		}
	}

	/** [first, last] position of a variable's writes and reads, or null when one is not numbered. */
	private static int[] span(Var v, java.util.Map<EObject, Integer> at) {
		int lo = Integer.MAX_VALUE, hi = -1;
		for (EObject ref : refs(v)) {
			Integer p = at.get(ref);
			if (p == null) {
				return null;
			}
			lo = Math.min(lo, p);
			hi = Math.max(hi, p);
		}
		return hi < 0 ? null : new int[] { lo, hi };
	}

	// ---------------------------------------------------------------- plain names

	/** Verilog and VHDL reserved words, and names the printers make up themselves. */
	private static final Set<String> RESERVED = new HashSet<>(java.util.Arrays.asList(
			// Verilog
			"always", "and", "assign", "automatic", "begin", "buf", "case", "casex", "casez", "cell", "config",
			"default", "defparam", "design", "disable", "edge", "else", "end", "endcase", "endconfig",
			"endfunction", "endgenerate", "endmodule", "endprimitive", "endspecify", "endtable", "endtask", "event",
			"for", "force", "forever", "fork", "function", "generate", "genvar", "if", "ifnone", "initial", "inout",
			"input", "instance", "integer", "join", "large", "liblist", "library", "localparam", "macromodule",
			"medium", "module", "nand", "negedge", "nor", "not", "or", "output", "parameter", "posedge",
			"primitive", "real", "realtime", "reg", "release", "repeat", "scalared", "signed", "small", "specify",
			"specparam", "strength", "supply0", "supply1", "table", "task", "time", "tri", "use", "vectored",
			"wait", "wand", "while", "wire", "wor", "xnor", "xor", "logic", "bit", "byte", "int", "unsigned",
			// VHDL
			"abs", "access", "after", "alias", "all", "architecture", "array", "assert", "attribute", "block",
			"body", "buffer", "bus", "component", "configuration", "constant", "disconnect", "downto", "elsif",
			"entity", "exit", "file", "group", "guarded", "impure", "in", "inertial", "is", "label", "linkage",
			"literal", "loop", "map", "mod", "new", "next", "null", "of", "on", "open", "others", "out", "package",
			"port", "postponed", "procedure", "process", "pure", "range", "record", "register", "reject", "rem",
			"report", "return", "rol", "ror", "select", "severity", "shared", "signal", "sla", "sll", "sra", "srl",
			"subtype", "then", "to", "transport", "type", "units", "until", "variable", "when", "with", "context",
			"force", "parameter", "protected", "sequence", "property", "std", "ieee", "work", "string", "boolean",
			"natural", "positive", "character", "line", "text", "now", "resize", "rising_edge", "falling_edge",
			// the printers' own names
			"fsm", "clock", "clk", "reset", "reset_n", "loop_idx", "init_i", "result", "tb", "dut"));

	/**
	 * A local the SSA form numbered, {@code negb_1}, takes its plain name, {@code negb}, as the
	 * designer wrote it, when it is the only version of that name left in its scope (the
	 * procedure; the entity when locals are entity-wide) and the plain name is free in the
	 * entity: no other declaration, no port companion ({@code <port>_valid}), no reserved word.
	 */
	private void plainNames(Procedure procedure) {
		Entity entity = EcoreHelper.getContainerOfType(procedure, Entity.class);
		if (entity == null) {
			return;
		}
		List<Var> scope = new ArrayList<>();
		if (entityWideLocals) {
			for (TreeIterator<EObject> it = EcoreUtil.getAllContents(entity, true); it.hasNext();) {
				EObject o = it.next();
				if (o instanceof Var && o.eContainer() instanceof Procedure && ((Var) o).isLocal()) {
					scope.add((Var) o);
				}
			}
		} else {
			scope.addAll(procedure.getLocals());
		}
		java.util.Map<String, Integer> versions = new java.util.HashMap<>();
		for (Var v : scope) {
			if (v.getName() != null) {
				versions.merge(base(v.getName()), 1, Integer::sum);
			}
		}
		Set<String> names = null;
		for (Var v : new ArrayList<>(procedure.getLocals())) {
			String name = v.getName();
			if (name == null) {
				continue;
			}
			String plain = base(name);
			if (plain.equals(name) || plain.isEmpty() || versions.get(plain) != 1 || plain.startsWith("_")
					|| compilerTemporary(plain) || plain.startsWith("local_") || plain.startsWith("isSchedulable")
					|| RESERVED.contains(plain.toLowerCase(Locale.ROOT)) || quoted(v)) {
				continue;
			}
			if (names == null) {
				names = namesOf(entity, entityWideLocals ? null : procedure);
			}
			if (taken(names, entity, plain)) {
				continue;
			}
			names.remove(name.toLowerCase(Locale.ROOT));
			v.setName(plain);
			names.add(plain.toLowerCase(Locale.ROOT));
		}
	}

	private static String base(String name) {
		return name.replaceAll("(_\\d+)+$", "");
	}

	/**
	 * A register written in several branches that never run together -- two states of a state
	 * machine -- gets each new value from its own compiler copy: `bcnt_0_2 = bcnt - 1` in one
	 * state, `bcnt_0_4 = bcnt - 1` in another. Those copies are one variable, as a person writes
	 * it (and then named {@code next_bcnt} below): merged when they have one type, every write and
	 * read of each lies inside its own branch of an if, and no two share a branch. Then neither is
	 * live where the other is, so one register holds both.
	 */
	private void mergeExclusiveNextValues(Procedure procedure, List<InstStore> stores) {
		java.util.Map<Var, List<Var>> copies = new java.util.LinkedHashMap<>();
		for (InstStore store : stores) {
			Var x = store.getTarget().getVariable();
			if (x == null || x.isLocal() || !store.getIndexes().isEmpty() || !(store.getValue() instanceof ExprVar)
					|| x.getName() == null) {
				continue;
			}
			Var t = ((ExprVar) store.getValue()).getUse().getVariable();
			if (t == null || !procedure.getLocals().contains(t) || t.getName() == null
					|| !Pattern.matches("(local_)?" + Pattern.quote(x.getName()) + "(_\\d+)+", t.getName()) || quoted(t)) {
				continue;
			}
			copies.computeIfAbsent(x, k -> new ArrayList<>()).add(t);
		}
		for (java.util.Map.Entry<Var, List<Var>> entry : copies.entrySet()) {
			List<Var> ts = entry.getValue();
			int toX = 0;
			for (InstStore other : stores) {
				if (other.getTarget().getVariable() == entry.getKey()) {
					toX++;
				}
			}
			if (ts.size() < 2 || ts.size() != toX || new HashSet<>(ts).size() != ts.size()) {
				continue;
			}
			Var first = ts.get(0);
			boolean ok = true;
			for (int i = 0; i < ts.size() && ok; i++) {
				ok = sameType(first.getType(), ts.get(i).getType());
				for (int j = i + 1; j < ts.size() && ok; j++) {
					ok = exclusive(ts.get(i), ts.get(j));
				}
			}
			if (!ok) {
				continue;
			}
			for (Var t : ts.subList(1, ts.size())) {
				for (Def def : new ArrayList<>(t.getDefs())) {
					def.setVariable(first);
				}
				for (Use use : new ArrayList<>(t.getUses())) {
					use.setVariable(first);
				}
				procedure.getLocals().remove(t);
			}
		}
	}

	/** Whether some if holds every write and read of {@code a} in one branch and all of {@code b} in the other. */
	private static boolean exclusive(Var a, Var b) {
		List<EObject> refsA = refs(a), refsB = refs(b);
		if (refsA.isEmpty() || refsB.isEmpty()) {
			return false;
		}
		for (EObject up = refsA.get(0).eContainer(); up != null; up = up.eContainer()) {
			if (up instanceof BlockIf) {
				int sideA = side(refsA, (BlockIf) up), sideB = side(refsB, (BlockIf) up);
				if (sideA != 0 && sideB != 0 && sideA != sideB) {
					return true;
				}
			}
		}
		return false;
	}

	private static List<EObject> refs(Var v) {
		List<EObject> refs = new ArrayList<>(v.getDefs());
		refs.addAll(v.getUses());
		return refs;
	}

	/** 1 if every ref is in the if's then branch, 2 if every one is in its else branch, else 0. */
	private static int side(List<EObject> refs, BlockIf block) {
		int side = 0;
		for (EObject ref : refs) {
			int s = 0;
			for (EObject o = ref; o != null && o != block; o = o.eContainer()) {
				if (o.eContainer() == block) {
					s = o.eContainingFeature() == com.neosyn.models.ir.IrPackage.Literals.BLOCK_IF__THEN_BLOCKS ? 1
							: o.eContainingFeature() == com.neosyn.models.ir.IrPackage.Literals.BLOCK_IF__ELSE_BLOCKS ? 2 : 0;
				}
			}
			if (s == 0 || (side != 0 && s != side)) {
				return 0;
			}
			side = s;
		}
		return side;
	}

	/**
	 * Whether an assert or print reads {@code t}: an assert's message quotes the expression's names
	 * (AssertText prints a compiler copy as the state variable it copies, by its name), so a
	 * renamed {@code t} would change the message.
	 */
	private static boolean quoted(Var t) {
		for (Use use : t.getUses()) {
			if (EcoreHelper.getContainerOfType(use, InstCall.class) != null) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Whether {@code next} is declared, or could be a port's companion: a port {@code next} has
	 * {@code next_valid}, {@code next_ready}, ..., which the IR does not hold as names.
	 */
	private static boolean taken(Set<String> names, Entity entity, String next) {
		String lower = next.toLowerCase(Locale.ROOT);
		if (names.contains(lower)) {
			return true;
		}
		List<Port> ports = new ArrayList<>(entity.getInputs());
		ports.addAll(entity.getOutputs());
		for (Port port : ports) {
			String name = port.getName();
			if (name != null && lower.startsWith(name.toLowerCase(Locale.ROOT) + "_")) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Every name declared in the entity, lower-cased (Namer collects them the same way); with
	 * {@code only} set, the locals and parameters of any OTHER procedure are left out.
	 */
	private static Set<String> namesOf(Entity entity, Procedure only) {
		Set<String> names = new HashSet<>();
		for (TreeIterator<EObject> it = EcoreUtil.getAllContents(entity, true); it.hasNext();) {
			EObject o = it.next();
			if (only != null && o instanceof Var && o.eContainer() instanceof Procedure && o.eContainer() != only) {
				continue;
			}
			EStructuralFeature feature = o.eClass().getEStructuralFeature("name");
			if (feature instanceof EAttribute) {
				Object value = o.eGet(feature);
				if (value instanceof String) {
					names.add(((String) value).toLowerCase(Locale.ROOT));
				}
			}
		}
		return names;
	}

}
