/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog.transformations;

import static com.neosyn.models.util.SwitchUtil.DONE;
import static com.neosyn.neosynide.internal.generators.verilog.transformations.VariableAccess.callLeaves;
import static com.neosyn.neosynide.internal.generators.verilog.transformations.VariableAccess.callsTouch;
import static com.neosyn.neosynide.internal.generators.verilog.transformations.VariableAccess.reads;
import static com.neosyn.neosynide.internal.generators.verilog.transformations.VariableAccess.readsIn;
import static com.neosyn.neosynide.internal.generators.verilog.transformations.VariableAccess.writes;

import com.neosyn.models.dpn.DpnPackage;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.IrPackage;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * HDL readability: a local (or a state register, {@code p1 <= 1'b0;}) the designer initialised once
 * ({@code bool pu = false;}) and set in a few branches reaches the HDL as its default repeated at the end of
 * every other branch of an {@code if} / {@code else if} chain ({@code pu = 1'b0;} 81 times in Core8088). The default is
 * written once, before the chain, and the repeats go.
 *
 * <p>For a chain (an {@code if} with its {@code else if}s, flattened) and a local {@code v}, every
 * leaf branch must be one of:
 * <ul>
 * <li><b>default</b> -- its only write of {@code v} is one assignment {@code v = C;} of a literal,
 * at the branch's own level, and no read of {@code v} comes before it;</li>
 * <li><b>writes first</b> -- on every path through the branch {@code v} is written before it is
 * read.</li>
 * </ul>
 * and no condition of the chain reads {@code v}. Then {@code v}'s value from before the chain is
 * read on no path through it, so writing {@code v = C;} before the chain changes nothing a branch
 * reads; a default branch then holds {@code v == C} at its removed assignment (no write of
 * {@code v} before it in that branch), and a writes-first branch overwrites it. A chain without a
 * final {@code else} has a leaf that neither writes nor reads {@code v}: it keeps the old value, so
 * such a chain is left alone. The literal used is the most frequent one; at least two default
 * branches must hold it, else nothing is gained. Loops are never entered.
 *
 * <p>Chains are done innermost first, so a nested chain's hoisted default is at its branch's own
 * level when the enclosing chain is looked at.
 */
public class DefaultHoister extends AbstractIrVisitor {

	/** A local needs this many defaults before one is hoisted before the chain. */
	private static final int MIN_LOCAL_REPEATS = 2;

	/** A register needs three: two repeats are not worth a statement before the chain. */
	private static final int MIN_REGISTER_REPEATS = 3;

	@Override
	public Void caseProcedure(Procedure procedure) {
		if (procedure == null || procedure.eContainingFeature() == DpnPackage.Literals.ACTION__SCHEDULER) {
			return DONE;
		}
		List<BlockIf> heads = new ArrayList<>();
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof Instruction || o instanceof Expression) {
				it.prune();
			} else if (o instanceof BlockIf && !isElseIf((BlockIf) o)) {
				heads.add((BlockIf) o);
			}
		}
		heads.sort(Comparator.comparingInt(DefaultHoister::depth).reversed());
		for (BlockIf head : heads) {
			hoist(procedure, head);
		}
		return DONE;
	}

	private static int depth(EObject o) {
		int d = 0;
		for (EObject up = o.eContainer(); up != null; up = up.eContainer()) {
			d++;
		}
		return d;
	}

	/** Whether {@code b} is the whole else branch of another if (an {@code else if}). */
	private static boolean isElseIf(BlockIf b) {
		return b.eContainer() instanceof BlockIf
				&& b.eContainingFeature() == IrPackage.Literals.BLOCK_IF__ELSE_BLOCKS
				&& soleIf(((BlockIf) b.eContainer()).getElseBlocks()) == b;
	}

	/** The only non-empty block of {@code blocks} when it is an if, else null. */
	private static BlockIf soleIf(List<Block> blocks) {
		BlockIf found = null;
		for (Block b : blocks) {
			if (b instanceof BlockBasic && ((BlockBasic) b).getInstructions().isEmpty()) {
				continue;
			}
			if (found != null || !(b instanceof BlockIf)) {
				return null;
			}
			found = (BlockIf) b;
		}
		return found;
	}

	private static void hoist(Procedure procedure, BlockIf head) {
		boolean hoistable = head.eContainer() instanceof Procedure || head.eContainer() instanceof BlockIf
				|| head.eContainer() instanceof BlockWhile;
		if (!hoistable) {
			return;
		}

		List<BlockIf> chain = new ArrayList<>();
		List<List<Block>> leaves = new ArrayList<>();
		if (!collectChain(head, chain, leaves)) {
			return;
		}

		for (Map.Entry<Var, List<Instruction>> e : candidates(procedure, head, leaves).entrySet()) {
			hoistVariable(head, chain, leaves, e.getKey(), e.getValue());
		}
	}

	/**
	 * Fills {@code chain} with the ifs of the {@code if} / {@code else if} chain and {@code leaves} with the block
	 * lists at its ends. Returns false when a join block holds instructions, which the chain cannot give up.
	 */
	private static boolean collectChain(BlockIf head, List<BlockIf> chain, List<List<Block>> leaves) {
		for (BlockIf b = head; b != null;) {
			if (b.getJoinBlock() != null && !b.getJoinBlock().getInstructions().isEmpty()) {
				return false;
			}
			chain.add(b);
			leaves.add(b.getThenBlocks());
			BlockIf next = soleIf(b.getElseBlocks());
			if (next == null) {
				leaves.add(b.getElseBlocks());
			}
			b = next;
		}
		return true;
	}

	/** The locals (and registers) given a literal at the level of some leaf, with the instructions that give it. */
	private static Map<Var, List<Instruction>> candidates(Procedure procedure, BlockIf head,
			List<List<Block>> leaves) {
		Map<Var, List<Instruction>> candidates = new LinkedHashMap<>();
		for (List<Block> leaf : leaves) {
			for (Block blk : leaf) {
				if (!(blk instanceof BlockBasic)) {
					continue;
				}
				for (Instruction inst : ((BlockBasic) blk).getInstructions()) {
					Var v = tgt(inst);
					if (v != null && stable(val(inst), head)) {
						boolean owned = inst instanceof InstStore ? v.isGlobal()
								: procedure.getLocals().contains(v);
						if (owned && !v.getType().isArray()) {
							candidates.computeIfAbsent(v, k -> new ArrayList<>()).add(inst);
						}
					}
				}
			}
		}
		return candidates;
	}

	/** Hoists the default of {@code v} before the chain when it is written often enough in it. */
	private static void hoistVariable(BlockIf head, List<BlockIf> chain, List<List<Block>> leaves, Var v,
			List<Instruction> writes) {
		if (writes.size() < 2 || readsIn(chain, v) || (v.isGlobal() && callsTouch(head, v))) {
			return;
		}

		List<Instruction> defaults = defaultsOf(leaves, v, head);
		if (defaults == null) {
			return;
		}

		// the most frequent literal; a default of another literal is a writes-first branch
		Instruction best = mostFrequent(defaults);
		int minRepeats = v.isGlobal() ? MIN_REGISTER_REPEATS : MIN_LOCAL_REPEATS;
		if (best == null || countEqual(defaults, best) < minRepeats) {
			return;
		}

		List<Instruction> same = new ArrayList<>();
		for (Instruction d : defaults) {
			if (EcoreUtil.equals(val(d), val(best))) {
				same.add(d);
			}
		}
		// a register default that is all a branch holds would leave an empty branch: not worth it
		if (v.isGlobal() && emptiesBranch(leaves, same)) {
			return;
		}

		// move the first one before the chain, delete the others
		BlockBasic before = blockBefore(head);
		before.getInstructions().add(same.get(0));
		for (int i = 1; i < same.size(); i++) {
			IrUtil.delete(same.get(i));
		}

		// a nested write of the same value before any other write of v on its path is now redundant;
		// only when the chain gives v nothing but literals or the default itself: a datapath variable
		// keeps its explicit writes (Core8088 boff: dropping them cost 157.5 -> 147.1 MHz)
		if (literalsOnly(head, v, val(best))) {
			deleteRedundantWrites(leaves, v, val(best));
		}
	}

	/** Deletes the writes of {@code value} to {@code v} that come while {@code v} still holds it. */
	private static void deleteRedundantWrites(List<List<Block>> leaves, Var v, Expression value) {
		List<Instruction> redundant = new ArrayList<>();
		for (List<Block> leaf : leaves) {
			stillDefault(leaf, v, value, redundant);
		}
		for (Instruction r : redundant) {
			IrUtil.delete(r);
		}
	}

	/**
	 * The default of {@code v} in each leaf that has one. Null when some leaf neither has a default nor writes
	 * {@code v} first, so no default can stand for it.
	 */
	private static List<Instruction> defaultsOf(List<List<Block>> leaves, Var v, BlockIf head) {
		List<Instruction> defaults = new ArrayList<>();
		for (List<Block> leaf : leaves) {
			Instruction d = defaultOf(leaf, v, head);
			if (d != null) {
				defaults.add(d);
			} else if (writesFirst(leaf, v, false) != 1) {
				return null;
			}
		}
		return defaults;
	}

	/** The first default whose value is the most frequent one; null for no defaults. */
	private static Instruction mostFrequent(List<Instruction> defaults) {
		Instruction best = null;
		int bestCount = 0;
		for (Instruction d : defaults) {
			int n = countEqual(defaults, d);
			if (best == null || n > bestCount) {
				best = d;
				bestCount = n;
			}
		}
		return best;
	}

	/** How many of the defaults write the same value as {@code d} does. */
	private static int countEqual(List<Instruction> defaults, Instruction d) {
		int n = 0;
		for (Instruction o : defaults) {
			if (EcoreUtil.equals(val(d), val(o))) {
				n++;
			}
		}
		return n;
	}

	/**
	 * Walks {@code blocks} while {@code v} still holds the hoisted {@code value}; collects each
	 * {@code v = value;} met in that state. Returns false once some path may have written {@code v}.
	 */
	private static boolean stillDefault(List<Block> blocks, Var v, Expression value, List<Instruction> out) {
		for (Block blk : blocks) {
			if (blk instanceof BlockBasic) {
				for (Instruction inst : ((BlockBasic) blk).getInstructions()) {
					if (tgt(inst) == v && EcoreUtil.equals(val(inst), value)) {
						out.add(inst);
					} else if (writes(inst, v)) {
						return false;
					}
				}
			} else if (blk instanceof BlockIf) {
				boolean t = stillDefault(((BlockIf) blk).getThenBlocks(), v, value, out);
				boolean f = stillDefault(((BlockIf) blk).getElseBlocks(), v, value, out);
				if (!t || !f) {
					return false;
				}
				BlockBasic join = ((BlockIf) blk).getJoinBlock();
				if (join != null && writes(join, v)) {
					return false;
				}
			} else if (writes(blk, v)) {
				return false;
			}
		}
		return true;
	}

	/** True when every write of {@code v} inside {@code head} assigns a literal or {@code value}. */
	private static boolean literalsOnly(BlockIf head, Var v, Expression value) {
		for (Iterator<EObject> it = head.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (tgt(o) == v && !literal(val(o)) && !EcoreUtil.equals(val(o), value)) {
				return false;
			}
		}
		return true;
	}

	/** Whether taking {@code removed} out would leave one of the {@code leaves} holding them with no instruction. */
	private static boolean emptiesBranch(List<List<Block>> leaves, List<Instruction> removed) {
		for (List<Block> leaf : leaves) {
			int kept = 0;
			int gone = 0;
			for (Block blk : leaf) {
				if (blk instanceof BlockBasic && ((BlockBasic) blk).getInstructions().isEmpty()) {
					continue;
				}
				for (TreeIterator<EObject> it = EcoreUtil.getAllContents(Collections.singleton(blk)); it.hasNext();) {
					EObject o = it.next();
					if (o instanceof Instruction) {
						if (removed.contains(o)) {
							gone++;
						} else {
							kept++;
						}
					}
				}
			}
			if (gone > 0 && kept == 0) {
				return true;
			}
		}
		return false;
	}

	/** The variable a plain write sets: {@code v = e;}, or a scalar register {@code v <= e;}; else null. */
	private static Var tgt(Object i) {
		if (i instanceof InstAssign) {
			return ((InstAssign) i).getTarget().getVariable();
		}
		if (i instanceof InstStore && ((InstStore) i).getIndexes().isEmpty()
				&& ((InstStore) i).getTarget().getVariable().isGlobal()) {
			return ((InstStore) i).getTarget().getVariable();
		}
		return null;
	}

	private static Expression val(Object i) {
		return i instanceof InstAssign ? ((InstAssign) i).getValue() : ((InstStore) i).getValue();
	}

	private static boolean literal(Expression e) {
		return e instanceof ExprInt || e instanceof ExprBool;
	}

	/**
	 * A value that is the same anywhere in the chain: a literal, or a plain read of a non-array variable
	 * that nothing in the chain writes ({@code next_x = x;}), nor any procedure it calls.
	 */
	private static boolean stable(Expression e, BlockIf head) {
		if (literal(e)) {
			return true;
		}
		if (!(e instanceof ExprVar)) {
			return false;
		}
		Var r = ((ExprVar) e).getUse().getVariable();
		if (r.getType().isArray() || writes(head, r)) {
			return false;
		}
		// a register the chain itself branches on (a state register: `if (st == S_X) ... else if ...`) keeps its
		// copies inside the branches whenever the chain calls anything: moved before the chain they cost
		// Core8088 a longer enable path (157.5 -> 146.7 MHz on xc7z020-1)
		List<BlockIf> chain = new ArrayList<>();
		for (BlockIf b = head; b != null; b = soleIf(b.getElseBlocks())) {
			chain.add(b);
		}
		boolean branchedOn = readsIn(chain, r);
		for (TreeIterator<EObject> it = EcoreUtil.getAllContents(head, true); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof InstCall
					&& (branchedOn || !callLeaves(((InstCall) o).getProcedure(), r, new HashSet<>()))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * The assignment {@code v = literal;} that is the first thing the leaf does with {@code v} (no read or
	 * write of {@code v} before it, at the leaf's own level); else null. Later writes are allowed when the
	 * chain gives the register {@code v} nothing but literals: they override the default, so the default is still right
	 * for every path that does not reach one (an enclosing chain's leaf is {@code v = 0; if (..) { v = 1; }}
	 * once its own chain hoisted its default).
	 */
	private static Instruction defaultOf(List<Block> leaf, Var v, BlockIf head) {
		Instruction found = null;
		for (Block blk : leaf) {
			if (blk instanceof BlockBasic) {
				for (Instruction inst : ((BlockBasic) blk).getInstructions()) {
					boolean defines = tgt(inst) == v;
					if (found == null && reads(inst, v)) {
						return null;
					}
					if (defines) {
						if (found == null) {
							if (!stable(val(inst), head)) {
								return null;
							}
							found = inst;
						} else if (!(v.isGlobal() && literalsOnly(head, v, val(found)))) {
							return null;
						}
					} else if (writes(inst, v)
							&& !(found != null && v.isGlobal() && literalsOnly(head, v, val(found)))) {
						return null;
					}
				}
			} else {
				if (found == null && (reads(blk, v) || writes(blk, v))) {
					return null;
				}
				if (found != null && writes(blk, v) && !(v.isGlobal() && literalsOnly(head, v, val(found)))) {
					return null;
				}
			}
		}
		return found;
	}

	/** -1: some path reads {@code v} before writing it; 1: every path writes it; 0: some path neither. */
	private static int writesFirst(List<Block> blocks, Var v, boolean written) {
		for (Block blk : blocks) {
			if (written) {
				return 1;
			}
			if (blk instanceof BlockBasic) {
				for (Instruction inst : ((BlockBasic) blk).getInstructions()) {
					if (written) {
						break;
					}
					if (tgt(inst) == v) {
						// the value is computed before the write
						if (reads(val(inst), v)) {
							return -1;
						}
						written = true;
					} else if (reads(inst, v)) {
						return -1;
					} else if (writes(inst, v)) {
						written = true;
					}
				}
			} else if (blk instanceof BlockIf) {
				BlockIf b = (BlockIf) blk;
				if (reads(b.getCondition(), v)) {
					return -1;
				}
				int t = writesFirst(b.getThenBlocks(), v, false);
				int f = writesFirst(b.getElseBlocks(), v, false);
				if (t < 0 || f < 0) {
					return -1;
				}
				written = t == 1 && f == 1;
			} else if (reads(blk, v) || writes(blk, v)) {
				return -1; // a loop: not followed
			}
		}
		return written ? 1 : 0;
	}

	/** The basic block right before {@code b} in its list, made when there is none. */
	@SuppressWarnings("unchecked")
	private static BlockBasic blockBefore(BlockIf b) {
		List<Block> list = (List<Block>) b.eContainer().eGet(b.eContainingFeature());
		int i = list.indexOf(b);
		if (i > 0 && list.get(i - 1) instanceof BlockBasic) {
			return (BlockBasic) list.get(i - 1);
		}
		BlockBasic made = IrFactory.eINSTANCE.createBlockBasic();
		list.add(i, made);
		return made;
	}
}
