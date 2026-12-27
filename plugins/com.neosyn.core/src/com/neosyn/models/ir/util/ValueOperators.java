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
import static com.neosyn.models.ir.util.ValueUtil.isString;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Arithmetic, bitwise and logical operators applied to runtime values, as used by {@link ValueUtil#compute}.
 */
final class ValueOperators {

	private ValueOperators() {
		// Not instantiable.
	}

	/**
	 * Returns a new integer equal to the sum of the two operands, or <code>null</code> if the two
	 * operands are not both floats or integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object add(Object val1, Object val2) {
		if (isFloat(val1) && isFloat(val2)) {
			return ((BigDecimal) val1).add((BigDecimal) val2);
		} else if (isFloat(val1) && isInt(val2)) {
			return ((BigDecimal) val1).add(new BigDecimal((BigInteger) val2));
		} else if (isInt(val1) && isFloat(val2)) {
			return new BigDecimal((BigInteger) val1).add((BigDecimal) val2);
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).add((BigInteger) val2);
		} else if (isString(val1) || isString(val2)) {
			return val1.toString() + val2.toString();
		}
		throw new IllegalArgumentException("type mismatch in add");
	}

	/**
	 * Returns a new integer equal to the bitwise and of the two operands, or <code>null</code> if
	 * the two operands are not both integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object and(Object val1, Object val2) {
		if (isBool(val1) && isBool(val2)) {
			return ((Boolean) val1) & ((Boolean) val2);
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).and((BigInteger) val2);
		}
		throw new IllegalArgumentException("type mismatch in and");
	}

	/**
	 * Returns a new integer equal to the division of the two operands, or <code>null</code> if the
	 * two operands are not both floats or integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object divide(Object val1, Object val2) {

		if (isFloat(val1)) {
			double doubleVal1 = ((BigDecimal) val1).doubleValue();

			if (isFloat(val2)) {
				return new BigDecimal(doubleVal1 / ((BigDecimal) val2).doubleValue());
			} else if (isInt(val2)) {
				return new BigDecimal(doubleVal1 / ((BigInteger) val2).intValue());
			}

		}
		if (isFloat(val2)) {
			double doubleVal2 = ((BigDecimal) val2).doubleValue();

			if (isFloat(val1)) {
				return new BigDecimal(((BigDecimal) val1).doubleValue() / doubleVal2);
			} else if (isInt(val1)) {
				return new BigDecimal(((BigInteger) val1).intValue() / doubleVal2);
			}
		}
		if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).divide((BigInteger) val2);
		}

		throw new IllegalArgumentException("type mismatch in divide");
	}

	/**
	 * If the two operands have the same type, returns a new boolean that is the result of their
	 * comparison; if they do not have the same type, returns <code>null</code>.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a boolean or <code>null</code> in case of type mismatch
	 */
	static Object equals(Object val1, Object val2) {
		if (isBool(val1) && isBool(val2) || isFloat(val1) && isFloat(val2)
				|| isInt(val1) && isInt(val2) || isString(val1) && isString(val2)) {
			return val1.equals(val2);
		} else if (isString(val1) && isInt(val2) || isInt(val1) && isString(val2)) {
			return ValueArrays.getIntValue(val1) == ValueArrays.getIntValue(val2);
		}
		throw new IllegalArgumentException("type mismatch in equals");
	}

	/**
	 * Returns a new boolean that is <code>true</code> if val1 is greater than or equal to val2, or
	 * <code>null</code> if the two operands are not both of the same type.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a boolean value or <code>null</code>
	 */
	static Object ge(Object val1, Object val2) {
		if (isFloat(val1) && isFloat(val2)) {
			return ((BigDecimal) val1).compareTo((BigDecimal) val2) >= 0;
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).compareTo((BigInteger) val2) >= 0;
		}
		throw new IllegalArgumentException("type mismatch in ge");
	}

	/**
	 * Returns a new boolean that is <code>true</code> if val1 is less than or equal to val2, or
	 * <code>null</code> if the two operands are not both of the same type.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a boolean value or <code>null</code>
	 */
	static Object le(Object val1, Object val2) {
		if (isFloat(val1) && isFloat(val2)) {
			return ((BigDecimal) val1).compareTo((BigDecimal) val2) <= 0;
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).compareTo((BigInteger) val2) <= 0;
		}
		throw new IllegalArgumentException("type mismatch in le");
	}

	/**
	 * Returns a new boolean that is <code>true</code> if both val1 and val2 are true, or
	 * <code>null</code> if the two operands are not both of the same type.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a boolean value or <code>null</code>
	 */
	static Object logicAnd(Object val1, Object val2) {
		if (isBool(val1) && isBool(val2)) {
			return ((Boolean) val1) && ((Boolean) val2);
		}
		throw new IllegalArgumentException("type mismatch in logicAnd");
	}

	/**
	 * Returns a new boolean that is <code>!value</code> if value is a boolean, or <code>null</code>
	 * otherwise.
	 * 
	 * @param value
	 *            an object
	 * @return a boolean value or <code>null</code>
	 */
	static Object logicNot(Object value) {
		if (isBool(value)) {
			return !(Boolean) value;
		}
		throw new IllegalArgumentException("type mismatch in logicNot");
	}

	/**
	 * Returns a new boolean that is <code>true</code> if either val1 or val2 is true, or
	 * <code>null</code> if the two operands are not both of the same type.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a boolean value or <code>null</code>
	 */
	static Object logicOr(Object val1, Object val2) {
		if (isBool(val1) && isBool(val2)) {
			return ((Boolean) val1) || ((Boolean) val2);
		}
		throw new IllegalArgumentException("type mismatch in logicOr");
	}

	/**
	 * Returns a new boolean that is <code>true</code> if val1 is less than val2, or
	 * <code>null</code> if the two operands are not both of the same type.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a boolean value or <code>null</code>
	 */
	static Object lt(Object val1, Object val2) {
		if (isFloat(val1) && isFloat(val2)) {
			return ((BigDecimal) val1).compareTo((BigDecimal) val2) < 0;
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).compareTo((BigInteger) val2) < 0;
		}
		throw new IllegalArgumentException("type mismatch in lt");
	}

	/**
	 * Returns a new integer equal to the modulo of the two operands, or <code>null</code> if the
	 * two operands are not both integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object mod(Object val1, Object val2) {
		if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).mod((BigInteger) val2);
		}
		throw new IllegalArgumentException("type mismatch in mod");
	}

	/**
	 * Returns a new integer equal to the product of the two operands, or <code>null</code> if the
	 * two operands are not both floats or integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object multiply(Object val1, Object val2) {
		if (isFloat(val1) && isFloat(val2)) {
			return ((BigDecimal) val1).multiply((BigDecimal) val2);
		} else if (isFloat(val1) && isInt(val2)) {
			return ((BigDecimal) val1).multiply(new BigDecimal((BigInteger) val2));
		} else if (isInt(val1) && isFloat(val2)) {
			return new BigDecimal((BigInteger) val1).multiply((BigDecimal) val2);
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).multiply((BigInteger) val2);
		}
		throw new IllegalArgumentException("type mismatch in multiply");
	}

	/**
	 * Returns a new integer equal to <code>~value</code>, or <code>null</code> if value is not an
	 * integer.
	 * 
	 * @param value
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object not(Object value) {
		if (isInt(value)) {
			return ((BigInteger) value).not();
		}
		throw new IllegalArgumentException("type mismatch in not");
	}

	/**
	 * If the two operands have the same type, returns a new boolean that is the result of their
	 * comparison; if they do not have the same type, returns <code>null</code>.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a boolean or <code>null</code> in case of type mismatch
	 */
	static Object notEquals(Object val1, Object val2) {
		Object result = equals(val1, val2);
		if (isBool(result)) {
			return !(Boolean) result;
		}
		throw new IllegalArgumentException("type mismatch in notEquals");
	}

	/**
	 * Returns a new integer equal to the bitwise or of the two operands, or <code>null</code> if
	 * the two operands are not both integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object or(Object val1, Object val2) {
		if (isBool(val1) && isBool(val2)) {
			return ((Boolean) val1) | ((Boolean) val2);
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).or((BigInteger) val2);
		}
		throw new IllegalArgumentException("type mismatch in or");
	}

	/**
	 * Returns a new integer equal to the first operand left shifted by the right operand, or
	 * <code>null</code> if the two operands are not both integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object pow(Object val1, Object val2) {
		if (isInt(val1) && isInt(val2)) {
			int exponent = ((BigInteger) val2).intValue();
			return ((BigInteger) val1).pow(exponent);
		}
		throw new IllegalArgumentException("type mismatch in pow");
	}

	/**
	 * Returns a new integer equal to the first operand left shifted by the right operand, or
	 * <code>null</code> if the two operands are not both integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object shiftLeft(Object val1, Object val2) {
		if (isInt(val1) && isInt(val2)) {
			int n = ((BigInteger) val2).intValue();
			return ((BigInteger) val1).shiftLeft(n);
		}
		throw new IllegalArgumentException("type mismatch in shiftLeft");
	}

	/**
	 * Returns a new integer equal to the first operand right shifted by the right operand, or
	 * <code>null</code> if the two operands are not both integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object shiftRight(Object val1, Object val2) {
		if (isInt(val1) && isInt(val2)) {
			int n = ((BigInteger) val2).intValue();
			return ((BigInteger) val1).shiftRight(n);
		}
		throw new IllegalArgumentException("type mismatch in shiftRight");
	}

	/**
	 * Returns a new integer equal to the difference of the two operands, or <code>null</code> if
	 * the two operands are not both floats or integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return a float or integer value or <code>null</code>
	 */
	static Object subtract(Object val1, Object val2) {
		if (isFloat(val1) && isFloat(val2)) {
			return ((BigDecimal) val1).subtract((BigDecimal) val2);
		} else if (isFloat(val1) && isInt(val2)) {
			return ((BigDecimal) val1).subtract(new BigDecimal((BigInteger) val2));
		} else if (isInt(val1) && isFloat(val2)) {
			return new BigDecimal((BigInteger) val1).subtract((BigDecimal) val2);
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).subtract((BigInteger) val2);
		}
		throw new IllegalArgumentException("type mismatch in subtract");
	}

	/**
	 * Returns a new integer equal to the bitwise xor of the two operands, or <code>null</code> if
	 * the two operands are not both integers.
	 * 
	 * @param val1
	 *            an object
	 * @param val2
	 *            an object
	 * @return an integer value or <code>null</code>
	 */
	static Object xor(Object val1, Object val2) {
		if (isBool(val1) && isBool(val2)) {
			return ((Boolean) val1) ^ ((Boolean) val2);
		} else if (isInt(val1) && isInt(val2)) {
			return ((BigInteger) val1).xor((BigInteger) val2);
		}
		throw new IllegalArgumentException("type mismatch in xor");
	}

}
