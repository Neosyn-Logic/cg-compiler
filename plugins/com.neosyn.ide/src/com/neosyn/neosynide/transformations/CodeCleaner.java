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
import java.util.Iterator;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstPhi;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.transform.PhiRemoval;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;

/**
 * An IR clean-up pass run to a fixpoint over each procedure: it inlines single-use
 * assignments and scalar loads into their uses (folding boolean guards as it goes via
 * {@link ConstantFolder}), drops instructions whose target is then unused, and removes
 * emptied blocks and dead locals. Shrinks the IR before HDL/bytecode emission.
 */
public class CodeCleaner extends AbstractIrVisitor {

	private boolean changed;

	@Override
	public Void caseBlockBasic(BlockBasic block) {
		visit(block.getInstructions());

		if (block.getInstructions().isEmpty()) {
			delete(block);
		}
		return DONE;
	}

	@Override
	public Void caseBlockIf(BlockIf blockIf) {
		doSwitch(blockIf.getJoinBlock());
		visit(blockIf.getThenBlocks());
		visit(blockIf.getElseBlocks());

		Expression condition = blockIf.getCondition();
		if (ConstantFolder.isTrue(condition) || ConstantFolder.isFalse(condition)) {
			foldConstantIf(blockIf, ConstantFolder.isTrue(condition));
		} else if (blockIf.getThenBlocks().isEmpty() && blockIf.getElseBlocks().isEmpty()
				&& blockIf.getJoinBlock() == null) {
			delete(blockIf);
		}

		return DONE;
	}

	/**
	 * Replaces an if whose condition folded to a constant by the branch that runs (TRAPS T116:
	 * the HDL printed `if (1'b1)` / `if (to_boolean('1'))` around it, and the branch that can
	 * never run below it). Each join phi becomes an assignment of the taken branch's value --
	 * the assignment {@link PhiRemoval} would have made -- and the other branch is deleted with
	 * the condition, updating def/use chains.
	 */
	private void foldConstantIf(BlockIf blockIf, boolean taken) {
		int index = taken ? 0 : 1;
		List<Block> replacement = new ArrayList<>(taken ? blockIf.getThenBlocks() : blockIf.getElseBlocks());
		BlockBasic join = blockIf.getJoinBlock();
		if (join != null) {
			for (Instruction inst : new ArrayList<>(join.getInstructions())) {
				if (inst.isInstPhi()) {
					InstPhi phi = (InstPhi) inst;
					InstAssign assign = IrFactory.eINSTANCE.createInstAssign(phi.getTarget().getVariable(),
							PhiRemoval.valueOf(phi, index));
					join.getInstructions().add(join.indexOf(phi), assign);
					delete(phi);
				}
			}
			replacement.add(join);
		}

		List<Block> blocks = EcoreHelper.getContainingList(blockIf);
		blocks.addAll(blocks.indexOf(blockIf) + 1, replacement);
		delete(blockIf);
	}

	@Override
	public Void caseBlockWhile(BlockWhile blockWhile) {
		BlockBasic join = blockWhile.getJoinBlock();
		visit(blockWhile.getBlocks());
		doSwitch(join);

		if (blockWhile.getBlocks().isEmpty()) {
			// if the join's phi target are all used only within this while, delete it
			for (Instruction inst : join.getInstructions()) {
				if (inst.isInstPhi()) {
					InstPhi phi = (InstPhi) inst;
					for (Use use : phi.getTarget().getVariable().getUses()) {
						if (!EcoreUtil.isAncestor(blockWhile, use)) {
							return DONE;
						}
					}
				}
			}

			delete(blockWhile);
		}

		return DONE;
	}

	@Override
	public Void caseInstAssign(InstAssign assign) {
		Var target = assign.getTarget().getVariable();
		Expression value = assign.getValue();
		List<Use> uses = target.getUses();
		if (uses.size() >= 2 && value.isExprBinary()) {
			// do not expand arithmetic expressions used in at least 2 places
			return DONE;
		}
		if (!InlineWidth.keepsFlippedBits(target, value, uses)) {
			// A `~` flips every bit of the width it is computed at: the variable's. Inlined in its place it
			// takes the width of whatever surrounds it, so one variable read two values: with a u8 m of 255,
			// `i32 t = ~m;` was -256 where it was stored and 0 where it was printed. Keep the variable.
			return DONE;
		}
		if (!uses.isEmpty() && tooDeep(value, uses)) {
			// Keep this assignment as a named temporary: inlining it would nest the use deeper
			// than MAX_DEPTH. An unrolled 1024-step accumulation (`s = s + i`) otherwise became ONE
			// expression 1024 deep, and the recursive passes after this one overflowed the stack
			// -- VHDL from 768 steps, Verilog at 1024 (TRAPS T125). A temporary every MAX_DEPTH
			// levels is also what a person would write.
			return DONE;
		}

		if (!uses.isEmpty()) {
			for (Use use : uses) {
				Expression expr = IrUtil.copy(value);
				if (needsTargetWidth(target, expr, use)) {
					keepTargetWidth(target, expr);
				}
				expr = keepTargetTruncation(target, expr);
				expr = keepTargetType(target, expr, use);
				EcoreUtil.replace(use.eContainer(), expr);
				tryFoldExpression(expr);
			}
			target.getUses().clear();
		}

		// nobody uses the target variable after this instruction/block
		// we can safely remove
		clean(target, assign);

		return DONE;
	}

	@Override
	public Void caseInstLoad(InstLoad load) {
		Var target = load.getTarget().getVariable();
		if (!target.getType().isArray() && load.getIndexes().isEmpty()) {
			// only replace if load of scalar
			Var source = load.getSource().getVariable();
			for (Use use : target.getUses()) {
				Expression expr = keepTargetType(target, IrFactory.eINSTANCE.createExprVar(source), use);
				EcoreUtil.replace(use.eContainer(), expr);
			}
			target.getUses().clear();
		}

		if (target.getUses().isEmpty()) {
			// nobody uses the target variable after this instruction/block
			// we can safely remove
			clean(target, load);
		}

		return DONE;
	}

	@Override
	public Void caseInstPhi(InstPhi phi) {
		Var target = phi.getTarget().getVariable();
		if (!target.isUsed()) {
			clean(target, phi);
		}

		return DONE;
	}

	@Override
	public Void caseInstStore(InstStore store) {
		return DONE;
	}

	@Override
	public Void caseProcedure(Procedure procedure) {
		changed = true;
		while (changed) {
			changed = false;
			visit(procedure.getBlocks());
		}

		// last: removes locals not used by any instruction
		Iterator<Var> it = procedure.getLocals().iterator();
		while (it.hasNext()) {
			Var local = it.next();
			if (!local.isDefined() && !local.isUsed()) {
				it.remove();
			}
		}

		return DONE;
	}

	/**
	 * How deep an inlined expression may nest. Well below where the recursive expression passes
	 * ran out of stack (VHDL from about 768 levels), and above anything the example designs
	 * produce: at 64 the sold RISC-V core's HDL changed (a temporary kept, every later name
	 * renumbered); at 128 every example is byte-identical. Measured 2026-09-29.
	 */
	private static final int MAX_DEPTH = 128;

	/** Would inlining {@code value} at any of {@code uses} nest an expression deeper than MAX_DEPTH? */
	private static boolean tooDeep(Expression value, List<Use> uses) {
		int depth = depth(value);
		for (Use use : uses) {
			int nesting = 0;
			for (EObject c = use.eContainer().eContainer(); c instanceof Expression; c = c.eContainer()) {
				nesting++;
			}
			if (nesting + depth > MAX_DEPTH) {
				return true;
			}
		}
		return false;
	}

	/** Levels of expression nesting in {@code expr}; a leaf is 1. */
	private static int depth(Expression expr) {
		int max = 0;
		for (EObject child : expr.eContents()) {
			if (child instanceof Expression) {
				max = Math.max(max, depth((Expression) child));
			}
		}
		return max + 1;
	}

	/**
	 * TRAPS T331. A value NARROWER than the variable it is inlined in place of (`u16 d = c ? 2 : 1`,
	 * the ternary is a u2; `u16 d = a.read()` with a u2 port), or of the other signedness
	 * (`int<16> d = c ? 2 : 1`), changes the meaning of an expression whose result depends on its
	 * operands' width or sign. `(u16) (0 - d)` was typed `0 - u2` = u3: it wrapped to 6 and the
	 * cast zero-extended 6, where the language (and the simulator) compute `0 - u16` = u17 and
	 * give 65534. Both HDL backends went wrong the same way. The inlined copy gets the
	 * conversion the variable implied -- a zero/sign extension to the variable's width, plus a
	 * signed/unsigned conversion -- only where it can matter:
	 * <ul>
	 * <li>another signedness, at any use inside an expression (a signed subtraction, compare or
	 * shift is not the unsigned one) and wherever the bits are read as a number or widened (a print,
	 * an argument, a wider target): {@code i8 s = m;} printed 255;</li>
	 * <li>a narrower value, below a `-` or a `~` (see {@link #widthSensitive}). `+`, `*`,
	 * compares and shifts give the same value at either width, and a widening everywhere would
	 * only clutter the HDL.</li>
	 * </ul>
	 * A literal is left to {@link #keepTargetWidth}; a wider value to {@link #keepTargetTruncation}.
	 */
	private static Expression keepTargetType(Var target, Expression expr, Use use) {
		Type to = target.getType();
		if (to == null || !to.isInt() || expr.isExprInt()) {
			return expr;
		}
		Type from = TypeUtil.getType(expr);
		if (from == null || !from.isInt()) {
			return expr;
		}
		boolean read = use.eContainer().eContainer() instanceof Expression
				|| !InlineWidth.isSameWidthAssignment(target, use);
		boolean sign = ((TypeInt) from).isSigned() != ((TypeInt) to).isSigned() && read;
		boolean narrower = TypeUtil.getSize(from) < TypeUtil.getSize(to) && widthSensitive(use);
		if (!sign && !narrower) {
			return expr;
		}
		return IrFactory.eINSTANCE.cast(IrUtil.copy(to), from, expr, false);
	}

	/**
	 * Is the value read at {@code use} an operand, directly or through other operators, of a
	 * subtraction or a `~`? Those two wrap or flip the bits above the operand's own width, so the
	 * result of the whole expression depends on whether the operand is the variable or a
	 * narrower value inlined in its place. A cast in between fixes the width itself: the walk
	 * stops there.
	 */
	private static boolean widthSensitive(Use use) {
		for (EObject c = use.eContainer().eContainer(); c instanceof Expression; c = c.eContainer()) {
			if (c instanceof ExprResize) {
				return false;
			}
			if (c instanceof ExprUnary && ((ExprUnary) c).getOp() == OpUnary.BITNOT
					|| c instanceof ExprBinary && ((ExprBinary) c).getOp() == OpBinary.MINUS) {
				return true;
			}
		}
		return false;
	}

	private static boolean needsTargetWidth(Var target, Expression value, Use use) {
		return widthSensitive(use) || isSigned(target) && !addsToUnsigned(value, use);
	}

	/**
	 * Is {@code value}, a number that is not negative, added to or multiplied by an unsigned value at
	 * {@code use}, with no cast around? The result is then the same number whichever way the literal
	 * is typed, and the unsigned one reads better: `wa == REG + i` in an unrolled loop stays a 9-bit
	 * compare instead of a 33-bit signed one.
	 */
	private static boolean addsToUnsigned(Expression value, Use use) {
		EObject read = use.eContainer();
		if (!isNonNegative(value) || !(read.eContainer() instanceof ExprBinary)) {
			return false;
		}
		ExprBinary binary = (ExprBinary) read.eContainer();
		if (binary.getOp() != OpBinary.PLUS && binary.getOp() != OpBinary.TIMES) {
			return false;
		}
		Expression other = binary.getE1() == read ? binary.getE2() : binary.getE1();
		return isUnsigned(TypeUtil.getType(other)) && !isCast(binary);
	}

	private static boolean isNonNegative(Expression value) {
		return value instanceof ExprInt && ((ExprInt) value).getValue().signum() >= 0;
	}

	private static boolean isUnsigned(Type type) {
		return type != null && type.isInt() && !((TypeInt) type).isSigned();
	}

	/** True when a cast is around {@code expression}, in the expression it is part of. */
	private static boolean isCast(Expression expression) {
		for (EObject c = expression; c instanceof Expression; c = c.eContainer()) {
			if (c instanceof ExprResize) {
				return true;
			}
		}
		return false;
	}

	private static boolean isSigned(Var variable) {
		Type type = variable.getType();
		return type != null && type.isInt() && ((TypeInt) type).isSigned();
	}

	/**
	 * TRAPS T205. A literal inlined in place of a variable keeps the VARIABLE's width. Typed by
	 * its own natural width, `u4 m = 1; ... (r & ~m) | (b & m)` became `~1` of type u1, so
	 * `r & ~1` was typed (and emitted) as ONE bit and the merge dropped bits 3..1 -- the type
	 * adapter that sizes literals by their context runs after this pass, and the context it
	 * sees was already computed from the 1-bit literal. A literal wider than the variable is
	 * left alone (the type adapter masks it as before).
	 *
	 * Only below a `~` or a `-` (T331, {@link #widthSensitive}): the variable's bits above the
	 * literal's natural width are 0, `~` turns them into ones and an unsigned `-` wraps into them.
	 * `&`, `|`, `^`, `+` and shifts give the same value at either width, and typing every inlined
	 * literal by its variable widened readable temps (`u64 n = 0; n << 1` became a 65-bit
	 * temporary) for nothing.
	 *
	 * <p>A SIGNED variable's literal keeps its type too (but see {@link #addsToUnsigned}): typed by its
	 * own it is unsigned, so `i8 g = 127; g++;` became the unsigned `(u8) (127 + 1)`, which widens to 128
	 * where the language (and the simulator) read -128.
	 */
	private static void keepTargetWidth(Var target, Expression expr) {
		boolean literal = expr instanceof ExprInt && target.getType() != null && target.getType().isInt();
		if (literal && (expr.getComputedType() == null || isSigned(target))) {
			int size = TypeUtil.getSize(target.getType());
			if (TypeUtil.getSize(((ExprInt) expr).getValue()) <= size) {
				expr.setComputedType(IrUtil.copy(target.getType()));
			}
		}
	}

	/**
	 * TRAPS T277. An assignment to a NARROWER variable truncates (`i4 g = a + b`: the sum is an
	 * i5, `g` keeps its low 4 bits, and the simulator wraps 7 + 7 to -2). The variable's register
	 * did that truncation; inlining the value in place of the variable dropped it, so both HDL
	 * backends used the full i5 (14) wherever `g` was read. The inlined copy gets the cast the
	 * assignment implied -- the same resize (+ sign conversion) an explicit `(i4)` builds. A value
	 * no wider than the variable is left alone: widening is done by the use's own context.
	 */
	private static Expression keepTargetTruncation(Var target, Expression expr) {
		Type to = target.getType();
		if (to == null || !to.isInt() || expr.isExprInt()) {
			return expr;
		}
		Type from = TypeUtil.getType(expr);
		if (from == null || !from.isInt() || TypeUtil.getSize(from) <= TypeUtil.getSize(to)) {
			return expr;
		}
		return IrFactory.eINSTANCE.cast(IrUtil.copy(to), from, expr, false);
	}

	private void clean(Var target, Instruction instruction) {
		delete(instruction);
		EcoreUtil.remove(target);
	}

	@Override
	protected void delete(EObject eObject) {
		super.delete(eObject);
		changed = true;
	}

	private void tryFoldExpression(Expression expr) {
		EObject cter = expr.eContainer();
		while (cter instanceof Expression) {
			expr = (Expression) cter;
			cter = expr.eContainer();
		}

		Expression constant = new ConstantFolder().doSwitch(expr);
		if (constant != expr) {
			// sets new expression, in place: a call's arguments are a LIST feature, and eSet on it
			// wants a whole collection -- `bool b = false; assert(!b);` crashed generate (TRAPS T164)
			EcoreUtil.replace(expr, constant);

			// removes old expression
			delete(expr);
		}
	}

	@Override
	protected <T extends EObject> Void visit(EList<T> objects) {
		int i = objects.size() - 1;
		while (i >= 0) {
			int size = objects.size();
			if (size == 0) {
				break;
			}

			T object = objects.get(i);
			doSwitch(object);
			if (objects.size() <= size) {
				// either there are the same number of objects
				// or one was removed
				i--;
			}
		}
		return DONE;
	}

}
