/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.ERR_ARRAY_INDEX_RANGE;
import static com.neosyn.cg.validation.IssueCodes.ERR_BOOL_BIT_SELECT;
import static com.neosyn.cg.validation.IssueCodes.ERR_NON_CONSTANT_BIT_SELECT;
import static com.neosyn.cg.validation.IssueCodes.ERR_TYPE_MISMATCH;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.cg.internal.validation.ValueRanges.Interval;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.util.TypePrinter;
import com.neosyn.models.ir.util.ValueUtil;
import java.math.BigInteger;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/** Checks array indexes, bit selects and bit ranges against the type they select from. */
final class IndexChecker extends Checker {

	private final TypeContext context;

	private final LoopCounterRanges loopCounters;

	IndexChecker(ValidationMessageAcceptor acceptor, TypeContext context, LoopCounterRanges loopCounters) {
		super(acceptor);
		this.context = context;
		this.loopCounters = loopCounters;
	}

	/**
	 * Checks the indexes written on a value of {@code type}: there must be as many as it has dimensions, plus
	 * at most one that selects a bit, and a constant index must lie inside its dimension.
	 */
	void checkArrayAccess(EObject source, Type type, EList<CgExpression> indexes) {
		// No indexes, or no valid type: nothing to check at this point.
		if (indexes.isEmpty() || type == null) {
			return;
		}

		int actual = indexes.size();
		int dimensions = Typer.getNumDimensions(type);
		if (actual < dimensions) {
			error("Type mismatch: cannot convert from array to scalar", source, null, ERR_TYPE_MISMATCH);
		} else if (actual > dimensions + 1) {
			error("Type mismatch: cannot convert from number to array", source, null, ERR_TYPE_MISMATCH);
		} else if (actual == dimensions + 1) {
			// One index more than dimensions selects a bit.
			checkBitSelect(type, indexes.get(actual - 1));
		}

		if (actual >= dimensions && type instanceof TypeArray array) {
			checkConstantIndexes(source, array, indexes);
		}
	}

	/**
	 * A constant index must lie inside its dimension: {@code arr[4]} on {@code u8 arr[4]} would read arr[0] on
	 * every back end -- the address is masked to its width -- with no message. Only an index that folds to a
	 * constant (a literal, a const, a generic parameter) or is the counter of a constant-bound {@code for}
	 * loop is checked.
	 */
	private void checkConstantIndexes(EObject source, TypeArray type, EList<CgExpression> indexes) {
		EList<Integer> sizes = type.getDimensions();
		for (int k = 0; k < sizes.size() && k < indexes.size(); k++) {
			Integer size = sizes.get(k);
			if (size == null) {
				continue;
			}

			Interval reached = valuesOf(indexes.get(k));
			if (reached == null) {
				continue;
			}

			boolean outside = reached.low().signum() < 0 || reached.high().compareTo(BigInteger.valueOf(size - 1L)) > 0;
			if (outside) {
				error(indexOutOfRange(source, reached, size), indexes.get(k), null, ERR_ARRAY_INDEX_RANGE);
			}
		}
	}

	/** The values an index takes: its constant value, or the range of a loop counter; null when unknown. */
	private Interval valuesOf(CgExpression index) {
		Object value = context.evaluate(index);
		if (ValueUtil.isInt(value)) {
			return Interval.of((BigInteger) value);
		}
		return loopCounters.loopIndexRange(index);
	}

	private static String indexOutOfRange(EObject source, Interval reached, int size) {
		String shown = reached.low().equals(reached.high()) ? reached.low().toString()
				: reached.low() + ".." + reached.high();
		return "index " + shown + " is out of range for '" + arrayName(source) + "' (" + size
				+ (size == 1 ? " entry" : " entries") + ", 0.." + (size - 1)
				+ "); a vector array has one entry per value written by its generator, so index it the way"
				+ " the generator wrote it";
	}

	/** The array's name as written, for the message (`y`, or `V.y` for a bundle member). */
	private static String arrayName(EObject source) {
		EObject target = source instanceof StatementAssign assign ? assign.getTarget() : source;
		if (!(target instanceof ExpressionVariable variable) || variable.getSource() == null) {
			return "array";
		}

		StringBuilder name = new StringBuilder();
		for (EObject object : variable.getSource().getObjects()) {
			if (object instanceof Named named) {
				name.append(name.length() == 0 ? "" : ".").append(named.getName());
			}
		}
		return name.length() > 0 ? name.toString() : "array";
	}

	/**
	 * Checks the bit selected by {@code index} on a variable of the given type exists. The lowering needs the
	 * bit number at compile time: without it the simulator, the Verilog and the VHDL all used a fixed bit (a
	 * popcount over {@code v[i]} gave 0).
	 */
	private void checkBitSelect(Type type, CgExpression index) {
		// An array's bit select applies to its element.
		Type scalar = type instanceof TypeArray array ? array.getElementType() : type;
		if (scalar instanceof TypeBool) {
			errorBoolBitSelect(index);
			return;
		}

		Object value = context.evaluate(index);
		if (!ValueUtil.isInt(value)) {
			error("A bit select needs a compile-time constant index (a literal, a const or a generic"
					+ " parameter); this index is computed at run time, as a `for` index is. To test"
					+ " bit after bit, keep a mask: `if ((v & mask) != 0)`, then `mask = mask << 1`",
					index, null, ERR_NON_CONSTANT_BIT_SELECT);
			return;
		}

		// The selected bit must exist: `w[99]` on a u16 is an error.
		if (scalar instanceof TypeInt typeInt) {
			BigInteger bit = (BigInteger) value;
			int size = typeInt.getSize();
			if (bit.signum() < 0 || bit.compareTo(BigInteger.valueOf(size)) >= 0) {
				error("Type mismatch: bit " + bit + " does not exist in a " + size + "-bit value (bits 0 to "
						+ (size - 1) + ")", index, null, ERR_TYPE_MISMATCH);
			}
		}
	}

	/**
	 * Checks the constant bounds of a range {@code w[hi:lo]}, on either side of an assignment, against the
	 * element width. Returns the range width, or -1 when it is not a valid constant range (an error has been
	 * reported, or the bounds are not known).
	 */
	int checkSliceBounds(ExpressionVariable expr) {
		Type type = context.typeOf(expr.getSource());
		Type scalar = type instanceof TypeArray array ? array.getElementType() : type;
		if (scalar instanceof TypeBool) {
			errorBoolBitSelect(expr);
			return -1;
		}

		Object hi = context.tryEvaluate(expr.getSliceHigh());
		Object lo = context.tryEvaluate(expr.getSliceLow());
		if (!ValueUtil.isInt(hi) || !ValueUtil.isInt(lo)) {
			return -1;
		}

		int high = ((BigInteger) hi).intValue();
		int low = ((BigInteger) lo).intValue();
		String name = nameOf(expr);
		if (low < 0 || high < low) {
			error(misorderedRange(high, low, name), expr, null, ERR_TYPE_MISMATCH);
			return -1;
		}

		if (scalar instanceof TypeInt typeInt && high >= typeInt.getSize()) {
			error("Bits [" + high + ":" + low + "] are outside " + name + " (" + new TypePrinter().toString(scalar)
					+ ", bits " + (typeInt.getSize() - 1) + "..0)", expr, null, ERR_TYPE_MISMATCH);
			return -1;
		}
		return high - low + 1;
	}

	private static String misorderedRange(int high, int low, String name) {
		String hint = high < low && low >= 0 ? "; did you mean [" + low + ":" + high + "]?" : "";
		return "Bit range [" + high + ":" + low + "] of " + name + " must be written [high:low] with 0 <= low <= high"
				+ hint;
	}

	private static String nameOf(ExpressionVariable expr) {
		Variable variable = expr.getSource().getVariable();
		return variable == null ? "the value" : "'" + variable.getName() + "'";
	}

	private void errorBoolBitSelect(EObject source) {
		error("Type mismatch: a bool has no bits to select — declare the variable as an integer"
				+ " (e.g. u16) to take its bits", source, null, ERR_BOOL_BIT_SELECT);
	}
}
