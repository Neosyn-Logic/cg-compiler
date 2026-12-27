/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.internal.TransformerUtil.getStartLine;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.Var;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The part of the IR builder that flattens struct variables and struct ports into scalar IR variables
 * (`p$lo`, `p$hi`, ...), and copies them field by field. {@link IrBuilder} adds the rest of the build state.
 */
public abstract class StructIrBuilder {

	/** The IR factory every builder creates its nodes with. */
	protected static final IrFactory ir = IrFactory.eINSTANCE;

	/** The IR entity this builder fills. */
	protected final Entity entity;

	/** Resolves types, constants and the IR mapped to each Cx declaration. */
	protected final IInstantiator instantiator;

	/**
	 * Maps a struct-typed local Variable to a per-field name -&gt; IR Var lookup.
	 * Populated by {@link #transformStructLocal(Variable, Struct)} when the
	 * compiler encounters `Pair p;` and synthesises `p$lo`, `p$hi`, etc.
	 * See .claude/L1_STRUCT_DESIGN.md §7.
	 */
	private final Map<Variable, Map<String, Var>> structFieldMap = new HashMap<>();

	/** Creates a builder of {@code entity}. */
	protected StructIrBuilder(IInstantiator instantiator, Entity entity) {
		this.instantiator = instantiator;
		this.entity = entity;
	}

	/** Appends {@code instruction} to the last block of the procedure being built. */
	public abstract void add(Instruction instruction);

	/** Returns the procedure being built. */
	public abstract Procedure getProcedure();

	/** Creates a local variable of the procedure being built, named after {@code hint}. */
	public abstract Var createLocal(int lineNumber, Type type, String hint);

	/**
	 * Loads {@code source} (the element {@code indexes} selects, for an array) into a new temporary and
	 * returns it. Every read of a variable goes through such a load: the passes that follow (which
	 * variables live across a clock step, which read sees an earlier write) only look at loads.
	 */
	abstract Var loadVariable(int lineNumber, Var source, List<CgExpression> indexes);

	/** Returns a name based on {@code hint} that no variable of the entity or procedure has. */
	protected abstract String getUniqueName(String hint);

	/**
	 * Flattens a struct-typed local declaration into N scalar IR Vars (one per
	 * field), names them with `$` mangling (`p$lo`, `p$hi`), and registers
	 * them in {@link #structFieldMap} so subsequent field accesses
	 * (`p.lo = 3`) resolve via {@link #getStructFieldVar(VarRef)}. Adds each
	 * synthesised Var to the current procedure's locals.
	 *
	 * <p>v1 supports scalar fields only — the design memo (§2) lists the
	 * deferred cases.
	 */
	public void transformStructLocal(Variable structVar, Struct struct) {
		int lineNumber = getStartLine(structVar);
		List<CgExpression> dimensions = structVar.getDimensions();
		Map<String, Var> fieldVars = new HashMap<>();
		for (StructLeaf leaf : leafFields(struct)) {
			// Tier 2.3: for an array of struct (`Pair ps[4]`) each leaf becomes
			// an array of the struct var's dimensions (`ps$lo[4]`); element
			// access `ps[i].lo` then indexes the leaf array.
			Type type = applyStructArrayDims(instantiator, entity,
					instantiator.computeType(entity, leaf.field), dimensions);
			String name = getUniqueName(structVar.getName() + "$" + leaf.path);
			Var var = ir.createVar(lineNumber, type, name, true);
			getProcedure().getLocals().add(var);
			fieldVars.put(leaf.path, var);
		}
		structFieldMap.put(structVar, fieldVars);
	}

	/**
	 * Wraps an element type in a {@link TypeArray} with the given
	 * (struct-variable) dimensions, mirroring {@code Typer}'s array handling.
	 * Returns the element type unchanged when there are no dimensions.
	 */
	public static Type applyStructArrayDims(IInstantiator instantiator, Entity entity,
			Type elementType, List<CgExpression> dimensions) {
		if (dimensions == null || dimensions.isEmpty()) {
			return elementType;
		}
		TypeArray array = ir.createTypeArray();
		array.setElementType(elementType);
		for (CgExpression dim : dimensions) {
			array.getDimensions().add(instantiator.evaluateInt(entity, dim));
		}
		return array;
	}

	/**
	 * Seeds this builder's struct-field lookup with pre-built field maps — used
	 * for struct STATE variables (bug #11), which {@code SkeletonMaker} flattens
	 * into persistent entity Vars before the body transform runs. Once
	 * imported, `state.field` access / whole-struct copy resolve them exactly
	 * like a struct local flattened by {@link #transformStructLocal}.
	 */
	protected void importStructFields(Map<Variable, Map<String, Var>> fields) {
		structFieldMap.putAll(fields);
	}

	/**
	 * Resolves the flattened leaf IR Var for the member-access continuation of
	 * an indexed struct reference — the `ps$lo` (or `ps$lo$a`) behind
	 * {@code ps[i].lo} / {@code ps[i].lo.a} (Tier 2.3). The source's leaf
	 * variable is the flattened struct local; the {@code members} field names,
	 * {@code $}-joined, form the leaf key. The caller applies the index
	 * expressions. Returns null if not a flattened struct member access.
	 */
	public Var getStructMemberVar(ExpressionVariable expr) {
		VarRef source = expr.getSource();
		if (source == null || expr.getMembers().isEmpty()) {
			return null;
		}
		Variable structVar = source.getVariable();
		if (structVar == null || structVar.eIsProxy()) {
			return null;
		}
		Map<String, Var> fieldVars = structFieldMap.get(structVar);
		if (fieldVars == null) {
			return null;
		}
		StringBuilder path = new StringBuilder();
		for (Named m : expr.getMembers()) {
			if (!(m instanceof Variable) || m.eIsProxy()) {
				return null;
			}
			if (path.length() > 0) {
				path.append('$');
			}
			path.append(((Variable) m).getName());
		}
		return fieldVars.get(path.toString());
	}

	/**
	 * If {@code ref} is a two-segment VarRef where the first segment is a
	 * struct-typed Variable and the second is a struct field, return the
	 * IR Var for that field. Otherwise return null.
	 *
	 * <p>Used by FunctionTransformer to route `p.lo` (or, for nested structs,
	 * `outer.lo.a`) through the flattened `p$lo` / `outer$lo$a` IR Var instead
	 * of the (nonexistent) whole-struct mapping. Segments after the root are
	 * joined with `$` to form the leaf key; an intermediate (struct-typed) path
	 * such as `outer.lo` is not a leaf and returns null so the caller falls
	 * back.
	 */
	public Var getStructFieldVar(VarRef ref) {
		List<Named> objects = ref.getObjects();
		if (objects.size() < 2) {
			return null;
		}
		Named parent = objects.get(0);
		if (!(parent instanceof Variable) || parent.eIsProxy()) {
			return null;
		}
		Map<String, Var> fieldVars = structFieldMap.get(parent);
		if (fieldVars == null) {
			return null;
		}
		StringBuilder path = new StringBuilder();
		for (int i = 1; i < objects.size(); i++) {
			Named seg = objects.get(i);
			if (!(seg instanceof Variable) || seg.eIsProxy()) {
				return null;
			}
			if (path.length() > 0) {
				path.append('$');
			}
			path.append(((Variable) seg).getName());
		}
		return fieldVars.get(path.toString());
	}

	/**
	 * Variable-typed convenience over the canonical
	 * {@link CgUtil#asStruct(CgType)}: if {@code variable}'s type resolves
	 * through a TypeRef to a {@link Struct}, return that Struct, else null.
	 */
	public static Struct asStructType(Variable variable) {
		return CgUtil.asStruct(CgUtil.getType(variable));
	}

	/**
	 * A leaf (primitive) field of a possibly-nested struct, paired with the
	 * {@code $}-mangled path from the struct root to that leaf — e.g.
	 * {@code "lo$a"} for {@code outer.lo.a}, or just {@code "lo"} for a
	 * non-nested field. Produced by {@link #leafFields(Struct)}.
	 */
	public static final class StructLeaf {
		/** {@code $}-joined path from the struct root to this leaf field. */
		public final String path;
		/** The primitive field Variable (for type computation / naming). */
		public final Variable field;

		StructLeaf(String path, Variable field) {
			this.path = path;
			this.field = field;
		}
	}

	/**
	 * Recursively flattens {@code struct} to its leaf primitive fields in
	 * declaration order, depth-first. A field whose type is itself a struct is
	 * expanded in place, its sub-fields prefixed with the field name + {@code $}
	 * (Tier 2.3 nested structs). The order is deterministic, as IrPathDriftTests
	 * requires. Cycle-safe: a struct that transitively contains itself is
	 * truncated at the repeat — the validator rejects such definitions
	 * ({@code errStructCycle}), but IR-gen must not stack-overflow if ever run on
	 * an unvalidated model.
	 */
	public static List<StructLeaf> leafFields(Struct struct) {
		List<StructLeaf> leaves = new ArrayList<>();
		collectLeafFields(struct, "", new LinkedHashSet<Struct>(), leaves);
		return leaves;
	}

	private static void collectLeafFields(Struct struct, String prefix,
			Set<Struct> active, List<StructLeaf> out) {
		if (struct == null || !active.add(struct)) {
			return; // null or a cycle — stop descending
		}
		for (Variable field : struct.getFields()) {
			if (field.getName() == null) {
				continue;
			}
			String path = prefix.isEmpty() ? field.getName() : prefix + "$" + field.getName();
			Struct nested = asStructType(field);
			if (nested != null) {
				collectLeafFields(nested, path, active, out);
			} else {
				out.add(new StructLeaf(path, field));
			}
		}
		active.remove(struct);
	}

	/**
	 * If {@code ref} is a one-segment reference to a struct-typed
	 * {@link Variable} (a whole-struct value such as {@code p} in
	 * {@code p2 = p;}), return that Variable; otherwise null. Two-segment
	 * refs ({@code p.lo}) are field accesses, not whole-struct values, and
	 * return null. Used by {@link FunctionTransformer} to detect the
	 * Tier 2.1 whole-struct copy/assign case.
	 */
	public static Variable asWholeStructVar(VarRef ref) {
		if (ref == null || ref.getObjects().size() != 1) {
			return null;
		}
		Named named = ref.getObjects().get(0);
		if (!(named instanceof Variable) || named.eIsProxy()) {
			return null;
		}
		Variable var = (Variable) named;
		return asStructType(var) != null ? var : null;
	}

	/**
	 * If {@code expr} is a one-segment reference to a struct-typed variable
	 * (the RHS of a whole-struct copy, e.g. {@code other} in
	 * {@code Pair p = other;}), return that source Variable; otherwise null.
	 */
	public static Variable asWholeStructValue(CgExpression expr) {
		if (!(expr instanceof ExpressionVariable)) {
			return null;
		}
		ExpressionVariable ev = (ExpressionVariable) expr;
		// An indexed array element (`ps[i]`) or a member-access continuation
		// (`ps[i].lo`) is not a whole-struct value — treating it as a copy
		// source would drop the index/member and miscompile.
		if (!ev.getIndexes().isEmpty() || !ev.getMembers().isEmpty()) {
			return null;
		}
		return asWholeStructVar(ev.getSource());
	}

	/**
	 * Emits a field-wise scalar copy of a whole struct value: for every field
	 * of {@code struct} in declaration order (deterministic — required for
	 * IrPathDriftTests byte-equality), stores {@code src$field} into
	 * {@code dst$field}. Both variables must already be flattened in
	 * {@link #structFieldMap} (i.e. each went through
	 * {@link #transformStructLocal}). Returns {@code true} if the copy was
	 * emitted, {@code false} if either side is not a known struct local so
	 * the caller can fall back. v1 supports scalar fields only — see
	 * .claude/L1_STRUCT_DESIGN.md §2.
	 */
	public boolean copyStruct(int lineNumber, Variable dst, Variable src, Struct struct) {
		Map<String, Var> dstFields = structFieldMap.get(dst);
		Map<String, Var> srcFields = structFieldMap.get(src);
		if (dstFields == null || srcFields == null) {
			return false;
		}
		for (StructLeaf leaf : leafFields(struct)) {
			Var dstVar = dstFields.get(leaf.path);
			Var srcVar = srcFields.get(leaf.path);
			if (dstVar == null || srcVar == null) {
				continue;
			}
			InstStore store = ir.createInstStore(lineNumber, dstVar,
					Collections.<Expression>emptyList(), readField(lineNumber, srcVar));
			add(store);
		}
		return true;
	}

	/** The value of one flattened field; a whole array of them (an array of struct) is named as it is. */
	private Expression readField(int lineNumber, Var field) {
		if (field.getType().isArray()) {
			return ir.createExprVar(field);
		}
		return ir.createExprVar(loadVariable(lineNumber, field, Collections.<CgExpression>emptyList()));
	}

	/**
	 * The flattened field-name -> IR Var map of a struct local, or null. Tier
	 * 2.2 port read/write lowering pairs these against a struct port's field
	 * ports by name.
	 */
	public Map<String, Var> getStructFieldVars(Variable structVar) {
		return structFieldMap.get(structVar);
	}

	/**
	 * Resolves a struct-typed port reference to its ordered field-name -> IR
	 * Port map (same-task or cross-task), or null if {@code ref} is not a
	 * struct port. See InstantiatorImpl#getStructPortFields.
	 */
	public Map<String, Port> getStructPortFields(VarRef ref) {
		return instantiator.getStructPortFields(entity, ref);
	}

	/**
	 * Tier 2.2 — lowers `dst = port.read()` to a field-wise load: for each
	 * field of {@code struct} in declaration order, loads the struct port's
	 * matching field port into {@code dst$field}. Returns false if {@code dst}
	 * is not a flattened struct local.
	 */
	public boolean loadStructFromPort(int lineNumber, Variable dst,
			Map<String, Port> portFields, Struct struct) {
		Map<String, Var> dstFields = structFieldMap.get(dst);
		if (dstFields == null || portFields == null) {
			return false;
		}
		for (StructLeaf leaf : leafFields(struct)) {
			Var dstVar = dstFields.get(leaf.path);
			Port srcPort = portFields.get(leaf.path);
			if (dstVar == null || srcPort == null) {
				continue;
			}
			// Through a temporary, like a scalar `x = port.read();`: the field itself may be a register.
			Var value = createLocal(lineNumber, dstVar.getType(), dstVar.getName());
			add(ir.createInstLoad(lineNumber, value, srcPort));
			add(ir.createInstStore(lineNumber, dstVar, Collections.<Expression>emptyList(), ir.createExprVar(value)));
		}
		return true;
	}

	/**
	 * Tier 2.2 — lowers `port.write(src)` to a field-wise store: for each field
	 * of {@code struct} in declaration order, stores {@code src$field} into the
	 * struct port's matching field port (plus the field port's valid signals,
	 * if any). Returns false if {@code src} is not a flattened struct local.
	 */
	public boolean storeStructToPort(int lineNumber, Map<String, Port> portFields,
			Variable src, Struct struct) {
		Map<String, Var> srcFields = structFieldMap.get(src);
		if (srcFields == null || portFields == null) {
			return false;
		}
		for (StructLeaf leaf : leafFields(struct)) {
			Var srcVar = srcFields.get(leaf.path);
			Port port = portFields.get(leaf.path);
			if (srcVar == null || port == null) {
				continue;
			}
			add(ir.createInstStore(lineNumber, port, readField(lineNumber, srcVar)));
			for (Var signal : port.getAdditionalOutputs()) {
				add(ir.createInstStore(lineNumber, signal, ir.createExprBool(true)));
			}
		}
		return true;
	}
}
