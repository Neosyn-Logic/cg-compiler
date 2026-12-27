/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.ERR_INIT_VALUE_OUT_OF_RANGE;
import static java.math.BigInteger.ZERO;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionFile;
import com.neosyn.cg.cg.ExpressionList;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.instantiation.ArrayFileLoader;
import com.neosyn.cg.internal.validation.ValueRanges.Interval;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.util.TypePrinter;
import java.math.BigInteger;
import java.util.List;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/** Checks that the initial value of a state variable or port fits its type. */
final class InitialValueChecker extends Checker {

	private final TypeContext context;

	InitialValueChecker(ValidationMessageAcceptor acceptor, TypeContext context) {
		super(acceptor);
		this.context = context;
	}

	/**
	 * Checks the initial value of every state variable and port against its type: {@code u2 w = 50;} would
	 * become 2 in every back end without a word, and a 5-value initialiser for a 2-element array would crash
	 * the simulator (index out of bounds) while the Verilog wrote past the array. Both are blocking errors. A
	 * SHORTER initialiser is left alone. Run per instance, so a generic width is known here.
	 */
	void checkStateVariableValues(CgEntity cxEntity) {
		for (Variable variable : EcoreUtil2.eAllOfType(cxEntity, Variable.class)) {
			boolean isStateOrPort = CgUtil.isGlobal(variable) || CgUtil.isPort(variable);
			boolean hasStoredValue = variable.getValue() != null && isStateOrPort && !CgUtil.isFunction(variable);
			if (!hasStoredValue) {
				continue;
			}

			Type type;
			try {
				type = context.typeOf(variable);
			} catch (RuntimeException e) {
				// A type that cannot be computed is reported where it is declared.
				continue;
			}
			checkInitialValue(variable, type, variable.getValue());
		}
	}

	void checkInitialValue(Variable variable, Type type, CgExpression value) {
		if (value instanceof ExpressionFile file) {
			checkFileValue(file, type);
		} else if (type instanceof TypeArray array && value instanceof ExpressionList list) {
			checkArrayValues(variable, array, list);
		} else if (CgUtil.isPort(variable) && type instanceof TypeBool) {
			checkBoolPortValue(value);
		} else if (type instanceof TypeInt typeInt) {
			checkIntValue(typeInt, value);
		}
	}

	/** The file is read here, and every way it can be wrong is an error on the call. */
	private void checkFileValue(ExpressionFile file, Type type) {
		ArrayFileLoader.Result result = ArrayFileLoader.load(file, type);
		if (result.isError()) {
			error(result.error, file, null, INSIGNIFICANT_INDEX, result.code);
		}
	}

	/** An array takes at most one value per element; the values of a one-dimensional array are checked in turn. */
	private void checkArrayValues(Variable variable, TypeArray array, ExpressionList list) {
		List<CgExpression> values = list.getValues();
		int length = array.getDimensions().get(0);
		if (values.size() > length) {
			error("The initial value of '" + variable.getName() + "' has " + values.size() + " values for " + length
					+ " elements", list, null, INSIGNIFICANT_INDEX, ERR_INIT_VALUE_OUT_OF_RANGE);
			return;
		}

		boolean oneDimensional = array.getDimensions().size() == 1;
		if (oneDimensional) {
			for (CgExpression element : values) {
				checkInitialValue(variable, array.getElementType(), element);
			}
		}
	}

	/** A bool port is reset to true or false: `out bool txd = 5;` is an error. */
	private void checkBoolPortValue(CgExpression value) {
		Object evaluated = context.tryEvaluate(value);
		if (evaluated instanceof BigInteger number && !number.equals(ZERO) && !number.equals(BigInteger.ONE)) {
			error("The initial value " + number + " does not fit bool (false or true): write `true` or `false`",
					value, null, INSIGNIFICANT_INDEX, ERR_INIT_VALUE_OUT_OF_RANGE);
		}
	}

	private void checkIntValue(TypeInt type, CgExpression value) {
		if (!(context.tryEvaluate(value) instanceof BigInteger number)) {
			return;
		}

		Interval range = ValueRanges.rangeOf(type);
		if (number.compareTo(range.low()) >= 0 && number.compareTo(range.high()) <= 0) {
			return;
		}

		// What the hardware keeps: the low bits, read as signed when the type is.
		BigInteger modulus = BigInteger.ONE.shiftLeft(type.getSize());
		BigInteger stored = number.mod(modulus);
		if (type.isSigned() && stored.compareTo(range.high()) > 0) {
			stored = stored.subtract(modulus);
		}
		error("The initial value " + number + " does not fit " + new TypePrinter().toString(type) + " ("
				+ range.low() + " to " + range.high() + "): it would be stored as " + stored, value, null,
				INSIGNIFICANT_INDEX, ERR_INIT_VALUE_OUT_OF_RANGE);
	}
}
