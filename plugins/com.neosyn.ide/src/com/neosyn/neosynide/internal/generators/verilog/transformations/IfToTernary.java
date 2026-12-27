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

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com.neosyn.models.dpn.DpnPackage;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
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
 * A C⏚ conditional expression, {@code c ? a : b}, reaches the back end as an if that writes a
 * temporary in each branch, read once right after:
 *
 * <pre>
 * if (nackr) begin
 *   tmp_if_2 = I2cDefs_ST_NACK;
 * end else begin
 *   tmp_if_2 = I2cDefs_ST_OK;
 * end
 * rsp &lt;= {tmp_if_2, 8'b0};
 * </pre>
 *
 * A person writes {@code rsp <= {(nackr ? I2cDefs_ST_NACK : I2cDefs_ST_OK), 8'b0};}. This pass
 * puts the conditional back where the temporary is read, when that is exact:
 * <ul>
 * <li>each branch is the one assignment of the temporary, a local written nowhere else and read
 * exactly once, later in the same code, and nothing between the if and that read writes what the
 * condition or the branch values read, or calls anything (so they read the same values there);</li>
 * <li>the read is not under a part-select (Verilog cannot slice an expression);</li>
 * <li>each branch value is a constant or a variable of exactly the temporary's type, so the
 * conditional has the temporary's width and sign wherever it lands (a literal that is narrower
 * only gets zero bits, as the assignment gave it).</li>
 * </ul>
 * Anything else keeps its temporary.
 */
public class IfToTernary extends AbstractIrVisitor {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	@Override
	public Void caseProcedure(Procedure procedure) {
		if (procedure == null || procedure.eContainingFeature() == DpnPackage.Literals.ACTION__SCHEDULER) {
			return DONE;
		}
		List<BlockIf> ifs = new ArrayList<>();
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof BlockIf) {
				ifs.add((BlockIf) o);
			}
			if (o instanceof Instruction) {
				it.prune();
			}
		}
		// innermost first: a folded inner if can leave its enclosing branch a single assignment
		for (int i = ifs.size() - 1; i >= 0; i--) {
			fold(procedure, ifs.get(i));
		}
		return DONE;
	}

	private static void fold(Procedure procedure, BlockIf block) {
		if (block.eContainer() == null || (block.getJoinBlock() != null && !block.getJoinBlock().getInstructions().isEmpty())) {
			return;
		}
		InstAssign then = onlyAssign(block.getThenBlocks());
		InstAssign other = onlyAssign(block.getElseBlocks());
		if (then == null || other == null) {
			return;
		}
		Var t = then.getTarget().getVariable();
		if (t != other.getTarget().getVariable() || !procedure.getLocals().contains(t) || t.getDefs().size() != 2
				|| t.getUses().size() != 1 || !fits(then.getValue(), t.getType()) || !fits(other.getValue(), t.getType())) {
			return;
		}
		Use use = t.getUses().get(0);
		ExprVar read = (ExprVar) use.eContainer();
		Instruction reader = containingInstruction(read);
		// a check or a print names what it reads in its message: it keeps the temporary
		if (reader == null || reader instanceof InstCall || read.eContainer() instanceof ExprResize
				|| !quietUntil(block, reader)) {
			return;
		}
		// the printer part-selects a name under a truncation: an expression there would print as
		// `{5'b0, inp}[2 : 0]`, which Verilog does not allow, so only names go under one (or under a
		// sign extension or a resize)
		if ((!plainFit(then.getValue(), t.getType()) || !plainFit(other.getValue(), t.getType())) && underSlicing(read)) {
			return;
		}
		Expression ternary = ir.createExprTernary(block.getCondition(), then.getValue(), other.getValue());
		EcoreUtil.replace(read, ternary);
		IrUtil.delete(read);
		IrUtil.delete(block);
		procedure.getLocals().remove(t);
	}

	/** The single assignment the blocks hold, or null if they hold anything else. */
	private static InstAssign onlyAssign(List<Block> blocks) {
		InstAssign found = null;
		for (Block b : blocks) {
			if (!(b instanceof BlockBasic)) {
				return null;
			}
			for (Instruction inst : ((BlockBasic) b).getInstructions()) {
				if (found != null || !(inst instanceof InstAssign)) {
					return null;
				}
				found = (InstAssign) inst;
			}
		}
		return found;
	}

	private static boolean underSlicing(EObject e) {
		for (EObject o = e.eContainer(); o instanceof Expression; o = o.eContainer()) {
			// a truncation part-selects each branch, a sign extension reads each branch's top bit,
			// a resize slices: all need a name; a zero extension only puts zeros in front
			if (o instanceof ExprResize || (o instanceof ExprTypeConv && (((ExprTypeConv) o).getTypeName() == null
					|| !((ExprTypeConv) o).getTypeName().startsWith("zext.")))) {
				return true;
			}
		}
		return false;
	}

	private static boolean exactFit(Expression value, Type type) {
		Type vt = TypeUtil.getType(value);
		if (type.isBool()) {
			if (vt == null || !vt.isBool()) {
				return false;
			}
			if (value instanceof ExprBinary) {
				OpBinary op = ((ExprBinary) value).getOp();
				return op.isComparison() || op == OpBinary.LOGIC_AND || op == OpBinary.LOGIC_OR;
			}
			return value instanceof ExprUnary && ((ExprUnary) value).getOp() == OpUnary.LOGIC_NOT;
		}
		if (!(type instanceof TypeInt) || ((TypeInt) type).isSigned() || !(vt instanceof TypeInt)
				|| ((TypeInt) vt).isSigned()) {
			return false;
		}
		int w = ((TypeInt) type).getSize();
		Integer exact = ExactWidthInliner.width(value);
		return exact != null && exact == w && ((TypeInt) vt).getSize() == w;
	}


	/**
	 * A constant, or a variable of exactly the temporary's type; or (HDL readability, rule 5) an
	 * unsigned value of exactly the temporary's width in the forms {@link ExactWidthInliner#width}
	 * proves ({@code x[15 : 8]}, {@code n & 3'h3}, {@code {1'b0, ovr}}), or for a one-bit temporary a
	 * comparison, {@code &&}, {@code ||} or {@code !}: Verilog gives each exactly one unsigned bit.
	 */
	private static boolean fits(Expression value, Type type) {
		return plainFit(value, type) || exactFit(value, type);
	}

	/** A constant, or a variable of exactly the temporary's type: a name, sliceable anywhere. */
	private static boolean plainFit(Expression value, Type type) {
		if (value instanceof ExprBool) {
			return type.isBool();
		}
		if (value instanceof ExprInt) {
			BigInteger v = ((ExprInt) value).getValue();
			return type instanceof TypeInt && !((TypeInt) type).isSigned() && v.signum() >= 0
					&& v.bitLength() <= ((TypeInt) type).getSize();
		}
		if (value instanceof ExprVar) {
			Type vt = ((ExprVar) value).getUse().getVariable().getType();
			if (vt.isBool() && type.isBool()) {
				return true;
			}
			return vt instanceof TypeInt && type instanceof TypeInt
					&& ((TypeInt) vt).getSize() == ((TypeInt) type).getSize()
					&& ((TypeInt) vt).isSigned() == ((TypeInt) type).isSigned();
		}
		return false;
	}

	private static Instruction containingInstruction(EObject o) {
		EObject e = o;
		while (e != null && !(e instanceof Instruction)) {
			e = e.eContainer();
		}
		return (Instruction) e;
	}

	/**
	 * Whether the reader comes later in the if's own block list (directly, or inside a later
	 * block), and nothing that runs from the if to it writes a variable the condition or the
	 * branch values read, or calls anything. Then the conditional reads, at the reader, the values
	 * the if read. Inside a later block that is not a plain one, all of that block counts as
	 * running before the reader (conservative).
	 */
	private static boolean quietUntil(BlockIf block, Instruction reader) {
		if (!block.eContainingFeature().isMany()) {
			return false;
		}
		Set<Var> read = new HashSet<>();
		collectReads(block.getCondition(), read);
		for (Block b : block.getThenBlocks()) {
			collectReads(b, read);
		}
		for (Block b : block.getElseBlocks()) {
			collectReads(b, read);
		}
		EObject sibling = reader;
		while (sibling != null && sibling.eContainer() != block.eContainer()) {
			sibling = sibling.eContainer();
		}
		if (sibling == null || sibling.eContainingFeature() != block.eContainingFeature()) {
			return false;
		}
		List<?> list = (List<?>) block.eContainer().eGet(block.eContainingFeature());
		int from = list.indexOf(block), to = list.indexOf(sibling);
		if (to <= from) {
			return false;
		}
		for (int k = from + 1; k < to; k++) {
			if (writesOrCalls((EObject) list.get(k), read, null)) {
				return false;
			}
		}
		if (sibling == reader.eContainer()) {
			BlockBasic bb = (BlockBasic) sibling;
			for (Instruction inst : bb.getInstructions()) {
				if (inst == reader) {
					break;
				}
				if (writesOrCalls(inst, read, null)) {
					return false;
				}
			}
			return true;
		}
		return !writesOrCalls((EObject) sibling, read, reader);
	}

	/** A call other than a print or an assertion (those only read). */
	private static boolean effectful(EObject o) {
		return o instanceof InstCall && !((InstCall) o).isPrint() && !((InstCall) o).isAssert();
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

	/** Whether {@code o} (except {@code skip}) defines one of {@code vars}, or holds a call. */
	private static boolean writesOrCalls(EObject o, Set<Var> vars, EObject skip) {
		if (o == skip) {
			return false;
		}
		if (effectful(o) || (o instanceof Def && vars.contains(((Def) o).getVariable()))) {
			return true;
		}
		for (TreeIterator<EObject> it = o.eAllContents(); it.hasNext();) {
			EObject e = it.next();
			if (e == skip) {
				it.prune();
				continue;
			}
			if (effectful(e) || (e instanceof Def && vars.contains(((Def) e).getVariable()))) {
				return true;
			}
		}
		return false;
	}
}
