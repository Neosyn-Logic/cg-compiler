/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.util;

import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeInt;
import java.math.BigInteger;
import java.util.Iterator;

/**
 * This class defines static utility methods to deal with types.
 * 
 */
public final class TypeUtil {

	private TypeUtil() {
		// Static helpers only.
	}

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/**
	 * Returns <code>true</code> if an expression of type src can be assigned to a target of type
	 * dst.
	 * 
	 * @param src
	 *            a type
	 * @param dst
	 *            the type src should be converted to
	 * @return <code>true</code> if type src can be converted to type dst
	 */
	public static boolean canAssign(Type src, Type dst) {
		if (src == null || dst == null) {
			return false;
		}

		if (src.isBool() && dst.isBool() || src.isString() && dst.isString()) {
			return true;
		}

		int srcSize = 0;
		if (src.isInt()) {
			TypeInt srcInt = (TypeInt) src;
			srcSize = srcInt.getSize();
		}

		int dstSize = 0;
		if (dst.isInt()) {
			TypeInt dstInt = (TypeInt) dst;
			dstSize = dstInt.getSize();
		}

		if (src.isInt() && dst.isInt()) {
			return srcSize <= dstSize;
		}

		if (src.isInt() && dst.isFloat()) {
			return true;
		}

		if (src.isArray() && dst.isArray()) {
			TypeArray typeSrc = (TypeArray) src;
			TypeArray typeDst = (TypeArray) dst;
			// Recursively check type convertibility
			if (canAssign(typeSrc.getElementType(), typeDst.getElementType())) {
				Iterator<Integer> itD = typeDst.getDimensions().iterator();
				Iterator<Integer> itS = typeSrc.getDimensions().iterator();
				// Require the same dimensions. (The previous loop never advanced
				// its iterators, so it spun forever the moment an array type
				// reached it — e.g. an array-literal local initializer under the
				// TypeChecker, which only began running on the CLI path once
				// validation was wired in.)
				while (itD.hasNext() && itS.hasNext()) {
					if (!itD.next().equals(itS.next())) {
						// same rank so far but a differing dimension
						return false;
					}
				}
				// assignable only when both ranks are fully consumed
				return !itD.hasNext() && !itS.hasNext();
			}
		}

		return false;
	}

	/**
	 * Returns <code>true</code> if an expression of type src can be assigned to a target of type
	 * dst, or if src is 0 or 1 and dst is a bool type.
	 * 
	 * @param src
	 *            a type
	 * @param dst
	 *            the type src should be converted to
	 * @return <code>true</code> if type src can be converted to type dst
	 */
	public static boolean canAssignBool(Type src, Type dst) {
		if (canAssign(src, dst)) {
			return true;
		}

		if (dst.isBool()) {
			if (src.isInt()) {
				return ((TypeInt) src).getSize() == 1;
			}
		}

		return false;
	}

	/**
	 * Like {@link #canAssignBool(Type, Type)} but ALSO permits assigning a wider
	 * integer to a narrower one (silent truncation to the target width). Used for
	 * assignments to a LOCAL variable of an explicitly declared width, where that
	 * width is the developer's stated intent — exactly like a Verilog {@code reg}
	 * or a C {@code uintN_t} ({@code x = x << 1} keeps the low bits, no diagnostic).
	 * Interface boundaries (port writes, function returns, connections) must keep
	 * the strict {@link #canAssign}/{@link #canAssignBool} check, where an
	 * unintended narrowing is the dangerous silent-truncation class of bugs.
	 */
	public static boolean canAssignBoolTruncating(Type src, Type dst) {
		boolean bothInts = src != null && dst != null && src.isInt() && dst.isInt();
		return bothInts || canAssignBool(src, dst);
	}

	/**
	 * Returns <code>true</code> if an expression of type src can be casted to a target of type dst.
	 * 
	 * @param src
	 *            source type
	 * @param dst
	 *            target type
	 * @return <code>true</code> if type src can be casted to type dst
	 */
	public static boolean canCast(Type src, Type dst) {
		if (src == null || dst == null) {
			return false;
		}

		return src.isBool() && dst.isBool() || src.isString() && dst.isString()
				|| (src.isInt() || src.isFloat()) && (dst.isInt() || dst.isFloat());
	}

	/**
	 * Returns a new type that is as large as the biggest type and compatible with both. If no such
	 * type exists (e.g. when types are not compatible with each other), <code>null</code> is
	 * returned.
	 * 
	 * @param t1
	 *            a type
	 * @param t2
	 *            another type
	 * @return a type compatible with the given types and big enough to contain both
	 */
	public static Type getLargest(Type t1, Type t2) {
		if (t1 == null || t2 == null) {
			return null;
		}

		if (t1.isBool() && t2.isBool()) {
			return ir.createTypeBool();
		} else if (t1.isString() && t2.isString()) {
			return ir.createTypeString();
		} else if (t1.isInt() && t2.isInt()) {
			TypeInt ti1 = (TypeInt) t1;
			TypeInt ti2 = (TypeInt) t2;
			boolean signed = ti1.isSigned() || ti2.isSigned();
			int size = Math.max(ti1.getSize(), ti2.getSize());
			return ir.createTypeInt(size, signed);
		} else if (t1.isArray() && t2.isArray()) {
			TypeArray lt1 = (TypeArray) t1;
			TypeArray lt2 = (TypeArray) t2;
			Type type = getLargest(lt1.getElementType(), lt2.getElementType());
			if (type != null) {
				// only return a list when the underlying type is valid
				TypeArray array = ir.createTypeArray();
				array.setElementType(type);
				Iterator<Integer> itD = lt1.getDimensions().iterator();
				Iterator<Integer> itS = lt2.getDimensions().iterator();
				boolean ok = true;
				while (itD.hasNext()) {
					if (!itS.hasNext()) {
						// not the same dimensions
						ok = false;
					} else {
						int sizeD = itD.next();
						int sizeS = itS.next();
						int dim = Math.min(sizeD, sizeS);
						array.getDimensions().add(dim);
					}
				}

				// not ok if itD finished but not itS
				ok &= !itS.hasNext();

				if (ok) {
					return array;
				}

				// not ok: delete array
				IrUtil.delete(array);
			}
		}

		return null;
	}

	/**
	 * Returns the largest of the two types, one bit wider, so that a sum of two values of these types fits.
	 *
	 * @param t1 a type
	 * @param t2 another type
	 * @return the widened type, or {@code null} if the types have no common type
	 */
	public static Type getLargestPlus1(Type t1, Type t2) {
		Type type = getLargest(t1, t2);
		if (type instanceof TypeInt) {
			TypeInt typeInt = (TypeInt) type;
			typeInt.setSize(typeInt.getSize() + 1);
		}
		return type;
	}

	/**
	 * Returns the number of bits in the two's-complement representation of the given number,
	 * including a sign bit <i>only</i> if <code>number</code> is less than zero.
	 * 
	 * @param number
	 *            a number
	 * @return the number of bits in the two's-complement representation of the given number,
	 *         <i>including</i> a sign bit
	 */
	public static int getSize(BigInteger number) {
		int cmp = number.compareTo(BigInteger.ZERO);
		if (cmp == 0) {
			// 0 is represented as a u1
			return 1;
		} else {
			int bitLength = number.bitLength();
			return (cmp > 0) ? bitLength : bitLength + 1;
		}
	}

	/**
	 * Returns the number of bits in the two's-complement representation of the given number,
	 * including a sign bit <i>only</i> if <code>number</code> is less than zero.
	 * 
	 * @param number
	 *            a number
	 * @return the number of bits in the two's-complement representation of the given number,
	 *         <i>including</i> a sign bit
	 */
	public static int getSize(long number) {
		return getSize(BigInteger.valueOf(number));
	}

	/**
	 * Returns the size in bits of the given type. Returns <code>0</code> if the size does not make
	 * sense (e.g. for void).
	 * 
	 * @param type
	 *            a type
	 * @return a size: 1 for bool, n for TypeInt(n), n * d1 * d2 * ... for TypeArray(n, dims), 0 for
	 *         others.
	 */
	public static int getSize(Type type) {
		if (type.isBool()) {
			return 1;
		} else if (type.isInt()) {
			TypeInt typeInt = (TypeInt) type;
			return typeInt.getSize();
		} else if (type.isArray()) {
			TypeArray array = (TypeArray) type;
			int size = getSize(array.getElementType());
			for (int dim : array.getDimensions()) {
				size *= dim;
			}
			return size;
		}

		return 0;
	}

	/**
	 * Returns the smallest type of (t1, t2). When t1 and t2 have different signedness (e.g. one is
	 * a int and the other is a uint), an int is returned.
	 * 
	 * @param t1
	 *            a type
	 * @param t2
	 *            another type
	 * @return the smallest of the given types
	 */
	public static Type getSmallest(Type t1, Type t2) {
		if (t1.isBool() && t2.isBool()) {
			return ir.createTypeBool();
		} else if (t1.isInt() && t2.isInt()) {
			TypeInt ti1 = (TypeInt) t1;
			TypeInt ti2 = (TypeInt) t2;
			boolean signed = ti1.isSigned() || ti2.isSigned();
			int size = Math.min(ti1.getSize(), ti2.getSize());
			return ir.createTypeInt(size, signed);
		}

		return null;
	}

	/**
	 * Returns a new type whose size is the sum of the two given types' sizes. If types are not
	 * compatible, returns <code>null</code>.
	 * 
	 * @param t1
	 *            type 1
	 * @param t2
	 *            type 2
	 * @return a type
	 */
	public static Type getSum(Type t1, Type t2) {
		Type type = getLargest(t1, t2);
		if (type instanceof TypeInt) {
			TypeInt ti1 = (TypeInt) t1;
			TypeInt ti2 = (TypeInt) t2;
			TypeInt typeInt = (TypeInt) type;
			int size1 = ti1.getSize();
			int size2 = ti2.getSize();
			typeInt.setSize(size1 + size2);
		}
		return type;
	}

	/**
	 * Returns the type of the given expression.
	 * 
	 * @param expr
	 *            an expression
	 * @return a type
	 */
	public static Type getType(Expression expr) {
		return new ExpressionTyper().computeType(expr);
	}

	/**
	 * Returns the type of a binary expression whose left operand has type t1 and right operand has
	 * type t2, and whose operator is given.
	 * 
	 * @param op
	 *            operator
	 * @param t1
	 *            type of the first operand
	 * @param t2
	 *            type of the second operand
	 * @return the type of the binary expression, or <code>null</code>
	 */
	public static Type getTypeBinary(OpBinary op, Type t1, Type t2, Object amount) {
		if (t1 == null || t2 == null) {
			return null;
		}

		Type type = tryGetPreciseType(t1, op, amount);
		if (type != null) {
			return type;
		}

		switch (op) {
			case BITAND:
				return getSmallest(t1, t2);

			case BITOR:
			case BITXOR:
				return getLargest(t1, t2);

			case TIMES:
				return getSum(t1, t2);

			case MINUS:
			case PLUS:
				return getLargestPlus1(t1, t2);

			case EQ:
			case NE:
				// can compare (in)equality of any two compatible types
				if (getLargest(t1, t2) != null) {
					return ir.createTypeBool();
				}
				return null;

			case GE:
			case GT:
			case LE:
			case LT:
				// can compare any two compatible types (except bool)
				Type largest = getLargest(t1, t2);
				if (largest != null && !largest.isBool()) {
					return ir.createTypeBool();
				}
				return null;

			case LOGIC_AND:
			case LOGIC_OR:
				// operands must be booleans
				if (t1.isBool() && t2.isBool()) {
					return ir.createTypeBool();
				}
				return null;

			default:
				// shifts, div, mod are typed by tryGetPreciseType
				// exp is not typed
				return null;
		}
	}

	/**
	 * Returns the type of a unary expression whose operand has type type and whose operator is
	 * given.
	 * 
	 * @param op
	 *            operator
	 * @param type
	 *            type of the first operand
	 * @return the type of the unary expression, or <code>null</code>
	 */
	public static Type getTypeUnary(OpUnary op, Type type, Object value) {
		if (type == null) {
			return null;
		}

		switch (op) {
			case BITNOT:
				// operand must be int
				if (type.isInt()) {
					return IrUtil.copy(type);
				}
				return null;

			case LOGIC_NOT:
				// operand must be boolean
				if (type.isBool()) {
					return ir.createTypeBool();
				}
				return null;

			case MINUS:
				// operand is constant: type as literal
				if (ValueUtil.isInt(value)) {
					BigInteger negated = (BigInteger) ValueUtil.negate(value);
					return ir.createTypeIntOrUint(negated);
				}

				// -x <=> 0 - x <=> adds one bit to the type of x
				if (type.isInt()) {
					int size = ((TypeInt) type).getSize();
					return ir.createTypeInt(size + 1, true);
				}
				return null;

			default:
				return null;
		}
	}

	/**
	 * Tries to get a precise type for a shift, division or modulo whose right operand is a compile-time integer.
	 *
	 * @param t1 type of the left operand
	 * @param op the operator
	 * @param val2 value of the right operand, if it is a compile-time integer
	 * @return the precise type, or {@code null} when none can be derived
	 */
	private static Type tryGetPreciseType(Type t1, OpBinary op, Object val2) {
		if (!ValueUtil.isInt(val2)) {
			return null;
		}

		int n = ((BigInteger) val2).intValue();
		if (n == 0 && (op == OpBinary.SHIFT_LEFT || op == OpBinary.SHIFT_RIGHT) && t1 instanceof TypeInt) {
			// A shift by 0 is the value itself; left untyped, the operator would be reported as undefined for u8 and u1
			// and the task would fail to generate code.
			return IrUtil.copy(t1);
		}
		if (n <= 0) {
			return null;
		}

		if (!(t1 instanceof TypeInt)) {
			return null;
		}

		TypeInt typeInt = (TypeInt) IrUtil.copy(t1);
		if (op == OpBinary.DIV) {
			// quotient of an W-bit value by n needs at most W - floor(log2 n) bits, and never
			// fewer than 1 (a divisor larger than the operand yields a constant 0).
			int size = BigInteger.valueOf(n - 1).bitLength();
			typeInt.setSize(Math.max(1, typeInt.getSize() - size));
		} else if (op == OpBinary.MOD) {
			// remainder is < n AND <= the dividend, so it fits in min(ceil(log2 n), W) bits.
			int size = BigInteger.valueOf(n - 1).bitLength();
			typeInt.setSize(Math.min(size, typeInt.getSize()));
		} else if (op == OpBinary.SHIFT_LEFT) {
			typeInt.setSize(typeInt.getSize() + n);
		} else if (op == OpBinary.SHIFT_RIGHT) {
			typeInt.setSize(typeInt.getSize() - n);
		} else {
			return null;
		}

		return typeInt;
	}

}
