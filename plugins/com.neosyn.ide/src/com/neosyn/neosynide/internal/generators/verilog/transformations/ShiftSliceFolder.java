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

import com.neosyn.models.dpn.DpnPackage;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.Void;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * A local that is only a shifted copy of another variable is read as a part-select of that
 * variable, and goes when nothing else reads it (HDL readability):
 *
 * <pre>
 * d = din;          dout0 = d[7 : 0];
 * d = d >> 8;       dout1 = d[7 : 0];   ...
 * </pre>
 *
 * <p>becomes {@code dout0 = din[7 : 0]; dout1 = din[15 : 8]; ...}.
 *
 * <p>Exact, within straight-line code: one basic block, or a run of consecutive basic blocks of
 * one list (the tracking starts again after any other block):
 * <ul>
 * <li>{@code d = X;} (an assign or an index-free load) with {@code d} a local and {@code X} a
 * scalar variable, both UNSIGNED int of the same width: from here {@code d} is {@code X >> 0};</li>
 * <li>{@code d = d >> c;} with a literal {@code c >= 0} and {@code d} tracked as {@code X >> k}: an
 * unsigned logical shift of the same width, so {@code d} is {@code X >> (k + c)};</li>
 * <li>any other write to {@code d}, or any write to {@code X} (assign, load, store, call target),
 * ends the tracking of {@code d}; a call without a target ends all of it;</li>
 * <li>a truncation {@code trunc(N, d)} of a tracked {@code d} with {@code k + N} at most the width of
 * {@code X} reads bits {@code k .. k+N-1} of {@code X}: it becomes {@code trunc(N, X >> k)}, which
 * the printer writes {@code X[k+N-1 : k]} (VerilogSlice), or {@code trunc(N, X)} for
 * {@code k = 0}. {@code X} holds the same value at both points: nothing wrote it in between.</li>
 * </ul>
 * Then a local whose every read is inside its own definitions ({@code d = d >> 8;}) is dead: all
 * its definitions and its declaration go.
 *
 * <p>Runs LAST in the Verilog pipeline: a port read is then final (AddBufferedInputs has made its
 * substitutions), so {@code X} may be a port.
 */
public class ShiftSliceFolder extends AbstractIrVisitor {

	/** {@code d} is {@code base >> offset}. */
	private static final class Shifted {
		final Var base;
		final int offset;

		Shifted(Var base, int offset) {
			this.base = base;
			this.offset = offset;
		}
	}

	private Set<Var> folded;

	@Override
	public Void caseProcedure(Procedure procedure) {
		if (procedure == null || procedure.eContainingFeature() == DpnPackage.Literals.ACTION__SCHEDULER) {
			return DONE;
		}
		folded = new LinkedHashSet<>();
		// a run of consecutive basic blocks in one list is straight-line code (an unrolled loop
		// leaves one block per iteration); any other block -- an if, a loop -- ends the run
		List<BlockBasic> blocks = new ArrayList<>();
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof BlockBasic) {
				blocks.add((BlockBasic) o);
			}
			if (o instanceof Instruction) {
				it.prune();
			}
		}
		Map<Var, Shifted> tracked = new HashMap<>();
		BlockBasic previous = null;
		for (BlockBasic block : blocks) {
			if (previous == null || !followsDirectly(previous, block)) {
				tracked = new HashMap<>();
			}
			fold(block, tracked);
			previous = block;
		}
		removeDead(procedure, folded);
		return DONE;
	}

	/** Whether {@code next} is the block right after {@code block} in the same list. */
	private static boolean followsDirectly(BlockBasic block, BlockBasic next) {
		if (block.eContainer() != next.eContainer() || block.eContainingFeature() != next.eContainingFeature()
				|| !block.eContainingFeature().isMany()) {
			return false;
		}
		List<?> list = (List<?>) block.eContainer().eGet(block.eContainingFeature());
		return list.indexOf(next) == list.indexOf(block) + 1;
	}

	private void fold(BlockBasic block, Map<Var, Shifted> tracked) {
		for (Instruction inst : new ArrayList<>(block.getInstructions())) {
			rewriteReads(inst, tracked);

			Var target = null;
			Expression value = null;
			if (inst instanceof InstAssign) {
				target = ((InstAssign) inst).getTarget().getVariable();
				value = ((InstAssign) inst).getValue();
			} else if (inst instanceof InstStore && ((InstStore) inst).getIndexes().isEmpty()) {
				// a combinational body writes its locals with a (blocking) store
				target = ((InstStore) inst).getTarget().getVariable();
				value = ((InstStore) inst).getValue();
			} else if (inst instanceof InstLoad && ((InstLoad) inst).getIndexes().isEmpty()) {
				target = ((InstLoad) inst).getTarget().getVariable();
				Var source = ((InstLoad) inst).getSource().getVariable();
				value = source == null ? null : IrFactory.eINSTANCE.createExprVar(source);
			}

			Shifted next = null;
			if (target != null && value != null && isLocalOf(target, block) && unsignedInt(target) != null) {
				Var src = null;
				int c = 0;
				if (value instanceof ExprVar) {
					src = ((ExprVar) value).getUse().getVariable();
				} else if (value instanceof ExprBinary) {
					ExprBinary bin = (ExprBinary) value;
					boolean shiftsVarByLiteral = bin.getE1() instanceof ExprVar && bin.getE2() instanceof ExprInt;
					if (bin.getOp() == OpBinary.SHIFT_RIGHT && shiftsVarByLiteral) {
						BigInteger amount = ((ExprInt) bin.getE2()).getValue();
						if (amount.signum() >= 0 && amount.bitLength() < 24) {
							src = ((ExprVar) bin.getE1()).getUse().getVariable();
							c = amount.intValue();
						}
					}
				}
				if (src != null) {
					Shifted cur = tracked.get(src);
					if (cur != null && sameWidth(src, target)) {
						next = new Shifted(cur.base, cur.offset + c);
					} else if (cur == null && src != target && sameUnsignedWidth(src, target)) {
						next = new Shifted(src, c);
					}
				}
			}
			if (inst instanceof InstLoad && value != null) {
				// the ExprVar made above is not in the IR: release its use of the source
				IrUtil.delete(value);
			}

			// whatever this instruction writes ends the tracking that depends on it
			boolean voidCall = inst instanceof InstCall && ((InstCall) inst).getTarget() == null;
			if (voidCall) {
				tracked.clear();
			}
			for (Var written : written(inst)) {
				tracked.remove(written);
				tracked.values().removeIf(s -> s.base == written);
			}
			if (next != null) {
				tracked.put(target, next);
				folded.add(target);
			}
		}
	}

	/** Replaces each {@code trunc(N, d)} in {@code inst} of a tracked {@code d} by {@code trunc(N, X >> k)}. */
	private void rewriteReads(Instruction inst, Map<Var, Shifted> tracked) {
		if (tracked.isEmpty()) {
			return;
		}
		List<ExprTypeConv> truncs = new ArrayList<>();
		for (TreeIterator<EObject> it = inst.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof ExprTypeConv && ((ExprTypeConv) o).getTypeName().startsWith("trunc.")
					&& readOf(((ExprTypeConv) o).getExpr()) != null) {
				truncs.add((ExprTypeConv) o);
			}
		}
		for (ExprTypeConv trunc : truncs) {
			Expression read = trunc.getExpr();
			Var d = readOf(read);
			Shifted t = tracked.get(d);
			if (t == null) {
				continue;
			}
			int extra = read instanceof ExprBinary ? ((ExprInt) ((ExprBinary) read).getE2()).getValue().intValue() : 0;
			Shifted s = new Shifted(t.base, t.offset + extra);
			int n;
			try {
				n = Integer.parseInt(trunc.getTypeName().substring("trunc.".length()));
			} catch (NumberFormatException e) {
				continue;
			}
			int width = unsignedInt(s.base).getSize();
			if (n <= 0 || s.offset + n > width) {
				continue;
			}
			IrFactory ir = IrFactory.eINSTANCE;
			Expression x = ir.createExprVar(s.base);
			if (s.offset > 0) {
				ExprInt amount = ir.createExprInt(s.offset);
				amount.setComputedType(ir.createTypeInt(32, false));
				ExprBinary shift = ir.createExprBinary(x, OpBinary.SHIFT_RIGHT, amount);
				shift.setComputedType(ir.createTypeInt(width, false));
				x = shift;
			}
			// the printer must write it as a part-select; anything else keeps the local
			if (s.offset > 0 && VerilogSlice.variable(x, n, true) == null) {
				IrUtil.delete(x);
				continue;
			}
			IrUtil.delete(trunc.getExpr());
			trunc.setExpr(x);
		}
	}

	/** Whether {@code bin} shifts right by a literal that is not negative and fits in 24 bits. */
	private static boolean isSmallRightShift(ExprBinary bin) {
		if (bin.getOp() != OpBinary.SHIFT_RIGHT || !(bin.getE2() instanceof ExprInt)) {
			return false;
		}

		BigInteger amount = ((ExprInt) bin.getE2()).getValue();
		return amount.signum() >= 0 && amount.bitLength() < 24;
	}

	/** {@code s} for a read {@code s} or {@code s >> c} (a literal {@code c >= 0}) of a variable, else null. */
	private static Var readOf(Expression e) {
		if (e instanceof ExprBinary) {
			ExprBinary bin = (ExprBinary) e;
			if (!isSmallRightShift(bin)) {
				return null;
			}
			e = bin.getE1();
		}
		return e instanceof ExprVar && ((ExprVar) e).getUse() != null ? ((ExprVar) e).getUse().getVariable() : null;
	}

	private static boolean sameWidth(Var x, Var d) {
		TypeInt tx = unsignedInt(x);
		TypeInt td = unsignedInt(d);
		return tx != null && td != null && tx.getSize() == td.getSize();
	}

	private static List<Var> written(Instruction inst) {
		List<Var> vars = new ArrayList<>();
		for (EObject c : inst.eContents()) {
			if (c instanceof Def && ((Def) c).getVariable() != null) {
				vars.add(((Def) c).getVariable());
			}
		}
		if (inst instanceof InstStore && ((InstStore) inst).getTarget() != null) {
			vars.add(((InstStore) inst).getTarget().getVariable());
		}
		return vars;
	}

	private static boolean isLocalOf(Var v, BlockBasic block) {
		Procedure p = com.neosyn.models.util.EcoreHelper.getContainerOfType(block, Procedure.class);
		return p != null && p.getLocals().contains(v);
	}

	private static TypeInt unsignedInt(Var v) {
		return v.getType() instanceof TypeInt && !((TypeInt) v.getType()).isSigned() ? (TypeInt) v.getType() : null;
	}

	private static boolean sameUnsignedWidth(Var x, Var d) {
		// x is declared with a range: a port, a function parameter or a reg (a localparam is left alone)
		if (!(x instanceof com.neosyn.models.dpn.Port || x.isAssignable()
				|| x.eContainingFeature() == com.neosyn.models.ir.IrPackage.Literals.PROCEDURE__PARAMETERS)) {
			return false;
		}
		TypeInt tx = unsignedInt(x);
		TypeInt td = unsignedInt(d);
		return tx != null && td != null && tx.getSize() == td.getSize() && tx.getSize() >= 2;
	}

	/**
	 * Removes the locals of {@code candidates} that only feed each other: every read of each is inside
	 * a definition (assign) of one of them. Their definitions have no other effect, so they all go.
	 */
	private static void removeDead(Procedure procedure, Set<Var> candidates) {
		Set<Var> dead = new LinkedHashSet<>();
		for (Var d : candidates) {
			if (procedure.getLocals().contains(d) && wholeDefs(procedure, d)) {
				dead.add(d);
			}
		}
		boolean changed = true;
		while (changed) {
			changed = false;
			for (Var d : new ArrayList<>(dead)) {
				for (Use use : d.getUses()) {
					Instruction inst = com.neosyn.models.util.EcoreHelper.getContainerOfType(use, Instruction.class);
					if (inst == null || !EcoreUtil.isAncestor(procedure, inst) || !dead.contains(definedBy(inst))) {
						dead.remove(d);
						changed = true;
						break;
					}
				}
			}
		}
		for (Var d : dead) {
			for (Def def : new ArrayList<>(d.getDefs())) {
				if (def.eContainer() != null) {
					IrUtil.delete(def.eContainer());
				}
			}
		}
		for (Var d : dead) {
			procedure.getLocals().remove(d);
		}
	}

	/**
	 * Every write of {@code d} is a whole-value assign, load or index-free store in this procedure
	 * (no side effect), and nothing else reads or writes it by index.
	 */
	private static boolean wholeDefs(Procedure procedure, Var d) {
		for (Def def : d.getDefs()) {
			EObject inst = def.eContainer();
			if (!(inst instanceof InstAssign || inst instanceof InstLoad
					|| inst instanceof InstStore && ((InstStore) inst).getIndexes().isEmpty())
					|| !EcoreUtil.isAncestor(procedure, def)) {
				return false;
			}
		}
		return true;
	}

	/** The variable an assign, an index-free load or an index-free store writes whole, else null. */
	private static Var definedBy(Instruction inst) {
		if (inst instanceof InstAssign) {
			return ((InstAssign) inst).getTarget().getVariable();
		}
		if (inst instanceof InstStore && ((InstStore) inst).getIndexes().isEmpty()) {
			return ((InstStore) inst).getTarget().getVariable();
		}
		return null;
	}

}
