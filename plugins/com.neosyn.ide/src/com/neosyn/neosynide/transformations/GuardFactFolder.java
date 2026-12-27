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

import com.neosyn.core.transformations.Transformation;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.Void;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Folds an {@code if} condition that the action's own guard already decides.
 *
 * <p>Since an {@code if} that only touches bare ports stays an {@code if} inside one action, an
 * action can hold branches its guard rules out: UDP_Recv's action for {@code 2 <= n < 4} kept
 * {@code if (n == 0)} and {@code if (n == 7)}. Synthesis does not relate the guard to the body, so
 * the impossible branches cost logic: UDP_Recv 58 -> 134 LUT. Folded by hand, 38.
 *
 * <p>Facts are the top-level conjuncts of the guard's {@code return} that compare one unsigned
 * scalar state variable with a constant ({@code n < 4}, {@code !(n < 2)}, {@code n == 3}) or test a
 * bool state variable. They hold whenever the action fires, at the start of the cycle. A
 * comparison is folded only where it reads the variable through a load that comes, in program
 * order, before any store to it in the same procedure (directly or through a call), and never
 * inside a loop that stores it. The folded condition becomes a literal; SSA + CodeCleaner remove
 * the dead branch. Anything else is left alone.
 *
 * <p>HDL pipelines only, AFTER SSA + CodeCleaner (one def per local; the guard's conditions are
 * inlined into its {@code return}) and followed by a second CodeCleaner, which drops the branches a
 * literal condition kills. The bytecode simulator does not run it, so the simulation sweeps compare
 * a folded HDL against an unfolded reference.
 */
public class GuardFactFolder extends Transformation {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/** An inclusive interval of an unsigned value. */
	private static final class Range {
		final BigInteger lo;
		final BigInteger hi;

		Range(BigInteger lo, BigInteger hi) {
			this.lo = lo;
			this.hi = hi;
		}
	}

	/** Creates the transformation. */
	public GuardFactFolder() {
		super(null);
	}

	@Override
	public Void caseActor(Actor actor) {
		Set<Var> state = new HashSet<>(actor.getVariables());
		for (Action action : actor.getActions()) {
			Map<Var, Range> facts = facts(action.getScheduler());
			// The actor's own state only: a port signal is rewritten by later passes (buffered inputs).
			facts.keySet().retainAll(state);
			if (facts.isEmpty()) {
				continue;
			}
			for (Procedure p : new Procedure[] { action.getScheduler(), action.getBody(), action.getCombinational() }) {
				if (p != null) {
					new Folder(facts, p).fold();
				}
			}
		}
		return DONE;
	}

	private static Map<Var, Range> facts(Procedure scheduler) {
		Map<Var, Range> facts = new HashMap<>();
		if (scheduler == null || scheduler.getLast() == null || scheduler.getLast().getInstructions().isEmpty()) {
			return facts;
		}
		Instruction last = scheduler.getLast().getInstructions().get(scheduler.getLast().getInstructions().size() - 1);
		if (!(last instanceof InstReturn) || ((InstReturn) last).getValue() == null) {
			return facts;
		}
		Folder f = new Folder(facts, scheduler);
		f.run(false); // the return is last: every load and store of the guard has been seen
		List<Expression> conjuncts = new ArrayList<>();
		flattenAnd(((InstReturn) last).getValue(), conjuncts);
		for (Expression c : conjuncts) {
			addFact(c, f, facts);
		}
		return facts;
	}

	private static void flattenAnd(Expression e, List<Expression> out) {
		if (e instanceof ExprBinary && ((ExprBinary) e).getOp() == OpBinary.LOGIC_AND) {
			flattenAnd(((ExprBinary) e).getE1(), out);
			flattenAnd(((ExprBinary) e).getE2(), out);
		} else {
			out.add(e);
		}
	}

	private static void addFact(Expression c, Folder loaded, Map<Var, Range> facts) {
		boolean negated = false;
		while (c instanceof ExprUnary && ((ExprUnary) c).getOp() == OpUnary.LOGIC_NOT) {
			negated = !negated;
			c = ((ExprUnary) c).getExpr();
		}
		Var bool = boolVar(c, loaded);
		if (bool != null) {
			BigInteger v = negated ? BigInteger.ZERO : BigInteger.ONE;
			narrow(facts, bool, new Range(v, v));
			return;
		}
		Compare cmp = Compare.of(c, loaded, negated);
		if (cmp == null) {
			return;
		}
		Range r = cmp.asRange();
		if (r != null) {
			narrow(facts, cmp.var, r);
		}
	}

	private static void narrow(Map<Var, Range> facts, Var var, Range r) {
		Range old = facts.getOrDefault(var, full(var));
		if (old == null) {
			return;
		}
		facts.put(var, new Range(old.lo.max(r.lo), old.hi.min(r.hi)));
	}

	/** The full range of an unsigned int or bool variable, null for anything else. */
	private static Range full(Var var) {
		Type t = var.getType();
		if (t instanceof TypeBool) {
			return new Range(BigInteger.ZERO, BigInteger.ONE);
		}
		if (t instanceof TypeInt && !((TypeInt) t).isSigned() && ((TypeInt) t).getSize() > 0) {
			BigInteger width = BigInteger.ONE.shiftLeft(((TypeInt) t).getSize());
			return new Range(BigInteger.ZERO, width.subtract(BigInteger.ONE));
		}
		return null;
	}

	private static Var boolVar(Expression e, Folder loaded) {
		if (e instanceof ExprVar) {
			Var v = loaded.cycleStart(((ExprVar) e).getUse().getVariable());
			if (v != null && v.getType() instanceof TypeBool) {
				return v;
			}
		}
		return null;
	}

	/** {@code var OP k} with the variable on the left, after flipping and negating. */
	private static final class Compare {
		final Var var;
		final OpBinary op;
		final BigInteger constant;

		private Compare(Var var, OpBinary op, BigInteger constant) {
			this.var = var;
			this.op = op;
			this.constant = constant;
		}

		static Compare of(Expression e, Folder loaded, boolean negated) {
			if (!(e instanceof ExprBinary)) {
				return null;
			}
			ExprBinary b = (ExprBinary) e;
			OpBinary op = b.getOp();
			Var var;
			BigInteger constant;
			if (b.getE1() instanceof ExprVar && b.getE2() instanceof ExprInt) {
				var = loaded.cycleStart(((ExprVar) b.getE1()).getUse().getVariable());
				constant = ((ExprInt) b.getE2()).getValue();
			} else if (b.getE1() instanceof ExprInt && b.getE2() instanceof ExprVar) {
				var = loaded.cycleStart(((ExprVar) b.getE2()).getUse().getVariable());
				constant = ((ExprInt) b.getE1()).getValue();
				op = flip(op);
			} else {
				return null;
			}
			if (var == null || op == null || full(var) == null || !(var.getType() instanceof TypeInt)) {
				return null;
			}
			if (negated) {
				op = negate(op);
			}
			return op == null ? null : new Compare(var, op, constant);
		}

		private static OpBinary flip(OpBinary op) {
			return switch (op) {
				case EQ, NE -> op;
				case LT -> OpBinary.GT;
				case LE -> OpBinary.GE;
				case GT -> OpBinary.LT;
				case GE -> OpBinary.LE;
				default -> null;
			};
		}

		private static OpBinary negate(OpBinary op) {
			return switch (op) {
				case EQ -> OpBinary.NE;
				case NE -> OpBinary.EQ;
				case LT -> OpBinary.GE;
				case LE -> OpBinary.GT;
				case GT -> OpBinary.LE;
				case GE -> OpBinary.LT;
				default -> null;
			};
		}

		/** The values satisfying the comparison, as one interval; null when it is not one (NE). */
		Range asRange() {
			Range f = full(var);
			return switch (op) {
				case EQ -> new Range(constant, constant);
				case LT -> new Range(f.lo, constant.subtract(BigInteger.ONE));
				case LE -> new Range(f.lo, constant);
				case GT -> new Range(constant.add(BigInteger.ONE), f.hi);
				case GE -> new Range(constant, f.hi);
				default -> null;
			};
		}

		/** TRUE, FALSE, or null when the range does not decide it. */
		Boolean decide(Range r) {
			if (r.lo.compareTo(r.hi) > 0) {
				// Contradictory facts: the action never fires; leave it to DeadActionRemover.
				return null;
			}
			int lo = r.lo.compareTo(constant);
			int hi = r.hi.compareTo(constant);
			return switch (op) {
				case EQ -> verdict(lo == 0 && hi == 0, lo > 0 || hi < 0);
				case NE -> negated(verdict(lo == 0 && hi == 0, lo > 0 || hi < 0));
				case LT -> verdict(hi < 0, lo >= 0);
				case LE -> verdict(hi <= 0, lo > 0);
				case GT -> verdict(lo > 0, hi <= 0);
				case GE -> verdict(lo >= 0, hi < 0);
				default -> null;
			};
		}

		/** TRUE when the comparison always holds, FALSE when it never does, null when it depends. */
		private static Boolean verdict(boolean always, boolean never) {
			if (always) {
				return Boolean.TRUE;
			}
			if (never) {
				return Boolean.FALSE;
			}
			return null;
		}

		private static Boolean negated(Boolean verdict) {
			if (verdict == null) {
				return null;
			}
			return !verdict;
		}
	}

	private static final class Folder {
		private final Map<Var, Range> facts;
		private final Procedure procedure;
		/** Local to the state variable it holds, for loads before any store to that variable. */
		private final Map<Var, Var> backed = new HashMap<>();
		/** State variables stored so far, in program order. */
		private final Set<Var> stored = new HashSet<>();
		/** State variables stored anywhere inside a loop of this procedure. */
		private final Set<Var> storedInLoop = new HashSet<>();
		private boolean folding;

		Folder(Map<Var, Range> facts, Procedure procedure) {
			this.facts = facts;
			this.procedure = procedure;
		}

		/** Walks the procedure in program order; when {@code fold}, decides each if condition on the way. */
		void run(boolean fold) {
			folding = fold;
			collectLoopStores(procedure.getBlocks(), false);
			walk(procedure.getBlocks());
		}

		void fold() {
			run(true);
		}

		/**
		 * The state variable whose cycle-start value {@code v} holds here, or null. After SSA a state
		 * variable is read directly ({@code n < 4}); before, through a local loaded from it.
		 */
		Var cycleStart(Var v) {
			if (v == null) {
				return null;
			}
			if (!v.isLocal()) {
				return !stored.contains(v) && !storedInLoop.contains(v) && full(v) != null ? v : null;
			}
			return backed.get(v);
		}

		private void collectLoopStores(List<Block> blocks, boolean inLoop) {
			for (Block b : blocks) {
				if (b instanceof BlockBasic) {
					if (inLoop) {
						for (Instruction i : ((BlockBasic) b).getInstructions()) {
							storesOf(i, storedInLoop, new HashSet<>());
						}
					}
				} else if (b instanceof BlockIf) {
					collectLoopStores(((BlockIf) b).getThenBlocks(), inLoop);
					collectLoopStores(((BlockIf) b).getElseBlocks(), inLoop);
				} else if (b instanceof BlockWhile) {
					collectLoopStores(((BlockWhile) b).getBlocks(), true);
				}
			}
		}

		/** Program order: a block's instructions, an if's then and else (both before what follows). */
		private void walk(List<Block> blocks) {
			for (Block b : blocks) {
				if (b instanceof BlockBasic) {
					for (Instruction i : ((BlockBasic) b).getInstructions()) {
						if (i instanceof InstLoad load) {
							noteLoad(load);
						}
						storesOf(i, stored, new HashSet<>());
					}
				} else if (b instanceof BlockIf) {
					if (folding) {
						foldCondition((BlockIf) b);
					}
					walk(((BlockIf) b).getThenBlocks());
					walk(((BlockIf) b).getElseBlocks());
					walkJoin(((BlockIf) b).getJoinBlock());
				} else if (b instanceof BlockWhile) {
					// A while condition is not folded: it is re-read every iteration.
					walk(((BlockWhile) b).getBlocks());
					walkJoin(((BlockWhile) b).getJoinBlock());
				}
			}
		}

		private void walkJoin(Block join) {
			if (join != null) {
				walk(List.of(join));
			}
		}

		/** Remembers a local loaded from a state variable that has not been stored yet. */
		private void noteLoad(InstLoad load) {
			Var source = load.getSource().getVariable();
			Var target = load.getTarget().getVariable();
			if (!load.getIndexes().isEmpty() || source == null || target == null) {
				return;
			}

			// One def only: a local assigned again later (the guard replays `n++` into its copy of
			// `n`) does not hold the cycle-start value everywhere.
			boolean stable = !stored.contains(source) && !storedInLoop.contains(source);
			boolean holdsCycleStart = stable && full(source) != null;
			if (target.getDefs().size() == 1 && holdsCycleStart) {
				backed.put(target, source);
			}
		}

		/** Adds to {@code out} every non-local variable instruction {@code i} may store, calls included. */
		private static void storesOf(Instruction i, Set<Var> out, Set<Procedure> seen) {
			if (i instanceof InstStore) {
				Var v = ((InstStore) i).getTarget().getVariable();
				if (v != null) {
					out.add(v);
				}
			} else if (i instanceof InstCall) {
				Procedure callee = ((InstCall) i).getProcedure();
				if (callee != null && seen.add(callee)) {
					storesIn(callee.getBlocks(), out, seen);
				}
			}
		}

		private static void storesIn(List<Block> blocks, Set<Var> out, Set<Procedure> seen) {
			for (Block b : blocks) {
				if (b instanceof BlockBasic) {
					for (Instruction i : ((BlockBasic) b).getInstructions()) {
						storesOf(i, out, seen);
					}
				} else if (b instanceof BlockIf) {
					storesIn(((BlockIf) b).getThenBlocks(), out, seen);
					storesIn(((BlockIf) b).getElseBlocks(), out, seen);
				} else if (b instanceof BlockWhile) {
					storesIn(((BlockWhile) b).getBlocks(), out, seen);
				}
			}
		}

		private void foldCondition(BlockIf bi) {
			Boolean v = decide(bi.getCondition());
			if (v != null && !(bi.getCondition() instanceof ExprBool)) {
				// Remove the old condition's uses first, or its locals keep stale uses.
				IrUtil.removeUses(bi.getCondition());
				bi.setCondition(ir.createExprBool(v));
			}
		}

		/** TRUE / FALSE when the facts decide the condition, null otherwise. */
		private Boolean decide(Expression e) {
			if (e instanceof ExprUnary unary && unary.getOp() == OpUnary.LOGIC_NOT) {
				Boolean v = decide(unary.getExpr());
				return v == null ? null : !v;
			}
			if (e instanceof ExprBinary binary && binary.getOp() == OpBinary.LOGIC_AND) {
				return decideAnd(decide(binary.getE1()), decide(binary.getE2()));
			}
			if (e instanceof ExprBinary binary && binary.getOp() == OpBinary.LOGIC_OR) {
				return decideOr(decide(binary.getE1()), decide(binary.getE2()));
			}
			return decideLeaf(e);
		}

		private static Boolean decideAnd(Boolean left, Boolean right) {
			if (Boolean.FALSE.equals(left) || Boolean.FALSE.equals(right)) {
				return Boolean.FALSE;
			}
			if (Boolean.TRUE.equals(left) && Boolean.TRUE.equals(right)) {
				return Boolean.TRUE;
			}
			return null;
		}

		private static Boolean decideOr(Boolean left, Boolean right) {
			if (Boolean.TRUE.equals(left) || Boolean.TRUE.equals(right)) {
				return Boolean.TRUE;
			}
			if (Boolean.FALSE.equals(left) && Boolean.FALSE.equals(right)) {
				return Boolean.FALSE;
			}
			return null;
		}

		/** A bool state variable or a comparison of an unsigned one with a constant. */
		private Boolean decideLeaf(Expression e) {
			Var bool = boolVar(e, this);
			if (bool != null) {
				Range r = facts.get(bool);
				return r == null || !r.lo.equals(r.hi) ? null : r.lo.signum() != 0;
			}

			Compare cmp = Compare.of(e, this, false);
			if (cmp == null) {
				return null;
			}
			Range r = facts.get(cmp.var);
			return r == null ? null : cmp.decide(r);
		}
	}
}
