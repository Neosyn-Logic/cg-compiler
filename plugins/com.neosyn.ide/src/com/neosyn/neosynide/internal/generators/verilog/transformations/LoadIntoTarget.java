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
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;

/**
 * An array read goes through a temporary when its value is then copied somewhere.
 *
 * <p>For example:
 *
 * <pre>
 * CONTENTS_0_1 = CONTENTS[$unsigned(index)];
 * data = CONTENTS_0_1;
 * </pre>
 *
 * <p>(every AES S-box). A person writes {@code data = CONTENTS[index];}. This pass loads straight
 * into the copy's target when that prints the same assignment: the temporary is a local written
 * by that load only and read by that copy only, the copy comes right after the load, has the
 * temporary's type, and is a blocking {@code =} (a local, or a combinational or scheduler
 * process) -- the load prints {@code =}, so a register's {@code <=} keeps its temporary.
 */
public class LoadIntoTarget extends AbstractIrVisitor {

	@Override
	public Void caseProcedure(Procedure procedure) {
		if (procedure == null) {
			return DONE;
		}
		boolean blockingProcess = procedure.eContainingFeature() == DpnPackage.Literals.ACTION__COMBINATIONAL
				|| procedure.eContainingFeature() == DpnPackage.Literals.ACTION__SCHEDULER;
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
		for (BlockBasic block : blocks) {
			List<Instruction> insts = block.getInstructions();
			for (int i = 0; i + 1 < insts.size(); i++) {
				if (!(insts.get(i) instanceof InstLoad) || !(insts.get(i + 1) instanceof InstStore)) {
					continue;
				}
				InstLoad load = (InstLoad) insts.get(i);
				InstStore copy = (InstStore) insts.get(i + 1);
				Var t = load.getTarget().getVariable();
				Var x = copy.getTarget().getVariable();
				if (t == null || x == null || t == x || !procedure.getLocals().contains(t) || t.getDefs().size() != 1
						|| t.getUses().size() != 1 || !(copy.getValue() instanceof ExprVar)
						|| ((ExprVar) copy.getValue()).getUse().getVariable() != t || !copy.getIndexes().isEmpty()
						|| !scalarSame(t.getType(), x.getType()) || !(x.isLocal() || blockingProcess)
						|| load.getSource().getVariable() == x) {
					continue;
				}
				load.getTarget().setVariable(x);
				IrUtil.delete(copy);
				procedure.getLocals().remove(t);
			}
		}
		return DONE;
	}

	private static boolean scalarSame(Type a, Type b) {
		boolean bothBool = a.isBool() && b.isBool();
		boolean sameInt = a instanceof TypeInt && b instanceof TypeInt
				&& ((TypeInt) a).getSize() == ((TypeInt) b).getSize()
				&& ((TypeInt) a).isSigned() == ((TypeInt) b).isSigned();
		return bothBool || sameInt;
	}
}
