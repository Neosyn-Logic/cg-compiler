/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.CgConstants.PROP_LENGTH;
import static com.neosyn.cg.internal.TransformerUtil.getStartLine;
import static java.math.BigInteger.ONE;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.Enum;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.ValueUtil;
import java.math.BigInteger;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/** Lowers a reference to a variable: a function call, or a read of the variable, of one bit or of a bit range. */
final class VariableReferenceLowering {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	private final IrBuilder builder;

	VariableReferenceLowering(IrBuilder builder) {
		this.builder = builder;
	}

	/** Lowers the reference {@code expression}: a call when it names a function, else a read. */
	Expression lower(ExpressionVariable expression) {
		Variable variable = expression.getSource().getVariable();
		if (CgUtil.isFunction(variable)) {
			return translateCall(expression);
		}

		// An enum literal (`IDLE` or `state_t.IDLE`) has no IR variable: it is its effective value.
		if (variable != null && variable.eContainer() instanceof Enum) {
			return ir.createExprInt(CgUtil.getEnumLiteralValue(builder.instantiator, builder.entity, variable));
		}

		if (PROP_LENGTH.equals(expression.getPropertyName())) {
			Object value = builder.instantiator.evaluate(builder.entity, expression);
			return ir.createExprInt((BigInteger) value);
		}

		Var source = resolveSource(expression, variable);
		if (isForeignEntityConstant(variable, source)) {
			return foldForeignConstant(expression, variable);
		}

		// Load the variable without its bit selection, then select the bits.
		int dimensions = Typer.getNumDimensions(source.getType());
		Var target = builder.loadVariable(getStartLine(expression), source, expression.getIndexes());
		ExprVar exprVar = ir.createExprVar(target);
		if (expression.getSliceHigh() != null && expression.getSliceLow() != null) {
			return lowerSlice(expression, target, exprVar);
		}
		if (dimensions < expression.getIndexes().size()) {
			return lowerBitSelect(expression, dimensions, exprVar);
		}
		return exprVar;
	}

	/** The IR variable behind the reference, found through the struct maps when there is no direct mapping. */
	private Var resolveSource(ExpressionVariable expression, Variable variable) {
		Var source = builder.getMapping(variable);
		if (source == null) {
			// A struct field access (`p.lo`): the variable is the field shared between instances of the
			// struct type, which has no direct IR mapping. Resolve through the per-parent flattened map.
			source = builder.getStructFieldVar(expression.getSource());
		}
		if (source == null && !expression.getMembers().isEmpty()) {
			// A member access after an index (`ps[i].lo`): the flattened leaf array; the index selects the
			// element.
			source = builder.getStructMemberVar(expression);
		}
		if (source == null) {
			// The common case by far is a name the front end ALREADY reported ("zzz cannot be resolved",
			// with file and line), so this secondary message says so. An instance port of an entity that
			// does not resolve is only one possible cause, so it is offered as a hint, not as the diagnosis.
			throw new IllegalStateException("Unresolved reference '" + describeRef(expression)
					+ "' — the name did not resolve, and the error naming it says where. "
					+ "If it is an instance port, check the instantiated entity is imported "
					+ "or fully qualified.");
		}
		return source;
	}

	/**
	 * True when {@code variable} is a compile-time constant declared in a DIFFERENT task or network from the
	 * one being built, i.e. one whose IR variable the generated module will not declare.
	 *
	 * <p>A {@code Bundle} is deliberately excluded: file-scope declarations are emitted into a shared package
	 * that every module includes, so referring to them across entities is correct and must keep emitting a
	 * reference rather than being folded.
	 *
	 * <p>The ownership test is on the IR side ({@code source.eContainer()}) rather than on names, because that
	 * is exactly the question being asked: does the module being built own this variable, or did the
	 * instantiator reach into another entity to find it.
	 */
	private boolean isForeignEntityConstant(Variable variable, Var source) {
		if (variable == null || !CgUtil.isConstant(variable) || CgUtil.isFunction(variable)) {
			return false;
		}

		EObject owner = source.eContainer();
		if (!(owner instanceof Entity) || owner == builder.entity) {
			return false;
		}
		return !(EcoreUtil2.getContainerOfType(variable, CgEntity.class) instanceof Bundle);
	}

	/**
	 * Replaces a reference to another entity's constant with its value. A constant of another task or
	 * network resolves to THAT entity's IR variable, which the generated module never declares: emitting the
	 * reference anyway read zero on one back end and did not elaborate on the other.
	 *
	 * <p>Anything that does not fold to a scalar is an error rather than a silent reference, naming the
	 * constant and where it was declared (a dynamically indexed constant array, say).
	 */
	private Expression foldForeignConstant(ExpressionVariable expression, Variable variable) {
		Object value = builder.instantiator.evaluate(builder.entity, expression);
		if (ValueUtil.isInt(value)) {
			return ir.createExprInt((BigInteger) value);
		}
		if (ValueUtil.isBool(value)) {
			return ir.createExprBool((Boolean) value);
		}

		CgEntity declaring = EcoreUtil2.getContainerOfType(variable, CgEntity.class);
		throw new IllegalStateException("`" + variable.getName() + "` is declared in "
				+ (declaring == null ? "another entity" : "`" + declaring.getName() + "`")
				+ " and cannot be used here: a constant from an enclosing task or network is"
				+ " inlined by value, and this reference does not reduce to a single value."
				+ " Declare it at file scope, or pass it in as a parameter"
				+ " (`new Child({ " + variable.getName() + ": " + variable.getName() + " })`).");
	}

	/**
	 * A range slice {@code v[hi:lo]} becomes {@code (v >> lo) & ((1 << (hi-lo+1)) - 1)}. It is lowered here,
	 * not in the back ends, because every back end already handles shift and mask, and because a Verilog
	 * bit-select is unsigned whatever the operand's declared sign. The bounds are compile-time constants.
	 */
	private Expression lowerSlice(ExpressionVariable expression, Var target, ExprVar exprVar) {
		int high = builder.instantiator.evaluateInt(builder.entity, expression.getSliceHigh());
		int low = builder.instantiator.evaluateInt(builder.entity, expression.getSliceLow());
		checkSliceBounds(target.getType(), high, low);

		Expression shifted = low == 0 ? exprVar
				: ir.createExprBinary(exprVar, OpBinary.SHIFT_RIGHT, ir.createExprInt(low));
		ExprInt sliceMask = ir.createExprInt(ONE.shiftLeft(high - low + 1).subtract(ONE));
		return ir.createExprBinary(shifted, OpBinary.BITAND, sliceMask);
	}

	/**
	 * Guards the slice here, in the lowering, because the validator checks do not fire for this node. A
	 * reversed range such as {@code v[0:7]} would build a negative shift and a garbage mask instead of an
	 * error: silent wrong hardware is the one outcome this must not have.
	 */
	private static void checkSliceBounds(Type type, int high, int low) {
		if (low < 0) {
			throw new IllegalStateException(
					"bit-slice low bound cannot be negative (got " + low + ") in [" + high + ":" + low + "]");
		}
		if (high < low) {
			throw new IllegalStateException("bit-slice is written [high:low]; got [" + high + ":" + low
					+ "], which is reversed — write [" + low + ":" + high + "] instead");
		}
		if (type instanceof TypeInt typeInt && high >= typeInt.getSize()) {
			throw new IllegalStateException("bit-slice [" + high + ":" + low
					+ "] is outside the width of this value, which is " + typeInt.getSize() + " bits (valid bits are "
					+ (typeInt.getSize() - 1) + ":0)");
		}
	}

	/** A bit select {@code v[i]} becomes {@code (v & (1 << i)) != 0}. */
	private Expression lowerBitSelect(ExpressionVariable expression, int dimensions, ExprVar exprVar) {
		CgExpression exprIndex = expression.getIndexes().get(dimensions);
		int index = builder.instantiator.evaluateInt(builder.entity, exprIndex);
		ExprInt mask = ir.createExprInt(ONE.shiftLeft(index));
		ExprBinary exprBin = ir.createExprBinary(exprVar, OpBinary.BITAND, mask);
		return ir.createExprBinary(exprBin, OpBinary.NE, ir.createExprInt(0));
	}

	/** Translates a call of a function, written as the given expression, to an IR call into its procedure. */
	private Expression translateCall(ExpressionVariable expression) {
		Variable variable = expression.getSource().getVariable();

		Procedure proc = builder.getProcedure(variable);
		if (proc == null) {
			throw callWithoutBody(expression, variable);
		}

		List<Expression> parameters = builder.transformExpressions(expression.getParameters());

		// The result temporary must NOT reuse the function's own name: the callee is emitted as a Verilog
		// `function` in the same module scope (directly for same-entity functions, or through `include` for
		// package functions), so a local register with that name would shadow it and the call would fail to
		// elaborate. The hint is suffixed; createLocal still makes it unique against the other locals.
		int lineNumber = getStartLine(expression);
		Var target = builder.createLocal(lineNumber, proc.getReturnType(), variable.getName() + "_ret");
		InstCall call = ir.createInstCall(lineNumber, target, proc, parameters);
		builder.add(call);

		return ir.createExprVar(target);
	}

	/**
	 * The error for a call to a function that has no IR procedure, typically because its body failed to
	 * compile (for instance a validation error such as assigning to a const parameter), so it was never
	 * built. It says so instead of failing later on a null procedure.
	 */
	private static IllegalStateException callWithoutBody(ExpressionVariable expression, Variable variable) {
		String refText = describeRef(expression);

		// The most common concrete cause: a value-returning function that is not declared `const` is never
		// built, so the call has no body.
		boolean nonConstValueFunction = variable != null && variable.eContainer() instanceof VarDecl
				&& !CgUtil.isVoid(variable) && !CgUtil.isConstant(variable);
		if (nonConstValueFunction) {
			return new IllegalStateException("Call to value-returning function '" + refText
					+ "': a value-returning function must be declared 'const' "
					+ "(a non-const value-returning function has no compiled body)");
		}
		return new IllegalStateException("Call to function '" + refText
				+ "' that has no compiled body — check the function for errors");
	}

	/**
	 * Joins the segment names of a reference into a dotted string for error messages. It does not rely on
	 * the variable's own name, which is null when the reference is unresolved; for an unresolved reference
	 * the text the user wrote is recovered from the node model.
	 */
	static String describeRef(ExpressionVariable expression) {
		StringBuilder joined = new StringBuilder();
		for (Named named : expression.getSource().getObjects()) {
			if (joined.length() > 0) {
				joined.append('.');
			}
			String name = named != null ? named.getName() : null;
			joined.append(name != null ? name : "?");
		}
		String described = joined.toString();

		if (described.isEmpty() || described.contains("?")) {
			INode node = NodeModelUtils.findActualNodeFor(expression);
			if (node != null) {
				String text = NodeModelUtils.getTokenText(node).trim();
				if (!text.isEmpty()) {
					return text;
				}
			}
		}
		return described;
	}
}
