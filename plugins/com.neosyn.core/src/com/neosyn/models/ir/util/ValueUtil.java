/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.util;

import static java.math.BigInteger.ONE;

import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprFloat;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprList;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprString;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Type;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import org.eclipse.emf.ecore.EObject;

/**
 * This class defines many static utility methods to deal with values.
 * 
 */
public final class ValueUtil {

	private ValueUtil() {
		// Static helpers only.
	}

	private static class ValueVisitor extends IrSwitch<Object> {

		@Override
		public Object caseExprBool(ExprBool expr) {
			return expr.isValue();
		}

		@Override
		public Object caseExprFloat(ExprFloat expr) {
			return expr.getValue();
		}

		@Override
		public Object caseExprInt(ExprInt expr) {
			return expr.getValue();
		}

		@Override
		public Object caseExprList(ExprList expr) {
			List<Expression> values = expr.getValue();
			Object[] array = new Object[values.size()];
			for (int i = 0; i < array.length; i++) {
				array[i] = doSwitch(values.get(i));
			}
			return array;
		}

		@Override
		public Object caseExprResize(ExprResize resize) {
			Object value = doSwitch(resize.getExpr());
			if (value == null) {
				return null;
			}

			int size = resize.getTargetSize();
			return ((BigInteger) value).and(ONE.shiftLeft(size).subtract(ONE));
		}

		@Override
		public Object caseExprString(ExprString expr) {
			return expr.getValue();
		}

		@Override
		public Object caseExprTypeConv(ExprTypeConv expr) {
			return getValue(expr.getExpr());
		}

		@Override
		public Object doSwitch(EObject object) {
			// A missing expression has no value, instead of failing the switch.
			if (object == null) {
				return null;
			}

			return doSwitch(object.eClass(), object);
		}
	}

	/**
	 * Returns the value of <code>val1</code> <code>op</code> <code>val2</code>. Returns
	 * <code>null</code> if the value of the expression cannot be computed.
	 * 
	 * @param val1
	 *            an expression
	 * @param op
	 *            a binary operator
	 * @param val2
	 *            another expression
	 * @return the value of <code>val1</code> <code>op</code> <code>val2</code>
	 */
	public static Object compute(Object val1, OpBinary op, Object val2) {
		switch (op) {
			case BITAND:
				return ValueOperators.and(val1, val2);
			case BITOR:
				return ValueOperators.or(val1, val2);
			case BITXOR:
				return ValueOperators.xor(val1, val2);
			case DIV:
				return ValueOperators.divide(val1, val2);
			case DIV_INT:
				return ValueOperators.divide(val1, val2);
			case EQ:
				return ValueOperators.equals(val1, val2);
			case EXP:
				return ValueOperators.pow(val1, val2);
			case GE:
				return ValueOperators.ge(val1, val2);
			case GT:
				return gt(val1, val2);
			case LOGIC_AND:
				return ValueOperators.logicAnd(val1, val2);
			case LE:
				return ValueOperators.le(val1, val2);
			case LOGIC_OR:
				return ValueOperators.logicOr(val1, val2);
			case LT:
				return ValueOperators.lt(val1, val2);
			case MINUS:
				return ValueOperators.subtract(val1, val2);
			case MOD:
				return ValueOperators.mod(val1, val2);
			case NE:
				return ValueOperators.notEquals(val1, val2);
			case PLUS:
				return ValueOperators.add(val1, val2);
			case SHIFT_LEFT:
				return ValueOperators.shiftLeft(val1, val2);
			case SHIFT_RIGHT:
				return ValueOperators.shiftRight(val1, val2);
			case TIMES:
				return ValueOperators.multiply(val1, val2);
			default:
				return null;
		}
	}

	/**
	 * Returns the value of <code>op</code> <code>value</code>. Returns <code>null</code> if the
	 * value of the expression cannot be computed.
	 * 
	 * @param op
	 *            a unary operator
	 * @param value
	 *            an expression
	 * @return the value of <code>op</code> <code>value</code>
	 */
	public static Object compute(OpUnary op, Object value) {
		switch (op) {
			case BITNOT:
				return ValueOperators.not(value);
			case LOGIC_NOT:
				return ValueOperators.logicNot(value);
			case MINUS:
				return negate(value);
			default:
				return null;
		}
	}

	/**
	 * Returns the given integer value as an {@code int}.
	 *
	 * @param value an integer runtime value
	 * @return the value as an {@code int}
	 * @throws IllegalArgumentException if the value is not an integer
	 */
	public static int getInt(Object value) {
		if (isInt(value)) {
			return ((BigInteger) value).intValue();
		}
		throw new IllegalArgumentException("value is not an int");
	}

	/**
	 * Returns the IR Type of the given runtime value. Value is expected to be one of Boolean,
	 * BigDecimal, BigInteger, String, or Array.
	 * 
	 * @param value
	 *            a runtime value
	 * @return an IR type
	 */
	public static Type getType(Object value) {
		if (isBool(value)) {
			return IrFactory.eINSTANCE.createTypeBool();
		} else if (isFloat(value)) {
			return IrFactory.eINSTANCE.createTypeFloat();
		} else if (isInt(value)) {
			return IrFactory.eINSTANCE.createTypeIntOrUint((BigInteger) value);
		} else if (isString(value)) {
			return IrFactory.eINSTANCE.createTypeString();
		} else if (isList(value)) {
			int size = Array.getLength(value);
			Type type = null;
			if (size > 0) {
				type = getType(Array.get(value, 0));
				for (int i = 0; i < size; i++) {
					Type t2 = getType(Array.get(value, i));
					type = TypeUtil.getLargest(type, t2);
				}
			}
			return IrFactory.eINSTANCE.createTypeArray(type, size);
		} else {
			return null;
		}
	}

	/**
	 * Returns the value of the given expression.
	 * 
	 * @param expr
	 *            an expression
	 * @return the value of the given expression
	 */
	public static Object getValue(Expression expr) {
		return new ValueVisitor().doSwitch(expr);
	}

	/**
	 * Returns a new boolean that is <code>true</code> if val1 is greater than val2, or
	 * <code>null</code> if the two operands are not both of the same type.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a boolean value or <code>null</code>
	 */
	public static Object gt(Object val1, Object val2) {
		if (isFloat(val1) && isFloat(val2)) {
			return ((BigDecimal) val1).compareTo((BigDecimal) val2) > 0;
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).compareTo((BigInteger) val2) > 0;
		}
		throw new IllegalArgumentException("type mismatch in gt");
	}

	/**
	 * Returns <code>true</code> if value is a boolean.
	 * 
	 * @param value
	 *            a value
	 * @return <code>true</code> if value is a boolean
	 */
	public static boolean isBool(Object value) {
		return value instanceof Boolean;
	}

	/**
	 * Returns <code>true</code> if value is a float.
	 * 
	 * @param value
	 *            a value
	 * @return <code>true</code> if value is a float
	 */
	public static boolean isFloat(Object value) {
		return value instanceof BigDecimal;
	}

	/**
	 * Returns <code>true</code> if value is an integer.
	 * 
	 * @param value
	 *            a value
	 * @return <code>true</code> if value is an integer
	 */
	public static boolean isInt(Object value) {
		return value instanceof BigInteger;
	}

	/**
	 * Returns <code>true</code> if value is a list.
	 * 
	 * @param value
	 *            a value
	 * @return <code>true</code> if value is a list
	 */
	public static boolean isList(Object value) {
		return value != null && value.getClass().isArray();
	}

	/**
	 * Returns <code>true</code> if the given integer is a power of two.
	 * 
	 * @param n
	 *            an integer
	 * @return <code>true</code> if the given integer is a power of two
	 */
	public static boolean isPowerOfTwo(int n) {
		return (n > 0) && (n & (n - 1)) == 0;
	}

	/**
	 * Returns <code>true</code> if value is a String.
	 * 
	 * @param value
	 *            a value
	 * @return <code>true</code> if value is a String
	 */

	public static boolean isString(Object value) {
		return value instanceof String;
	}

	/**
	 * Returns <code>true</code> if value is a boolean and is <code>true</code>.
	 * 
	 * @param value
	 *            a value
	 * @return <code>true</code> if value is a boolean and is <code>true</code>
	 */
	public static boolean isTrue(Object value) {
		return isBool(value) && (Boolean) value;
	}

	/**
	 * Returns a new integer equal to <code>-value</code>, or <code>null</code> if value is not a
	 * float or an integer.
	 * 
	 * @param value
	 *            an object
	 * @return a float or integer value or <code>null</code>
	 */
	public static Object negate(Object value) {
		if (isFloat(value)) {
			return ((BigDecimal) value).negate();
		} else if (isInt(value)) {
			return ((BigInteger) value).negate();
		}
		throw new IllegalArgumentException("type mismatch in negate");
	}

}
