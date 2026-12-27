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

import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;

/**
 * A {@code return} inside a loop (a {@code while}, or a {@code for} that was not unrolled because
 * its bound is not a constant) leaves the loop AND the function. {@link EarlyReturnEliminator}
 * does not handle it. This pass gives such a procedure a single exit, at its end:
 *
 * <pre>
 * while (c) { if (k) { return v; } s; }  return w;
 * </pre>
 * becomes
 * <pre>
 * done = false;
 * while (!done &amp;&amp; c) { if (k) { result = v; done = true; } if (!done) { s; } }
 * if (!done) { result = w; done = true; }
 * return result;
 * </pre>
 * Every return becomes {@code result = v; done = true}; the statements that follow a block that
 * may have returned run under {@code if (!done)}; a loop that may return also tests
 * {@code !done}. A procedure with no return inside a loop is left as it is. Runs before SSA,
 * while the join blocks of ifs and loops are still empty; a procedure where one is not is left
 * as it is.
 *
 * <p>Verilog-2001 has no {@code return}; one inside a loop was
 * printed as an assignment to the function's name, the loop went on, and the function's last
 * return won. The Verilog pipeline runs this pass before {@link EarlyReturnEliminator}.
 *
 * <p>{@code StaleStateCallInliner} runs it on its copy of a callee,
 * in both HDL pipelines, so a function with a return in a loop can be inlined like any other.
 */
public class LoopReturnEliminator extends AbstractIrVisitor {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	private Var done;
	private Var result;

	@Override
	public Void caseProcedure(Procedure procedure) {
		this.procedure = procedure;
		if (!returnInLoop(procedure) || !joinsEmpty(procedure)) {
			return DONE;
		}
		int line = procedure.getLineNumber();
		done = ir.createVar(line, ir.createTypeBool(), fresh(procedure, "done"), true);
		procedure.getLocals().add(done);
		Type type = procedure.getReturnType();
		BlockBasic start = ir.createBlockBasic();
		start.add(ir.createInstAssign(done, ir.createExprBool(false)));
		result = null;
		if (type != null && !type.isVoid()) {
			result = ir.createVar(line, IrUtil.copy(type), fresh(procedure, "result"), true);
			procedure.getLocals().add(result);
			// a defined value on every path, so the HDL holds no register for it
			Expression zero = type.isBool() ? ir.createExprBool(false) : type.isInt() ? ir.createExprInt(0) : null;
			if (zero != null) {
				start.add(ir.createInstAssign(result, zero));
			}
		}
		rewrite(procedure.getBlocks());
		procedure.getBlocks().add(0, start);
		BlockBasic end = ir.createBlockBasic();
		end.add(ir.createInstReturn(result == null ? null : ir.createExprVar(result)));
		procedure.getBlocks().add(end);
		return DONE;
	}

	/**
	 * Rewrites the returns in {@code blocks}; true when running them may have set {@code done}.
	 * What follows such a block in the list is moved under {@code if (!done)}.
	 */
	private boolean rewrite(EList<Block> blocks) {
		for (int i = 0; i < blocks.size(); i++) {
			Block block = blocks.get(i);
			boolean mayReturn;
			if (block instanceof BlockBasic) {
				EList<Instruction> instructions = ((BlockBasic) block).getInstructions();
				int at = indexOfReturn(instructions);
				if (at < 0) {
					continue;
				}
				// an unconditional return: what follows it, here and in this list, is dead
				InstReturn ret = (InstReturn) instructions.get(at);
				while (instructions.size() > at + 1) {
					IrUtil.delete(instructions.get(instructions.size() - 1));
				}
				while (blocks.size() > i + 1) {
					IrUtil.delete(blocks.get(blocks.size() - 1));
				}
				List<Instruction> exit = new ArrayList<>();
				if (result != null && ret.getValue() != null) {
					InstAssign assign = ir.createInstAssign(result, ret.getValue());
					assign.setLineNumber(ret.getLineNumber());
					exit.add(assign);
				}
				InstAssign flag = ir.createInstAssign(done, ir.createExprBool(true));
				flag.setLineNumber(ret.getLineNumber());
				exit.add(flag);
				IrUtil.delete(ret);
				instructions.addAll(exit);
				return true;
			} else if (block instanceof BlockIf) {
				BlockIf blockIf = (BlockIf) block;
				boolean thenReturns = rewrite(blockIf.getThenBlocks());
				boolean elseReturns = rewrite(blockIf.getElseBlocks());
				mayReturn = thenReturns || elseReturns;
			} else if (block instanceof BlockWhile) {
				BlockWhile loop = (BlockWhile) block;
				mayReturn = rewrite(loop.getBlocks());
				if (mayReturn) {
					loop.setCondition(ir.createExprBinary(notDone(), OpBinary.LOGIC_AND, loop.getCondition()));
				}
			} else {
				continue;
			}
			if (mayReturn) {
				if (i < blocks.size() - 1) {
					BlockIf guard = ir.createBlockIf();
					guard.setJoinBlock(ir.createBlockBasic());
					guard.setCondition(notDone());
					guard.setLineNumber(lineOf(blocks.get(i + 1)));
					List<Block> rest = new ArrayList<>(blocks.subList(i + 1, blocks.size()));
					blocks.removeAll(rest);
					guard.getThenBlocks().addAll(rest);
					rewrite(guard.getThenBlocks());
					blocks.add(guard);
				}
				return true;
			}
		}
		return false;
	}

	private Expression notDone() {
		return ir.createExprUnary(OpUnary.LOGIC_NOT, ir.createExprVar(done));
	}

	private static int indexOfReturn(EList<Instruction> instructions) {
		for (int i = 0; i < instructions.size(); i++) {
			if (instructions.get(i) instanceof InstReturn) {
				return i;
			}
		}
		return -1;
	}

	private static int lineOf(Block block) {
		if (block instanceof BlockIf) {
			return ((BlockIf) block).getLineNumber();
		} else if (block instanceof BlockWhile) {
			return ((BlockWhile) block).getLineNumber();
		} else if (block instanceof BlockBasic && !((BlockBasic) block).getInstructions().isEmpty()) {
			return ((BlockBasic) block).getInstructions().get(0).getLineNumber();
		}
		return 0;
	}

	/** True when a return sits inside a loop of {@code procedure}. */
	public static boolean returnInLoop(Procedure procedure) {
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject object = it.next();
			if (object instanceof InstReturn) {
				for (EObject c = object.eContainer(); c != null && c != procedure; c = c.eContainer()) {
					if (c instanceof BlockWhile) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean joinsEmpty(Procedure procedure) {
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject object = it.next();
			BlockBasic join = object instanceof BlockIf ? ((BlockIf) object).getJoinBlock()
					: object instanceof BlockWhile ? ((BlockWhile) object).getJoinBlock() : null;
			if (join != null && !join.getInstructions().isEmpty()) {
				return false;
			}
		}
		return true;
	}

	private static String fresh(Procedure procedure, String hint) {
		String name = hint;
		for (int i = 0; procedure.getLocal(name) != null; i++) {
			name = hint + "_" + i;
		}
		return name;
	}
}
