/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import java.math.BigInteger;
import org.eclipse.emf.ecore.EObject;

/** Interval arithmetic on the source: the values an expression can take, and whether it is constant. */
final class ValueRanges {

	/** The values something can take, both ends included. */
	record Interval(BigInteger low, BigInteger high) {

		static Interval of(BigInteger value) {
			return new Interval(value, value);
		}

		Interval negate() {
			return new Interval(high.negate(), low.negate());
		}

		Interval plus(Interval other) {
			return new Interval(low.add(other.low), high.add(other.high));
		}

		Interval minus(Interval other) {
			return new Interval(low.subtract(other.high), high.subtract(other.low));
		}

		/** The smallest and the largest of the four products of the ends. */
		Interval times(Interval other) {
			BigInteger[] products = { low.multiply(other.low), low.multiply(other.high), high.multiply(other.low),
					high.multiply(other.high) };
			BigInteger min = products[0];
			BigInteger max = products[0];
			for (BigInteger product : products) {
				min = min.min(product);
				max = max.max(product);
			}
			return new Interval(min, max);
		}

		/** The smallest interval holding both. */
		Interval union(Interval other) {
			return new Interval(low.min(other.low), high.max(other.high));
		}

		Interval shiftedBy(BigInteger offset) {
			return new Interval(low.add(offset), high.add(offset));
		}

		boolean isInside(Interval outer) {
			return low.compareTo(outer.low) >= 0 && high.compareTo(outer.high) <= 0;
		}
	}

	private final TypeContext context;

	ValueRanges(TypeContext context) {
		this.context = context;
	}

	/** The value range of an expression, by interval arithmetic on the source; null when unknown. */
	Interval range(CgExpression e) {
		if (context.tryEvaluate(e) instanceof BigInteger constant) {
			return Interval.of(constant);
		}
		if (e instanceof ExpressionCast cast) {
			return castRange(cast);
		}
		if (e instanceof ExpressionUnary unary && "-".equals(unary.getOperator())) {
			Interval operand = range(unary.getExpression());
			return operand == null ? null : operand.negate();
		}
		if (e instanceof ExpressionBinary binary && isRangeOperator(binary.getOperator())) {
			return arithmeticRange(binary);
		}

		// Anything else can take any value of its type.
		Type type = context.typeOf(e);
		return type instanceof TypeInt typeInt ? rangeOf(typeInt) : null;
	}

	private static boolean isRangeOperator(String operator) {
		return "+".equals(operator) || "-".equals(operator) || "*".equals(operator);
	}

	/** A widening cast keeps the inner range; a narrowing cast wraps on purpose, to the cast type's range. */
	private Interval castRange(ExpressionCast cast) {
		Type castType = context.typeOf(cast);
		Interval inner = range(cast.getExpression());
		if (!(castType instanceof TypeInt typeInt)) {
			return null;
		}

		Interval target = rangeOf(typeInt);
		return inner != null && inner.isInside(target) ? inner : target;
	}

	private Interval arithmeticRange(ExpressionBinary binary) {
		Interval left = range(binary.getLeft());
		Interval right = range(binary.getRight());
		if (left == null || right == null) {
			return null;
		}

		return switch (binary.getOperator()) {
			case "+" -> left.plus(right);
			case "-" -> left.minus(right);
			default -> left.times(right);
		};
	}

	/** Every value an integer type can hold. */
	static Interval rangeOf(TypeInt type) {
		int bits = type.getSize();
		if (type.isSigned()) {
			BigInteger half = BigInteger.ONE.shiftLeft(bits - 1);
			return new Interval(half.negate(), half.subtract(BigInteger.ONE));
		}
		return new Interval(BigInteger.ZERO, BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE));
	}

	/** The variable a bare reference names (`i`, no index, member or call), else null. */
	static Variable plainVariable(CgExpression e) {
		if (!(e instanceof ExpressionVariable ref)) {
			return null;
		}

		boolean isBare = ref.getIndexes().isEmpty() && ref.getMembers().isEmpty() && ref.getSource() != null
				&& ref.getSource().getObjects().size() == 1 && ref.getReady() == null && ref.getParameters().isEmpty();
		if (!isBare) {
			return null;
		}
		EObject named = ref.getSource().getObjects().get(0);
		return named instanceof Variable variable ? variable : null;
	}

	/** Whether the expression folds to an integer at compile time. */
	boolean isConstant(CgExpression e) {
		return context.tryEvaluate(e) instanceof BigInteger;
	}
}
