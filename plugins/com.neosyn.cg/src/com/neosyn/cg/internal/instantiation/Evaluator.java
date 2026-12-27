/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import static com.neosyn.cg.CgConstants.NAME_SIZEOF;
import static com.neosyn.cg.CgConstants.PROP_LENGTH;
import static com.neosyn.models.ir.util.TypeUtil.getSize;
import static com.neosyn.models.ir.util.ValueUtil.getType;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgFactory;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionBoolean;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionFile;
import com.neosyn.cg.cg.ExpressionFloat;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.ExpressionList;
import com.neosyn.cg.cg.ExpressionString;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.cg.util.CgSwitch;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.ValueUtil;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.eclipse.emf.ecore.EObject;

/**
 * Evaluates source expressions to runtime values (Boolean, BigDecimal, BigInteger, String or arrays of them), as
 * far as they are compile-time constants.
 */
public class Evaluator extends CgSwitch<Object> {

	/**
	 * Returns the Cx value that matches the given runtime value. Value is expected to be one of
	 * Boolean, BigDecimal, BigInteger, String, or Array.
	 *
	 * @param value
	 *            a runtime value
	 * @return a Cx value (ValueExpr or ValueList)
	 */
	public static CgExpression getCxExpression(Object value) {
		if (ValueUtil.isBool(value)) {
			ExpressionBoolean expr = CgFactory.eINSTANCE.createExpressionBoolean();
			expr.setValue((Boolean) value);
			return expr;
		} else if (ValueUtil.isFloat(value)) {
			ExpressionFloat expr = CgFactory.eINSTANCE.createExpressionFloat();
			expr.setValue((BigDecimal) value);
			return expr;
		} else if (ValueUtil.isInt(value)) {
			ExpressionInteger expr = CgFactory.eINSTANCE.createExpressionInteger();
			expr.setValue((BigInteger) value);
			return expr;
		} else if (ValueUtil.isString(value)) {
			ExpressionString expr = CgFactory.eINSTANCE.createExpressionString();
			expr.setValue((String) value);
			return expr;
		} else if (ValueUtil.isList(value)) {
			return arrayToCxList(value);
		} else {
			return null;
		}
	}

	private static ExpressionList arrayToCxList(Object array) {
		ExpressionList list = CgFactory.eINSTANCE.createExpressionList();
		int length = Array.getLength(array);
		for (int i = 0; i < length; i++) {
			list.getValues().add(getCxExpression(Array.get(array, i)));
		}
		return list;
	}

	private Entity entity;

	private IInstantiator instantiator;

	Evaluator(IInstantiator instantiator) {
		this.instantiator = instantiator;
	}

	@Override
	public Object caseExpressionBinary(ExpressionBinary expression) {
		OpBinary op = OpBinary.getOperator(expression.getOperator());
		Object val1 = doSwitch(expression.getLeft());
		Object val2 = doSwitch(expression.getRight());
		Object operand1 = asAtRunTime(op, expression.getLeft(), val1, expression.getRight());
		Object operand2 = asAtRunTime(op, expression.getRight(), val2, expression.getLeft());
		return ValueUtil.compute(operand1, op, operand2);
	}

	/**
	 * The value an operand has at run time, where that is not the number it spells: a `~` of literals, or a
	 * negative literal under a bitwise operator ({@link Typer#takesWiderOperandsType}), takes the type of a
	 * wider operand ({@code M == ~0} is true for a u8 M of 255), and a `~` of literals in a compare holds the
	 * bits of its own width when the other operand is not wider. Without this a constant is evaluated on
	 * unbounded integers, where {@code ~0} is -1. Between literals alone nothing has a declared width, and
	 * the arithmetic stays exact.
	 */
	private Object asAtRunTime(OpBinary op, CgExpression operand, Object value, CgExpression other) {
		boolean applies = ValueUtil.isInt(value) && Typer.takesWiderOperandsType(op, operand)
				&& !Typer.isLiteralOnly(other);
		if (!applies) {
			return value;
		}

		Type type = instantiator.computeType(entity, operand);
		Type otherType = instantiator.computeType(entity, other);
		Type result = Typer.widenLiteral(op, operand, type, otherType);
		// kept in a compare with a number of the other signedness, `~5` stays -6, as the hardware has it
		boolean takesTheOthers = result != type;
		boolean comparedInItsWidth = op.isComparison() && type instanceof TypeInt own
				&& otherType instanceof TypeInt theirs && own.isSigned() == theirs.isSigned();
		if (!(result instanceof TypeInt integer) || !takesTheOthers && !comparedInItsWidth) {
			return value;
		}
		return wrapToWidth((BigInteger) value, integer.getSize(), integer.isSigned());
	}

	@Override
	public Object caseExpressionBoolean(ExpressionBoolean expression) {
		return expression.isValue();
	}

	/**
	 * Evaluates a cast, so that {@code (u32) START} is not null: a state variable initialised with a null would
	 * silently start at 0, in the simulator and in the generated reset, while {@code u32 c = START;} was right. A
	 * cast of an integer to an integer type wraps it to that type's width and signedness, as the cast does at run
	 * time; a cast to bool is a test against 0; any other value is returned unchanged.
	 */
	@Override
	public Object caseExpressionCast(ExpressionCast expression) {
		Object value = doSwitch(expression.getExpression());
		if (!ValueUtil.isInt(value)) {
			return value;
		}
		Type type = instantiator.computeType(entity, expression);
		if (type == null) {
			return value;
		}
		BigInteger v = (BigInteger) value;
		if (type.isBool()) {
			return v.signum() != 0;
		}
		if (!type.isInt()) {
			return value;
		}
		int size = getSize(type);
		if (size <= 0) {
			return value;
		}
		return wrapToWidth(v, size, ((TypeInt) type).isSigned());
	}

	private static BigInteger wrapToWidth(BigInteger v, int size, boolean signed) {
		BigInteger modulus = BigInteger.ONE.shiftLeft(size);
		BigInteger wrapped = v.mod(modulus);
		if (signed && wrapped.testBit(size - 1)) {
			wrapped = wrapped.subtract(modulus);
		}
		return wrapped;
	}

	@Override
	public Object caseExpressionFloat(ExpressionFloat expr) {
		return expr.getValue();
	}

	@Override
	public Object caseExpressionIf(ExpressionIf expression) {
		Object condition = doSwitch(expression.getCondition());

		if (ValueUtil.isBool(condition)) {
			if (ValueUtil.isTrue(condition)) {
				return doSwitch(expression.getThen());
			} else {
				return doSwitch(expression.getElse());
			}
		} else {
			return null;
		}
	}

	/**
	 * <code>= file("w1.hex")</code>: the file's words, read now, as the array the literals
	 * would have been. An unloadable file gives null; the validator reports why.
	 */
	@Override
	public Object caseExpressionFile(ExpressionFile expression) {
		if (!(expression.eContainer() instanceof Variable)) {
			return null;
		}
		Type type = instantiator.computeType(entity, (Variable) expression.eContainer());
		ArrayFileLoader.Result result = ArrayFileLoader.load(expression, type);
		return result.isError() ? null : result.values.toArray();
	}

	@Override
	public Object caseExpressionInteger(ExpressionInteger expression) {
		return expression.getValue();
	}

	@Override
	public Object caseExpressionList(ExpressionList valueList) {
		int size = valueList.getValues().size();
		Object[] objects = new Object[size];
		int i = 0;
		for (CgExpression value : valueList.getValues()) {
			objects[i] = doSwitch(value);
			i++;
		}
		return objects;
	}

	@Override
	public Object caseExpressionString(ExpressionString expression) {
		return expression.getValue();
	}

	@Override
	public Object caseExpressionUnary(ExpressionUnary expression) {
		CgExpression subExpr = expression.getExpression();
		if (NAME_SIZEOF.equals(expression.getOperator())) {
			if (subExpr instanceof ExpressionVariable expr) {
				Type typeSource = instantiator.computeType(entity, expr.getSource());
				if (typeSource != null && typeSource.isArray()) {
					Type type = instantiator.computeType(entity, subExpr);
					return BigInteger.valueOf(getSize(type));
				}
			}

			Object value = doSwitch(subExpr);
			if (value == null) {
				return null;
			}
			return BigInteger.valueOf(getSize(getType(value)));
		}

		OpUnary op = OpUnary.getOperator(expression.getOperator());
		Object value = doSwitch(subExpr);
		return ValueUtil.compute(op, value);
	}

	@Override
	public Object caseExpressionVariable(ExpressionVariable expression) {
		Variable variable = expression.getSource().getVariable();

		// An unresolved cross-file reference (an imported symbol whose defining resource was not loaded) leaves the
		// variable null. It cannot be evaluated to a compile-time constant: return null rather than NPE in
		// isConstant(). The real fix is to load the resource (see ServerUtils.findProjectRoot); this is defence in
		// depth.
		if (variable == null) {
			return null;
		}

		// An enum literal is a compile-time constant: its explicit `LIT = N` value, else its index. (The Enum is
		// written in full because it clashes with java.lang.Enum.)
		if (variable.eContainer() instanceof com.neosyn.cg.cg.Enum) {
			return CgUtil.getEnumLiteralValue(instantiator, entity, variable);
		}

		// Only constants have a value, and there is no evaluator for functions yet: a constant function gives null.
		boolean evaluable = CgUtil.isConstant(variable) && !CgUtil.isFunction(variable);
		if (!evaluable) {
			return null;
		}

		Object value = constantValue(variable);
		return applyIndexesAndProperty(expression, value);
	}

	/** Returns the value of a constant, from the mapped IR variable when the entity has one. */
	private Object constantValue(Variable variable) {
		// An entity-scoped const must be read from the IR Var the instantiator already mapped, not from the AST:
		// EntityMapper.setValues specialises an entity by mutating the AST value only for the duration of
		// createSkeleton and then restoring it, so the AST holds the default again afterwards. The mapped Var is the
		// durable record of the specialised value.
		//
		// A `const` in a VarDecl is global and always took this path. An angle-bracket formal is not global, so it
		// fell through to the AST below: fine for a task, whose body compiles inside the setValues window, but wrong
		// for a network, whose child instance args are evaluated outside it (`new Mid<6>()` handed the child the
		// default instead of 6).
		if (CgUtil.isGlobal(variable)) {
			// Deliberately not null-guarded: a global is mapped up front, so a null mapping here means the
			// instantiator skipped an entity's declarations, and the loud NPE is how that gets found.
			Var var = instantiator.getMapping(entity, variable);
			return ValueUtil.getValue(var.getInitialValue());
		}

		if (CgUtil.isEntityParam(variable)) {
			Var var = instantiator.getMapping(entity, variable);
			// Not skeletonised yet: the AST still holds the specialised value or the declared default.
			return var == null ? doSwitch(variable.getValue()) : ValueUtil.getValue(var.getInitialValue());
		}

		return doSwitch(variable.getValue());
	}

	/** Applies the indexes of the reference to an array value, then its {@code length} property if any. */
	private Object applyIndexesAndProperty(ExpressionVariable expression, Object arrayOrValue) {
		Object value = arrayOrValue;
		for (CgExpression index : expression.getIndexes()) {
			Object indexValue = doSwitch(index);
			if (!ValueUtil.isList(value)) {
				throw new IllegalArgumentException("trying to use a scalar as an array");
			}

			int ind = ValueUtil.getInt(indexValue);
			try {
				value = Array.get(value, ind);
			} catch (ArrayIndexOutOfBoundsException e) {
				return null;
			}
		}

		if (PROP_LENGTH.equals(expression.getPropertyName())) {
			return ValueUtil.isList(value) ? BigInteger.valueOf(Array.getLength(value)) : null;
		}

		return value;
	}

	@Override
	public Object doSwitch(EObject object) {
		if (object == null) {
			return null;
		}

		return super.doSwitch(object);
	}

	/**
	 * Returns the integer value associated with the given object using its URI. Returns -1 if the
	 * value is not an integer.
	 *
	 * @param entity
	 *            the entity the object belongs to
	 * @param object
	 *            an AST node
	 * @return the integer value associated with the given object
	 */
	int getIntValue(Entity entity, EObject object) {
		Object value = getValue(entity, object);
		if (value != null && ValueUtil.isInt(value)) {
			BigInteger intExpr = (BigInteger) value;
			if (intExpr.bitLength() < Integer.SIZE) {
				return intExpr.intValue();
			}
		}

		// It evaluated, but not to an integer.
		return -1;
	}

	/**
	 * Returns the value associated with the given object using its URI.
	 *
	 * @param entity
	 *            the entity the object belongs to
	 * @param object
	 *            an AST node
	 * @return the value associated with the given object
	 */
	Object getValue(Entity entity, EObject object) {
		Entity oldEntity = this.entity;
		this.entity = entity;
		try {
			return doSwitch(object);
		} catch (IllegalArgumentException e) {
			return null;
		} finally {
			this.entity = oldEntity;
		}
	}

}
