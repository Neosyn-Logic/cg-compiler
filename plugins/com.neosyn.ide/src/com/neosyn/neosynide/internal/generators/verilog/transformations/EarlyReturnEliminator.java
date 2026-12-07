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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;

import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.Void;

/**
 * TRAPS T207. A Verilog-2001 function has no {@code return}: the printer emits each one as an
 * assignment to the function's name, which does not leave the function. So
 * {@code if (v > 0) { return v; } return 0;} became {@code if (v > 0) clampPos = v; clampPos = 0;}
 * and the LAST return always won -- a CORDIC port's round-and-saturate helper returned 0x7fff for
 * every input while the simulator (and VHDL, whose {@code return} does exit) were right.
 *
 * <p>This pass restructures a procedure so that no statement follows a {@code return} on any
 * path: the blocks after an {@code if} whose branch returns move into the branch(es) that fall
 * through ({@code if (v > 0) clampPos = v; else clampPos = 0;}). A branch that falls through
 * while the other returns gets the blocks without a copy; only when both fall through (the
 * return is deeper) are they duplicated. Statements after an unconditional return are dead and
 * dropped. Runs before SSA, while an {@code if}'s join block is still empty; an {@code if}
 * whose join holds instructions, or a return inside a loop, is left as it was.
 */
public class EarlyReturnEliminator extends AbstractIrVisitor {

	@Override
	public Void caseProcedure(Procedure procedure) {
		this.procedure = procedure;
		if (containsReturn(procedure.getBlocks())) {
			normalize(procedure.getBlocks());
		}
		return DONE;
	}

	private void normalize(EList<Block> blocks) {
		for (int i = 0; i < blocks.size(); i++) {
			Block block = blocks.get(i);
			if (block instanceof BlockBasic) {
				if (truncateAfterReturn((BlockBasic) block)) {
					// an unconditional return: whatever follows it in this list is dead
					removeFrom(blocks, i + 1);
					return;
				}
				continue;
			}
			if (!(block instanceof BlockIf)) {
				continue; // a loop: left as it was (see the class comment)
			}
			BlockIf blockIf = (BlockIf) block;
			normalize(blockIf.getThenBlocks());
			normalize(blockIf.getElseBlocks());
			boolean last = i == blocks.size() - 1;
			if (last || !containsReturn(List.of(blockIf)) || !isEmpty(blockIf.getJoinBlock())) {
				continue;
			}

			List<Block> rest = new ArrayList<>(blocks.subList(i + 1, blocks.size()));
			removeFrom(blocks, i + 1);
			boolean thenReturns = alwaysReturns(blockIf.getThenBlocks());
			boolean elseReturns = alwaysReturns(blockIf.getElseBlocks());
			if (!thenReturns && !elseReturns) {
				blockIf.getThenBlocks().addAll(new ArrayList<>(IrUtil.copy(rest)));
				blockIf.getElseBlocks().addAll(rest);
			} else if (!thenReturns) {
				blockIf.getThenBlocks().addAll(rest);
			} else if (!elseReturns) {
				blockIf.getElseBlocks().addAll(rest);
			} // else both branches return: the rest is dead and stays removed
			normalize(blockIf.getThenBlocks());
			normalize(blockIf.getElseBlocks());
			return;
		}
	}

	/** Drops the instructions after a return in this block; true if it holds one. */
	private static boolean truncateAfterReturn(BlockBasic block) {
		EList<Instruction> instructions = block.getInstructions();
		for (int i = 0; i < instructions.size(); i++) {
			if (instructions.get(i) instanceof InstReturn) {
				while (instructions.size() > i + 1) {
					instructions.remove(instructions.size() - 1);
				}
				return true;
			}
		}
		return false;
	}

	private static void removeFrom(EList<Block> blocks, int from) {
		while (blocks.size() > from) {
			blocks.remove(blocks.size() - 1);
		}
	}

	/** True when every path through these blocks ends in a return. */
	private static boolean alwaysReturns(List<Block> blocks) {
		if (blocks.isEmpty()) {
			return false;
		}
		Block last = blocks.get(blocks.size() - 1);
		if (last instanceof BlockBasic) {
			for (Instruction instruction : ((BlockBasic) last).getInstructions()) {
				if (instruction instanceof InstReturn) {
					return true;
				}
			}
			return false;
		}
		if (last instanceof BlockIf) {
			BlockIf blockIf = (BlockIf) last;
			return alwaysReturns(blockIf.getThenBlocks()) && alwaysReturns(blockIf.getElseBlocks());
		}
		return false;
	}

	private static boolean containsReturn(List<? extends EObject> objects) {
		for (EObject object : objects) {
			if (object instanceof InstReturn) {
				return true;
			}
			for (TreeIterator<EObject> it = object.eAllContents(); it.hasNext();) {
				if (it.next() instanceof InstReturn) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isEmpty(BlockBasic join) {
		return join == null || join.getInstructions().isEmpty();
	}
}
