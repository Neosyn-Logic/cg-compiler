/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog;

import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprTernary;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.util.EcoreHelper;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;

/**
 * The function calls whose result temporary is printed as the call itself, where it is read (HDL
 * readability): {@code transform = x2(r0) ^ x3(r1);}, not {@code x2_ret_1 = x2(r0); x3_ret_1 =
 * x3(r1); transform = x2_ret_1 ^ x3_ret_1;}. Verilog only; the IR is not changed, the printer
 * leaves the call statement and the temporary's declaration out and prints the call at the read.
 *
 * <p>Exact, for {@code t = f(args);} when all of these hold:
 * <ul>
 * <li>{@code t} is a local of the procedure printed (not a parameter), of {@code f}'s return type
 * exactly (bool, or the same width and signedness): a Verilog function call is an operand of its
 * declared width and signedness, as {@code t} is;</li>
 * <li>this call is {@code t}'s only definition, and {@code t} is read once, by a later statement
 * of the SAME list of statements (no branch, no loop in between);</li>
 * <li>no statement in between writes a variable the call reads -- an argument, a state variable
 * the function takes as an input ({@link SensitivityInputs}), or what an inlined call in the
 * arguments reads -- nor any state variable; a Verilog function has no side effect, so the call
 * gives the same value at the read;</li>
 * <li>the read is not one the printer prints as a bit- or part-select of the name (the operand of
 * a truncation or sign extension, of a bitwise and: {@code f(x)[7 : 0]} is not Verilog), nor the
 * index of an array copy loop, nor inside an assert or print (their message quotes the name).</li>
 * </ul>
 */
public final class InlinedCalls {

	private InlinedCalls() {
	}

	/** The calls to print where their temporary is read, by temporary. */
	public static Map<Var, InstCall> of(Procedure procedure) {
		Map<Var, InstCall> inlined = new HashMap<>();
		if (procedure == null) {
			return inlined;
		}
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof InstCall && inlinable(procedure, (InstCall) o, inlined)) {
				inlined.put(((InstCall) o).getTarget().getVariable(), (InstCall) o);
			}
			if (o instanceof Instruction) {
				it.prune();
			}
		}
		return inlined;
	}

	private static boolean inlinable(Procedure procedure, InstCall call, Map<Var, InstCall> inlined) {
		if (call.isAssert() || call.isPrint() || call.getTarget() == null || call.getProcedure() == null
				|| !(call.eContainer() instanceof BlockBasic)) {
			return false;
		}

		Var t = call.getTarget().getVariable();
		boolean singleUseLocal = t != null && procedure.getLocals().contains(t) && t.getDefs().size() == 1
				&& t.getUses().size() == 1;
		if (!singleUseLocal || !sameType(t.getType(), call.getProcedure().getReturnType())) {
			return false;
		}

		// the one reader must follow the call in the same block
		Use use = t.getUses().get(0);
		Instruction reader = EcoreHelper.getContainerOfType(use, Instruction.class);
		BlockBasic bb = (BlockBasic) call.eContainer();
		if (reader == null || reader.eContainer() != bb) {
			return false;
		}
		List<Instruction> list = bb.getInstructions();
		int i = list.indexOf(call);
		int j = list.indexOf(reader);
		if (i < 0 || j <= i || isPrintedSpecially(reader) || !isPrintedAsPlainName(use)) {
			return false;
		}

		// nothing in between writes what the call reads, nor any state variable
		Set<Var> reads = new HashSet<>();
		reads(call, inlined, reads);
		return !writesBetween(list.subList(i + 1, j), reads);
	}

	/** An assert or print call, or an array copy (which prints its index variable's name as the loop variable). */
	private static boolean isPrintedSpecially(Instruction reader) {
		if (reader instanceof InstCall && (((InstCall) reader).isAssert() || ((InstCall) reader).isPrint())) {
			return true;
		}

		if (reader instanceof InstLoad) {
			return ((InstLoad) reader).getTarget().getVariable().getType().isArray();
		}

		if (reader instanceof InstStore && ((InstStore) reader).getValue() instanceof ExprVar) {
			return ((ExprVar) ((InstStore) reader).getValue()).getUse().getVariable().getType().isArray();
		}
		return false;
	}

	/** Whether the use is printed as the name itself, never with a select after it. */
	private static boolean isPrintedAsPlainName(Use use) {
		EObject ref = use.eContainer();
		if (!(ref instanceof ExprVar)) {
			return false;
		}

		EObject parent = ref.eContainer();
		// a truncation or sign extension of a ternary selects each of its arms (emitTruncOrSext)
		while (parent instanceof ExprTernary && ((ExprTernary) parent).getCond() != ref) {
			ref = parent;
			parent = parent.eContainer();
		}
		if (parent instanceof ExprTypeConv) {
			String kind = ((ExprTypeConv) parent).getTypeName();
			if (kind == null || kind.startsWith("trunc") || kind.startsWith("sext")) {
				return false;
			}
		}
		return !(parent instanceof ExprBinary && ((ExprBinary) parent).getOp() == OpBinary.BITAND);
	}

	/** Whether one of the instructions writes a variable the call reads, or any state variable. */
	private static boolean writesBetween(List<Instruction> between, Set<Var> reads) {
		for (Instruction instruction : between) {
			for (TreeIterator<EObject> it = instruction.eAllContents(); it.hasNext();) {
				EObject o = it.next();
				if (o instanceof Def) {
					Var v = ((Def) o).getVariable();
					if (v == null || !v.isLocal() || reads.contains(v)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/**
	 * The variables the call reads: its arguments', the function's state inputs, and those of inlined calls among
	 * them.
	 */
	private static void reads(InstCall call, Map<Var, InstCall> inlined, Set<Var> reads) {
		reads.addAll(SensitivityInputs.ofFunction(call.getProcedure()));
		for (Expression argument : call.getArguments()) {
			if (argument instanceof ExprVar) {
				read(((ExprVar) argument).getUse().getVariable(), inlined, reads);
			}
			for (TreeIterator<EObject> it = argument.eAllContents(); it.hasNext();) {
				EObject o = it.next();
				if (o instanceof ExprVar) {
					read(((ExprVar) o).getUse().getVariable(), inlined, reads);
				}
			}
		}
	}

	private static void read(Var v, Map<Var, InstCall> inlined, Set<Var> reads) {
		reads.add(v);
		InstCall inner = inlined.get(v);
		if (inner != null) {
			reads(inner, inlined, reads);
		}
	}

	private static boolean sameType(Type t1, Type t2) {
		if (t1 == null || t2 == null) {
			return false;
		}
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

}
