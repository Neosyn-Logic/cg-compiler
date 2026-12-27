/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.util;

import static com.neosyn.models.ir.util.ValueUtil.isBool;
import static com.neosyn.models.ir.util.ValueUtil.isFloat;
import static com.neosyn.models.ir.util.ValueUtil.isInt;
import static com.neosyn.models.ir.util.ValueUtil.isList;
import static com.neosyn.models.ir.util.ValueUtil.isString;
import static java.math.BigInteger.ONE;

import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeInt;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;

/**
 * Creation, reading and writing of the arrays that hold runtime values of IR array variables.
 */
final class ValueArrays {

	private ValueArrays() {
		// Not instantiable.
	}

	/**
	 * Creates a new array whose elements have the given type, and with the given number of
	 * dimensions.
	 * 
	 * @param type
	 *            type of elements
	 * @param dimensions
	 *            number of elements for each dimension
	 * @return an array
	 */
	static Object createArray(Type type, int... dimensions) {
		if (type.isBool()) {
			return Array.newInstance(Boolean.TYPE, dimensions);
		} else if (type.isFloat()) {
			return Array.newInstance(Float.TYPE, dimensions);
		} else if (type.isInt()) {
			TypeInt typeInt = (TypeInt) type;
			int size = typeInt.getSize();
			if (size <= 8) {
				return Array.newInstance(Byte.TYPE, dimensions);
			} else if (size <= 16) {
				return Array.newInstance(Short.TYPE, dimensions);
			} else if (size <= 32) {
				return Array.newInstance(Integer.TYPE, dimensions);
			} else if (size <= 64) {
				return Array.newInstance(Long.TYPE, dimensions);
			} else {
				return Array.newInstance(BigInteger.class, dimensions);
			}
		} else if (type.isString()) {
			return Array.newInstance(String.class, dimensions);
		} else {
			throw new IllegalArgumentException("expected scalar type");
		}
	}

	/**
	 * Creates a new array that matches the given type.
	 * 
	 * @param type
	 *            a type of list
	 * @return an array
	 */
	static Object createArray(TypeArray type) {
		List<Integer> listDimensions = type.getDimensions();
		int[] dimensions = new int[listDimensions.size()];
		for (int i = 0; i < dimensions.length; i++) {
			dimensions[i] = listDimensions.get(i);
		}

		Type eltType = type.getElementType();
		return createArray(eltType, dimensions);
	}

	/**
	 * Returns the value in the given array, at the given indexes, knowing the type of the elements
	 * of the array.
	 * 
	 * @param type type of the innermost elements of the array
	 * @param array an array object, or {@code null}
	 * @param indexes one index per dimension
	 * @return the value read, or {@code null} when the array is {@code null}
	 */
	static Object get(Type type, Object array, Object... indexes) {
		if (array == null) {
			return null;
		}

		int numIndexes = indexes.length;
		for (int i = 0; i < numIndexes - 1; i++) {
			int index = getIntValue(indexes[i]);
			array = Array.get(array, index);
		}

		int index = getIntValue(indexes[numIndexes - 1]);
		Object value = Array.get(array, index);
		if (type.isBool() && isBool(value) || type.isString() && isString(value)) {
			return value;
		} else if (type.isFloat()) {
			return BigDecimal.valueOf((Float) value);
		} else if (type.isInt()) {
			TypeInt typeInt = (TypeInt) type;
			int size = typeInt.getSize();
			long longVal;
			if (((TypeInt) type).isSigned()) {
				if (size <= 8) {
					longVal = (Byte) value;
				} else if (size <= 16) {
					longVal = (Short) value;
				} else if (size <= 32) {
					longVal = (Integer) value;
				} else if (size <= 64) {
					longVal = (Long) value;
				} else {
					return value;
				}
			} else {
				if (size <= 8) {
					longVal = ((Byte) value) & 0xFF;
				} else if (size <= 16) {
					longVal = ((Short) value) & 0xFFFF;
				} else if (size <= 32) {
					longVal = ((Integer) value) & 0xFFFFFFFFL;
				} else if (size <= 64) {
					BigInteger bigInt = BigInteger.valueOf((Long) value);
					return bigInt.and(ONE.shiftLeft(64).subtract(ONE));
				} else {
					return value;
				}
			}
			return BigInteger.valueOf(longVal);
		}
		throw new IllegalArgumentException("unexpected type in set");
	}

	static int getIntValue(Object value) {
		if (value instanceof Integer) {
			return (Integer) value;
		} else if (isInt(value)) {
			return ((BigInteger) value).intValue();
		} else if (isString(value)) {
			return Integer.parseInt((String) value);
		}
		throw new IllegalArgumentException("type mismatch in getIntValue");
	}

	/**
	 * If value is an array, returns its number of elements.
	 * 
	 * @param value any runtime value
	 * @return the number of elements, or 0 when the value is not an array
	 */
	static int length(Object value) {
		if (isList(value)) {
			return Array.getLength(value);
		}
		return 0;
	}

	/**
	 * Writes the given value in the given array at the given indexes.
	 * 
	 * @param type
	 *            type of the innermost elements of the array.
	 * @param array
	 *            an array object
	 * @param value
	 *            a value
	 * @param indexes
	 *            indexes
	 */
	static void set(Type type, Object array, Object value, Object... indexes) {
		if (array == null || value == null) {
			return;
		}

		int numIndexes = indexes.length;
		for (int i = 0; i < numIndexes - 1; i++) {
			int index = getIntValue(indexes[i]);
			array = Array.get(array, index);
		}

		int index = getIntValue(indexes[numIndexes - 1]);
		Object valueToSet;
		if (type.isBool() && isBool(value) || type.isString() && isString(value)) {
			valueToSet = value;
		} else if (type.isFloat() && isFloat(value)) {
			BigDecimal floatVal = (BigDecimal) value;
			valueToSet = floatVal.floatValue();
		} else if (type.isInt() && isInt(value)) {
			TypeInt typeInt = (TypeInt) type;
			int size = typeInt.getSize();
			BigInteger intVal = (BigInteger) value;
			if (size <= 8) {
				valueToSet = intVal.byteValue();
			} else if (size <= 16) {
				valueToSet = intVal.shortValue();
			} else if (size <= 32) {
				valueToSet = intVal.intValue();
			} else if (size <= 64) {
				valueToSet = intVal.longValue();
			} else {
				valueToSet = value;
			}
		} else {
			throw new IllegalArgumentException("unexpected type in set");
		}
		Array.set(array, index, valueToSet);
	}

}
