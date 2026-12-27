/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.neosyn.cg.internal.compiler.passes.SchedulerArrayForwarder;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;

/**
 * A scheduler's local array copy is forwarded (each element store becomes {@code on/k/v} temporaries
 * and each later element load gains an {@code if}) only when every use of the copy is an element
 * load or the whole-array copy out. A copy that is also used whole -- here assigned to another
 * local -- is left alone, because the forward deletes the element stores and the whole use would
 * then read a copy that never saw them.
 *
 * <p>Both directions are checked: the element-only copy IS forwarded (so a pass that does nothing
 * fails) and the whole-use copy is NOT (so a pass that always forwards fails).
 */
public class SchedulerArrayForwarderTest {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	private static Procedure procedure(boolean usedWhole) {
		Procedure proc = ir.createProcedure("sched", 1, ir.createTypeVoid());
		BlockBasic block = ir.createBlockBasic();
		proc.getBlocks().add(block);

		Var copy = ir.createVar(1, ir.createTypeArray(ir.createTypeInt(8, false), 4), "copy", true);
		Var other = ir.createVar(1, ir.createTypeArray(ir.createTypeInt(8, false), 4), "other", true);
		Var index = ir.createVar(1, ir.createTypeInt(2, false), "idx", true);
		Var got = ir.createVar(1, ir.createTypeInt(8, false), "got", true);
		proc.getLocals().add(copy);
		proc.getLocals().add(other);
		proc.getLocals().add(index);
		proc.getLocals().add(got);

		// copy[idx] = 5;  got = copy[idx];  (and, if usedWhole, other = copy;)
		block.add(ir.createInstStore(1, copy, List.<Expression>of(ir.createExprVar(index)), ir.createExprInt(5)));
		block.add(ir.createInstLoad(2, got, copy, List.<Expression>of(ir.createExprVar(index))));
		if (usedWhole) {
			block.add(ir.createInstAssign(other, ir.createExprVar(copy)));
		}
		return proc;
	}

	private static int stores(Procedure proc) {
		int n = 0;
		for (Instruction inst : proc.getFirst().getInstructions()) {
			if (inst instanceof InstStore) {
				n++;
			}
		}
		return n;
	}

	private static boolean hasForwardTemps(Procedure proc) {
		return proc.getLocals().stream().anyMatch(v -> v.getName().startsWith("fwd_"));
	}

	@Test
	public void elementOnlyCopyIsForwarded() {
		Procedure proc = procedure(false);
		new SchedulerArrayForwarder().doSwitch(proc);
		assertEquals("the element store is replaced by on/k/v assignments", 0, stores(proc));
		assertTrue("the forward temporaries exist", hasForwardTemps(proc));
	}

	@Test
	public void copyUsedWholeIsNotForwarded() {
		Procedure proc = procedure(true);
		new SchedulerArrayForwarder().doSwitch(proc);
		assertEquals("a copy used whole keeps its element store", 1, stores(proc));
		assertTrue("no forward temporaries are made for a copy used whole", !hasForwardTemps(proc));
	}
}
