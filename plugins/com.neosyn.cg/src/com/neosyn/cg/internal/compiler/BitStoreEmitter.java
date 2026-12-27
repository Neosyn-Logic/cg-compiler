/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.internal.TransformerUtil.isFalse;
import static com.neosyn.cg.internal.TransformerUtil.isTrue;
import static java.math.BigInteger.ONE;
import static java.math.BigInteger.ZERO;

import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import java.math.BigInteger;
import java.util.List;

/** Emits the IR that stores one bit of a variable: load, set or clear the bit, store back. */
final class BitStoreEmitter {

	private static final IrFactory IR = IrFactory.eINSTANCE;

	private BitStoreEmitter() {
	}

	/**
	 * Stores one bit. Depending on the IR expression that value evaluates to, it:
	 * <ul>
	 * <li>calls {@link #storeBitSet} if value equals "true" or is an
	 * integer != 0.</li>
	 * <li>calls {@link #storeBitClear} if value equals "false" or "0".
	 * </li>
	 * <li>otherwise it creates an if block with storeBitSet in the then block, and storeBitClear in
	 * the else block.</li>
	 * </ul>
	 * 
	 * @param lineNumber
	 *            line number
	 * @param target
	 *            target variable
	 * @param indexes
	 *            indexes
	 * @param local
	 *            local variable
	 * @param index
	 *            index of the bit to set
	 * @param value
	 *            value of the bit
	 */
	static void storeBit(IrBuilder builder, int lineNumber, Var target, List<Expression> indexes, Var local,
			int index, Expression expr) {
		// get value
		if (isTrue(expr)) {
			storeBitSet(builder, lineNumber, target, indexes, local, index);
		} else if (isFalse(expr)) {
			storeBitClear(builder, lineNumber, target, indexes, local, index);
		} else {
			builder.saveBlocks();

			// create and add block
			BlockIf block = IR.createBlockIf();
			block.setJoinBlock(IR.createBlockBasic());
			block.setLineNumber(lineNumber);

			block.setCondition(expr);
			builder.add(block);

			// "then" block: set bit
			builder.setBlocks(block.getThenBlocks());
			storeBitSet(builder, lineNumber, target, indexes, local, index);

			// "else" block: clear bit
			builder.setBlocks(block.getElseBlocks());
			storeBitClear(builder, lineNumber, target, indexes, local, index);

			builder.restoreBlocks();
		}
	}

	/**
	 * Creates Store(target, indexes, local & 0b110111) (the index of the '0' is given by the index
	 * variable).
	 * 
	 * @param lineNumber
	 *            line number
	 * @param target
	 *            target variable
	 * @param indexes
	 *            indexes
	 * @param local
	 *            local variable (loaded from the target)
	 * @param index
	 *            index of the bit to set
	 */
	private static void storeBitClear(IrBuilder builder, int lineNumber, Var target, List<Expression> indexes,
			Var local, int index) {
		Type type = local.getType();
		int size = ((TypeInt) type).getSize();

		BigInteger mask = ONE.shiftLeft(size).subtract(ONE).clearBit(index);
		Expression value = IR.createExprBinary(IR.createExprVar(local), OpBinary.BITAND,
				IR.createExprInt(mask));

		InstStore store = IR.createInstStore(lineNumber, target, indexes, value);
		builder.add(store);
	}

	/**
	 * Creates Store(target, indexes, local | 0b001000) (the index of the '1' is given by the index
	 * variable).
	 * 
	 * @param lineNumber
	 *            line number
	 * @param target
	 *            target variable
	 * @param indexes
	 *            indexes
	 * @param local
	 *            local variable (loaded from the target)
	 * @param index
	 *            index of the bit to set
	 */
	private static void storeBitSet(IrBuilder builder, int lineNumber, Var target, List<Expression> indexes, Var local,
			int index) {
		BigInteger mask = ZERO.setBit(index);
		Expression value = IR.createExprBinary(IR.createExprVar(local), OpBinary.BITOR,
				IR.createExprInt(mask));

		InstStore store = IR.createInstStore(lineNumber, target, indexes, value);
		builder.add(store);
	}
}
