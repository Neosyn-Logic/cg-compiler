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
import java.util.HashSet;
import java.util.Set;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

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
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.transform.AbstractIrVisitor;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.Void;

/**
 * A temporary that {@link ResizeExtractor} made only because Verilog cannot part-select an
 * expression is not needed when the value already HAS the width that is read (HDL readability):
 *
 * <pre>
 * w_shr_25_and_127 = w[31 : 25] &amp; 7'h7f;
 * hi = {25'b0, w_shr_25_and_127};
 * </pre>
 *
 * is {@code hi = {25'b0, w[31 : 25] & 7'h7f};}. Exact, and only then:
 * <ul>
 * <li>the temporary is one of ResizeExtractor's (never a name the designer gave), written once
 * and read once, later in the same basic block, and nothing between the two writes what the
 * value reads or calls anything (so the value is the same at the read);</li>
 * <li>the read is the whole temporary, or its truncation {@code trunc.N}, and is not itself
 * inside a conversion other than a zero extension (a slice of an expression is not Verilog; a zero
 * extension prints as a concatenation, whose items keep their own width);</li>
 * <li>the value is built only from unsigned names, sized literals, truncations and zero
 * extensions of those, {@code & | ^} and a right shift by a literal, and its own Verilog width
 * is EXACTLY the width read. Those operators give the same bits whether Verilog evaluates them
 * at their own width or zero-extends them to a wider context first (unlike {@code + - * ~ <<},
 * whose carry or inverted high bits would differ), and they are unsigned throughout.</li>
 * </ul>
 * Anything else keeps its temporary. Runs after the other folds, before the last CopyCoalescer.
 */
public class ExactWidthInliner extends AbstractIrVisitor {

	@Override
	public Void caseProcedure(Procedure procedure) {
		if (procedure == null || procedure.eContainingFeature() == DpnPackage.Literals.ACTION__SCHEDULER) {
			return DONE;
		}
		for (Var t : new ArrayList<>(procedure.getLocals())) {
			inline(procedure, t);
		}
		return DONE;
	}

	private static void inline(Procedure procedure, Var t) {
		if (!ResizeExtractor.isExtracted(t) || t.getDefs().size() != 1 || t.getUses().size() != 1) {
			return;
		}
		EObject defParent = t.getDefs().get(0).eContainer();
		if (!(defParent instanceof InstAssign) || !(defParent.eContainer() instanceof BlockBasic)) {
			return;
		}
		InstAssign assign = (InstAssign) defParent;
		BlockBasic block = (BlockBasic) assign.eContainer();
		Use use = t.getUses().get(0);
		if (!(use.eContainer() instanceof ExprVar)) {
			return;
		}
		ExprVar read = (ExprVar) use.eContainer();
		Instruction reader = containingInstruction(read);
		// a check or a print names what it reads in its message: it keeps the temporary
		if (reader == null || reader instanceof InstCall || reader.eContainer() != block) {
			return;
		}
		int from = block.getInstructions().indexOf(assign), to = block.getInstructions().indexOf(reader);
		if (to <= from) {
			return;
		}
		Set<Var> reads = new HashSet<>();
		collectReads(assign.getValue(), reads);
		for (int k = from + 1; k < to; k++) {
			if (writesOrCalls(block.getInstructions().get(k), reads)) {
				return;
			}
		}

		// the expression the value replaces, and the width read there
		Expression site = read;
		Integer wanted = unsignedWidth(t.getType());
		if (read.eContainer() instanceof ExprTypeConv) {
			ExprTypeConv conv = (ExprTypeConv) read.eContainer();
			Integer n = convWidth(conv, "trunc");
			if (n != null) {
				site = conv;
				wanted = n;
			}
			// else the read itself is the site; the check below admits only a zero extension around it
		}
		if (wanted == null) {
			return;
		}
		// under a conversion only a zero extension, which prints as a concatenation {k'b0, value}:
		// a concatenation item has exactly its own width. A truncation or a sign extension
		// part-selects its operand, which an expression cannot be.
		if (site.eContainer() instanceof ExprTypeConv && convWidth((ExprTypeConv) site.eContainer(), "zext") == null) {
			return;
		}
		Integer width = width(assign.getValue());
		if (width == null || !width.equals(wanted)) {
			return;
		}
		// the printer sizes a zero extension's {k'b0, ..} from its operand's IR type: that type must say
		// the same width as the Verilog the value prints
		Type valueType = TypeUtil.getType(assign.getValue());
		if (!(valueType instanceof TypeInt) || ((TypeInt) valueType).getSize() != width) {
			return;
		}
		Expression value = assign.getValue();
		EcoreUtil.replace(site, value);
		if (site != read) {
			IrUtil.delete(site);
		} else {
			IrUtil.delete(read);
		}
		IrUtil.delete(assign);
		procedure.getLocals().remove(t);
	}

	/**
	 * The Verilog width of {@code e} when it is one of the exact forms (see the class comment), else
	 * null.
	 */
	static Integer width(Expression e) {
		if (e instanceof ExprVar) {
			return unsignedWidth(((ExprVar) e).getUse().getVariable().getType());
		}
		if (e instanceof ExprInt) {
			ExprInt lit = (ExprInt) e;
			return lit.getValue().signum() >= 0 ? unsignedWidth(lit.getComputedType()) : null;
		}
		if (e instanceof ExprTypeConv) {
			ExprTypeConv conv = (ExprTypeConv) e;
			Integer n = convWidth(conv, "trunc");
			if (n == null) {
				n = convWidth(conv, "zext");
			}
			// the operand must itself be exact and unsigned (a slice of a signed name is unsigned in
			// Verilog, but its value then depends on how the printer re-signs it: left alone)
			return n != null && width(conv.getExpr()) != null ? n : null;
		}
		if (e instanceof ExprBinary) {
			ExprBinary bin = (ExprBinary) e;
			OpBinary op = bin.getOp();
			if (op == OpBinary.BITAND || op == OpBinary.BITOR || op == OpBinary.BITXOR) {
				Integer a = width(bin.getE1()), b = width(bin.getE2());
				return a == null || b == null ? null : Math.max(a, b);
			}
			if (op == OpBinary.SHIFT_RIGHT && bin.getE2() instanceof ExprInt) {
				return width(bin.getE1());
			}
		}
		return null;
	}

	/** N for a conversion {@code kind.N}, else null. */
	private static Integer convWidth(ExprTypeConv conv, String kind) {
		String name = conv.getTypeName();
		if (name == null || !name.startsWith(kind + ".")) {
			return null;
		}
		try {
			return Integer.parseInt(name.substring(kind.length() + 1));
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	private static Integer unsignedWidth(Type type) {
		if (type instanceof TypeInt && !((TypeInt) type).isSigned()) {
			return ((TypeInt) type).getSize();
		}
		return null;
	}

	private static Instruction containingInstruction(EObject o) {
		EObject e = o;
		while (e != null && !(e instanceof Instruction)) {
			e = e.eContainer();
		}
		return (Instruction) e;
	}

	private static void collectReads(EObject o, Set<Var> into) {
		if (o instanceof ExprVar) {
			into.add(((ExprVar) o).getUse().getVariable());
		}
		for (TreeIterator<EObject> it = o.eAllContents(); it.hasNext();) {
			EObject e = it.next();
			if (e instanceof Use) {
				into.add(((Use) e).getVariable());
			}
		}
	}

	/** Whether {@code o} defines one of {@code vars}, or holds a call other than a print or a check. */
	private static boolean writesOrCalls(EObject o, Set<Var> vars) {
		if (effectful(o) || (o instanceof Def && vars.contains(((Def) o).getVariable()))) {
			return true;
		}
		for (TreeIterator<EObject> it = o.eAllContents(); it.hasNext();) {
			EObject e = it.next();
			if (effectful(e) || (e instanceof Def && vars.contains(((Def) e).getVariable()))) {
				return true;
			}
		}
		return false;
	}

	private static boolean effectful(EObject o) {
		return o instanceof InstCall && !((InstCall) o).isPrint() && !((InstCall) o).isAssert();
	}
}
