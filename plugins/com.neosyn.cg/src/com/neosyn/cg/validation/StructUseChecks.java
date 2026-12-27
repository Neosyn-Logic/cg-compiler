/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import java.util.LinkedHashSet;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;

/**
 * The struct rules of {@link CgValidator}: no struct that contains itself, and a whole struct value may
 * only appear in a copy between two structs of the same type or in a write to a port of that type.
 */
final class StructUseChecks {

	private static final String WHOLE_SUB_STRUCT =
			"Whole sub-struct values are not supported in v1; access individual leaf fields with `.fieldName`.";

	private final CheckReporter reporter;

	StructUseChecks(CheckReporter reporter) {
		this.reporter = reporter;
	}

	/**
	 * Nested struct fields flatten recursively to leaf primitives, so the one remaining hazard is a struct that
	 * contains itself directly or transitively: it would flatten infinitely.
	 */
	void checkNotRecursive(Struct struct) {
		for (Variable field : struct.getFields()) {
			Struct fieldStruct = CgUtil.asStruct(field.getType());
			if (fieldStruct == null) {
				continue;
			}

			boolean containsItself = fieldStruct == struct || reaches(fieldStruct, struct, new LinkedHashSet<>());
			if (containsItself) {
				reporter.error("Recursive struct definition: field '" + field.getName() + "' makes '"
						+ struct.getName() + "' contain itself directly or transitively.", field,
						Literals.VARIABLE__TYPE, -1, IssueCodes.ERR_STRUCT_CYCLE);
			}
		}
	}

	/** True if {@code from} reaches {@code target} by descending struct-typed fields; {@code visited} guards cycles. */
	private static boolean reaches(Struct from, Struct target, Set<Struct> visited) {
		if (from == target) {
			return true;
		}
		if (!visited.add(from)) {
			return false;
		}

		for (Variable field : from.getFields()) {
			Struct next = CgUtil.asStruct(field.getType());
			if (next != null && reaches(next, target, visited)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Flags every use of a one-segment struct-typed reference except a same-typed whole-struct copy
	 * ({@code Pair p = other;}, {@code p2 = p;}) and a write to a port of that struct type. Field access
	 * ({@code p.lo}) is two segments and stays valid; a declaration without initialiser is not an
	 * {@code ExpressionVariable}.
	 */
	void checkWholeValueUse(ExpressionVariable expr) {
		VarRef source = expr.getSource();
		if (source == null || source.getObjects().isEmpty()) {
			return;
		}

		// A member access after an index (`ps[i].lo`) is valued by its LAST member, not by the root.
		if (!expr.getMembers().isEmpty()) {
			Named lastMember = expr.getMembers().get(expr.getMembers().size() - 1);
			if (isStructVariable(lastMember)) {
				reportWholeValue(expr, WHOLE_SUB_STRUCT);
			}
			return;
		}

		// A reference rooted at a struct variable whose last segment is a struct field is a sub-struct value.
		if (source.getObjects().size() > 1) {
			Named root = source.getObjects().get(0);
			Named last = source.getObjects().get(source.getObjects().size() - 1);
			if (isStructVariable(root) && isStructVariable(last)) {
				reportWholeValue(expr, WHOLE_SUB_STRUCT);
			}
			return;
		}

		Named named = source.getObjects().get(0);
		if (named == null || named.eIsProxy() || !(named instanceof Variable)) {
			return;
		}
		Variable var = (Variable) named;
		if (CgUtil.asStruct(CgUtil.getType(var)) == null) {
			return;
		}

		// An element of a struct array used as a whole value is rejected: its fields are reachable instead.
		if (!expr.getIndexes().isEmpty()) {
			reportWholeValue(expr, "Whole struct-array elements are not supported as values in v1; "
					+ "access fields with `[i].fieldName`.");
			return;
		}

		checkWholeStructContext(expr, var);
	}

	/** Decides what a whole-struct value of {@code var} is doing in its container: a copy, a port write, or neither. */
	private void checkWholeStructContext(ExpressionVariable expr, Variable var) {
		EObject container = expr.eContainer();

		// `expr` is either side of a copy: the value (`... = expr`) or the assignment target (`expr = ...`).
		Copy copy = copyOf(expr, var, container);
		if (copy != null) {
			boolean sameType = copy.target() != null && copy.target() == copy.value();
			if (!sameType) {
				reportWholeValue(expr, "Cannot copy a whole struct between different struct types.");
			}
			return;
		}

		// `port.write(p)` to a struct port of the same type lowers field-wise.
		if (container instanceof StatementWrite) {
			StatementWrite write = (StatementWrite) container;
			Variable portVar = write.getValue() == expr && write.getPort() != null
					? write.getPort().getVariable() : null;
			Struct portStruct = portVar != null ? CgUtil.asStruct(CgUtil.getType(portVar)) : null;
			if (portStruct != null) {
				if (portStruct != CgUtil.asStruct(CgUtil.getType(var))) {
					reportWholeValue(expr, "Cannot write a whole struct to a port of a different struct type.");
				}
				return;
			}
		}

		reportWholeValue(expr, "Whole-struct values are only supported in a whole-struct copy "
				+ "(`q = p;`) or struct-port read/write in v1; elsewhere, access "
				+ "individual fields with `.fieldName`.");
	}

	/** The struct types on the two sides of a whole-struct copy. */
	private record Copy(Struct target, Struct value) {
	}

	/** The copy {@code expr} takes part in, or null when it is not a copy. */
	private static Copy copyOf(ExpressionVariable expr, Variable var, EObject container) {
		if (container instanceof Variable && ((Variable) container).getValue() == expr) {
			// `T dst = expr;`: a struct-typed local or state initialiser.
			return new Copy(CgUtil.asStruct(CgUtil.getType((Variable) container)),
					CgUtil.asStruct(CgUtil.getType(var)));
		}
		if (!(container instanceof StatementAssign)) {
			return null;
		}

		StatementAssign assign = (StatementAssign) container;
		Variable targetVar = isWholeStructAssignTarget(assign) ? structVarOf(assign.getTarget().getSource()) : null;
		Variable valueVar = assign.getValue() instanceof ExpressionVariable
				? structVarOf(((ExpressionVariable) assign.getValue()).getSource())
				: null;
		boolean exprIsOneSide = assign.getTarget() == expr || assign.getValue() == expr;
		if (targetVar == null || valueVar == null || !exprIsOneSide) {
			return null;
		}
		return new Copy(CgUtil.asStruct(CgUtil.getType(targetVar)), CgUtil.asStruct(CgUtil.getType(valueVar)));
	}

	private void reportWholeValue(ExpressionVariable expr, String message) {
		reporter.error(message, expr, Literals.EXPRESSION_VARIABLE__SOURCE, -1,
				IssueCodes.ERR_STRUCT_WHOLE_VALUE_USE);
	}

	private static boolean isStructVariable(Named named) {
		return named instanceof Variable && !named.eIsProxy()
				&& CgUtil.asStruct(CgUtil.getType((Variable) named)) != null;
	}

	/**
	 * True if {@code assign} is a plain {@code =} assignment whose target is a one-segment, un-indexed
	 * reference: the shape of a whole-struct reassignment ({@code p2 = p;}). Mirrors the guard in the
	 * function transformer so validator and generator agree.
	 */
	private static boolean isWholeStructAssignTarget(StatementAssign assign) {
		boolean plainAssignment = "=".equals(assign.getOp()) && assign.getTarget() != null
				&& assign.getTarget().getSource() != null;
		if (!plainAssignment) {
			return false;
		}

		boolean oneSegment = assign.getTarget().getSource().getObjects().size() == 1;
		boolean unindexed = assign.getTarget().getIndexes() == null || assign.getTarget().getIndexes().isEmpty();
		return oneSegment && unindexed;
	}

	/** The one-segment {@link Variable} a reference points at, or null. */
	private static Variable structVarOf(VarRef ref) {
		if (ref == null || ref.getObjects().size() != 1) {
			return null;
		}
		Named named = ref.getObjects().get(0);
		if (!(named instanceof Variable) || named.eIsProxy()) {
			return null;
		}
		return (Variable) named;
	}
}
