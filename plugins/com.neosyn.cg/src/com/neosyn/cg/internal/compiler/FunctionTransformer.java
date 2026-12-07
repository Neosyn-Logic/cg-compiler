/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.CgConstants.NAME_SIZEOF;
import static com.neosyn.cg.CgConstants.PROP_LENGTH;
import static com.neosyn.cg.internal.TransformerUtil.getStartLine;
import static com.neosyn.models.ir.OpBinary.BITAND;
import static com.neosyn.models.ir.OpBinary.DIV;
import static com.neosyn.models.ir.OpBinary.MINUS;
import static com.neosyn.models.ir.OpBinary.MOD;
import static com.neosyn.models.ir.OpBinary.PLUS;
import static com.neosyn.models.ir.OpBinary.SHIFT_LEFT;
import static com.neosyn.models.ir.OpBinary.SHIFT_RIGHT;
import static com.neosyn.models.ir.OpBinary.TIMES;
import static java.math.BigInteger.ONE;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;

import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.Block;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgFactory;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionBoolean;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionFloat;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.ExpressionString;
import com.neosyn.cg.cg.ExpressionList;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Statement;
import com.neosyn.cg.cg.StatementAssert;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementBreak;
import com.neosyn.cg.cg.StatementContinue;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementLabeled;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementPrint;
import com.neosyn.cg.cg.StatementReturn;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.cg.util.CgSwitch;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.AstUtil;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.ir.util.ValueUtil;

/**
 * This class transforms Cx statement into IR blocks and instructions.
 * 
 * @see IrBuilder
 */
public class FunctionTransformer extends CgSwitch<EObject>implements Transformer {

	protected static final IrFactory ir = IrFactory.eINSTANCE;

	protected final IrBuilder builder;

	/**
	 * Creates a new function transformer with the given entity.
	 * 
	 * @param entity
	 *            IR entity being created
	 */
	public FunctionTransformer(IInstantiator instantiator, Entity entity) {
		this(new IrBuilder(instantiator, entity));
	}

	/**
	 * Creates a new FunctionTransformer with the given IR builder, and set its expression
	 * transformer to <code>this</code>.
	 * 
	 * @param builder
	 *            IR builder
	 */
	protected FunctionTransformer(IrBuilder builder) {
		this.builder = builder;
		builder.setTransformer(this);
	}

	@Override
	public EObject caseBlock(Block block) {
		for (Statement statement : block.getStmts()) {
			doSwitch(statement);
		}

		return null;
	}

	@Override
	public Expression caseExpressionBinary(ExpressionBinary expression) {
		OpBinary op = OpBinary.getOperator(expression.getOperator());
		Expression e1 = transformExpr(expression.getLeft());
		Expression e2;

		if (op == DIV || op == MOD || op == SHIFT_LEFT || op == SHIFT_RIGHT) {
			// /, %, <<, >> have no runtime datapath inlined here: each needs a
			// compile-time-constant right operand. A / or % by a NON-power-of-two
			// constant is lowered to a reciprocal (magic-number) multiply below; a
			// variable divisor must go through the std.math.Divide built-in instead.
			Object value = builder.instantiator.evaluate(builder.entity, expression.getRight());
			if (!(value instanceof BigInteger)) {
				throw new IllegalArgumentException("the right operand of '" + expression.getOperator()
						+ "' must be a compile-time constant"
						+ (op == DIV || op == MOD
								? " (use the std.math.Divide built-in for a variable divisor)"
								: " (no variable shifter is generated)"));
			}
			BigInteger n = (BigInteger) value;

			if (op == DIV || op == MOD) {
				return lowerConstantDivMod(op, e1, n, expression);
			}

			// shifts must have a constant second operand
			e2 = ir.createExprInt(n);
		} else {
			// default case: transform expression
			e2 = transformExpr(expression.getRight());
		}

		return ir.createExprBinary(e1, op, e2);
	}

	/**
	 * Lowers a constant-divisor {@code e1 / n} or {@code e1 % n} into hardware that matches
	 * C / RISC-V / Verilog integer semantics: floor division for unsigned operands, and
	 * truncation toward zero for signed operands (the rounding the S159 §34 fix pinned down for
	 * powers of two, and what the {@code std.math.Divide} built-in produces).
	 *
	 * <p>
	 * Powers of two keep the cheap shift/mask lowering. Every other positive constant becomes a
	 * reciprocal multiply {@code q = (x * M) >> s} with a magic constant M and shift s. C⏚
	 * {@code *} is full width ({@link TypeUtil#getSum}: an N-bit by K-bit product is N+K bits,
	 * never truncated) and a &gt;64-bit intermediate is carried as a BigInteger in the JVM
	 * simulator, so the wide product is emitted directly; yosys folds the constant multiply back
	 * into shift-adds. The (M, s) choice and this exact lowering are proven against a
	 * brute-force reference for both signednesses (S160 reciprocal-multiply notes).
	 */
	private Expression lowerConstantDivMod(OpBinary op, Expression e1, BigInteger n,
			ExpressionBinary expression) {
		if (n.signum() == 0) {
			throw new IllegalArgumentException((op == DIV ? "division" : "modulo") + " by zero");
		}
		if (n.signum() < 0) {
			throw new IllegalArgumentException("the right operand of '" + expression.getOperator()
					+ "' must be a positive constant (got " + n + ")");
		}

		// Take width/signedness from the ALREADY-TRANSFORMED IR operand, not the Cg AST:
		// computeType() on the AST does not resolve every left-hand form (a port read such as
		// `inp.read() / 3` comes back without a TypeInt), which silently sent signed operands
		// down the wrong path and kept the §34 bug alive.
		Type lhsType = TypeUtil.getType(e1);
		boolean signed = lhsType instanceof TypeInt && ((TypeInt) lhsType).isSigned();
		int width = lhsType instanceof TypeInt ? ((TypeInt) lhsType).getSize() : 32;
		int line = getStartLine(expression);

		int k = n.bitLength() - 1;
		if (k == 0) {
			// n == 1: identity for /, zero for % (both signednesses); avoids a degenerate
			// shift-by-zero, which trips type inference.
			return op == DIV ? e1 : ir.createExprInt(0);
		}

		if (n.bitCount() == 1) {
			// Power of two: keep the cheap shift/mask lowering (§34).
			return lowerPowerOfTwoDivMod(op, e1, n, k, width, signed, line);
		}

		// Non-power-of-two constant. If the divisor exceeds every representable dividend, the
		// quotient is always 0 and the remainder is the dividend itself (also keeps the magic
		// helpers within their proven input range).
		BigInteger maxDividend = signed
				? BigInteger.ONE.shiftLeft(width - 1)            // |most negative| = 2^(N-1)
				: BigInteger.ONE.shiftLeft(width).subtract(ONE); // 2^N - 1
		if (n.compareTo(maxDividend) > 0) {
			return op == DIV ? ir.createExprInt(0) : e1;
		}

		return signed ? lowerSignedMagicDivMod(op, e1, n, width, line)
				: lowerUnsignedMagicDivMod(op, e1, n, width, line);
	}

	/** Power-of-two divisor (n = 2^k, k &gt;= 1): shift/mask, with the §34 signed bias. */
	private Expression lowerPowerOfTwoDivMod(OpBinary op, Expression e1, BigInteger n, int k,
			int width, boolean signed, int line) {
		if (signed) {
			// SIGNED: `>>` FLOORS (toward -inf) and `&` drops the sign, but C, RISC-V DIV/REM and
			// Verilog `/` all TRUNCATE TOWARD ZERO. Left uncorrected, -7/4 yields -2 (not -1) and
			// -7%4 yields 1 (not -3). Bias the dividend by (n-1) when it is negative so the floor
			// lands on the truncated quotient:
			//   mask = a >> (W-1)          0 if a >= 0, -1 if a < 0
			//   bias = mask - (mask << k)  0 if a >= 0, n-1 if a < 0
			//   q    = (a + bias) >> k
			//   r    = a - (q << k)
			// The bias is derived FROM THE MASK, not `mask & (n-1)`: `& (n-1)` infers a k-bit
			// result that is then SIGN-extended, flipping the correction (see §34).
			Var dividend = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_divl");
			builder.add(ir.createInstAssign(dividend, e1));

			Var signMask = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_divs");
			builder.add(ir.createInstAssign(signMask, ir.createExprBinary(
					ir.createExprVar(dividend), SHIFT_RIGHT, ir.createExprInt(width - 1))));

			Expression bias = ir.createExprBinary(ir.createExprVar(signMask), MINUS,
					ir.createExprBinary(ir.createExprVar(signMask), SHIFT_LEFT, ir.createExprInt(k)));
			Expression quotient = ir.createExprBinary(
					ir.createExprBinary(ir.createExprVar(dividend), PLUS, bias), SHIFT_RIGHT,
					ir.createExprInt(k));

			if (op == DIV) {
				return quotient;
			}
			return ir.createExprBinary(ir.createExprVar(dividend), MINUS,
					ir.createExprBinary(quotient, SHIFT_LEFT, ir.createExprInt(k)));
		}

		// UNSIGNED: shift/mask is exact and strictly cheaper than the biased form.
		if (op == DIV) {
			return ir.createExprBinary(e1, SHIFT_RIGHT, ir.createExprInt(k));
		}
		return ir.createExprBinary(e1, BITAND, ir.createExprInt(n.subtract(ONE)));
	}

	/** Unsigned reciprocal-multiply: {@code q = (x * M) >>> s}, {@code r = x - q*d}. */
	private Expression lowerUnsignedMagicDivMod(OpBinary op, Expression e1, BigInteger d, int width,
			int line) {
		BigInteger[] ms = MagicDivision.unsigned(width, d);
		BigInteger m = ms[0];
		int s = ms[1].intValue();
		int mBits = m.bitLength();

		Var dividend = builder.createLocal(line, ir.createTypeInt(width, false), "tmp_udividend");
		builder.add(ir.createInstAssign(dividend, e1));

		// product = dividend * M, full width (getSum => width + mBits, no truncation).
		Var product = builder.createLocal(line, ir.createTypeInt(width + mBits, false),
				"tmp_udivprod");
		builder.add(ir.createInstAssign(product, ir.createExprBinary(ir.createExprVar(dividend),
				TIMES, ir.createExprInt(m))));

		// q = product >> s (logical shift, unsigned).
		Var q = builder.createLocal(line, ir.createTypeInt(width, false), "tmp_udivq");
		builder.add(ir.createInstAssign(q, ir.createExprBinary(ir.createExprVar(product),
				SHIFT_RIGHT, ir.createExprInt(s))));

		if (op == DIV) {
			return ir.createExprVar(q);
		}
		return ir.createExprBinary(ir.createExprVar(dividend), MINUS,
				ir.createExprBinary(ir.createExprVar(q), TIMES, ir.createExprInt(d)));
	}

	/** Signed reciprocal-multiply: {@code q = sra(x * M, s) + (x < 0)}, {@code r = x - q*d}. */
	private Expression lowerSignedMagicDivMod(OpBinary op, Expression e1, BigInteger d, int width,
			int line) {
		BigInteger[] ms = MagicDivision.signed(width, d);
		BigInteger m = ms[0];
		int s = ms[1].intValue();
		int mBits = m.bitLength();

		Var dividend = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_sdividend");
		builder.add(ir.createInstAssign(dividend, e1));

		// Keep M POSITIVE in a signed local one bit wider than its magnitude, so the sign bit is
		// 0 and the multiply is signed*positive with a full-width product — no N-bit
		// magic-number wraparound to reason about.
		Var mag = builder.createLocal(line, ir.createTypeInt(mBits + 1, true), "tmp_sdivm");
		// Widen the LITERAL with a real cast node, not just a computedType tweak. M is POSITIVE
		// but its top magnitude bit is set (0x92492493 for d=7), so at its natural mBits width
		// the MSB reads as a sign bit. The VHDL backend prints a literal at its own width
		// (`x"92492493"` = 32 bits => -1840700269 once VHDL types it `signed` by context), which
		// negates the whole reciprocal multiply — wrong for EVERY dividend, both signs.
		// `computedType` is derived and is NOT serialized into the .ir the HDL backends read
		// back, so it cannot carry this; an ExprCast is a real node that survives. Casting from
		// UNSIGNED mBits to SIGNED mBits+1 zero-extends, keeping the leading 0 that makes M
		// unambiguously positive in both backends.
		Expression magLiteral = ir.cast(ir.createTypeInt(mBits + 1, true),
				ir.createTypeInt(mBits, false), ir.createExprInt(m));
		builder.add(ir.createInstAssign(mag, magLiteral));

		Var product = builder.createLocal(line, ir.createTypeInt(width + mBits + 1, true),
				"tmp_sdivprod");
		builder.add(ir.createInstAssign(product, ir.createExprBinary(ir.createExprVar(dividend),
				TIMES, ir.createExprVar(mag))));

		// q0 = sra(product, s)
		Var q0 = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_sdivq0");
		builder.add(ir.createInstAssign(q0, ir.createExprBinary(ir.createExprVar(product),
				SHIFT_RIGHT, ir.createExprInt(s))));

		// q = q0 + (dividend < 0 ? 1 : 0) = q0 - (dividend >> (width - 1))
		// PIN THE SIGNEDNESS OF THIS SUBTRACTION. Later passes fold q0 away, leaving its
		// definition inlined as a BIT-SELECT of the wide product — and a Verilog bit-select is
		// UNSIGNED. One unsigned operand makes the whole expression unsigned, which silently
		// turns the `>>>` sign-mask below into a LOGICAL shift: the correction becomes +1
		// instead of -1 and every negative quotient lands 2 too low. Casting unsigned->signed at
		// the same width adds no resize, only an explicit $signed(...), which keeps the
		// subtraction (and therefore the shift) arithmetic no matter how q0 is inlined.
		Expression q0Signed = ir.cast(ir.createTypeInt(width, true), ir.createTypeInt(width, false),
				ir.createExprVar(q0), false);
		Var q = builder.createLocal(line, ir.createTypeInt(width, true), "tmp_sdivq");
		builder.add(ir.createInstAssign(q, ir.createExprBinary(q0Signed, MINUS,
				ir.createExprBinary(ir.createExprVar(dividend), SHIFT_RIGHT,
						ir.createExprInt(width - 1)))));

		if (op == DIV) {
			return ir.createExprVar(q);
		}
		// Same trap as the magic constant above, second literal: this DIVISOR multiplies a
		// SIGNED quotient, so VHDL types it signed by context. At its natural width d=7 is
		// "111", which reads as -1 and negates the remainder. Widen by one bit for a leading 0.
		Expression divisor = ir.cast(ir.createTypeInt(d.bitLength() + 1, true),
				ir.createTypeInt(d.bitLength(), false), ir.createExprInt(d));
		return ir.createExprBinary(ir.createExprVar(dividend), MINUS,
				ir.createExprBinary(ir.createExprVar(q), TIMES, divisor));
	}

	@Override
	public Expression caseExpressionBoolean(ExpressionBoolean expression) {
		return ir.createExprBool(expression.isValue());
	}

	@Override
	public Expression caseExpressionCast(ExpressionCast expression) {
		Type targetType = builder.instantiator.computeType(builder.entity, expression.getType());

		CgExpression subExpr = expression.getExpression();
		Type sourceType = builder.instantiator.computeType(builder.entity, subExpr);
		Expression expr = transformExpr(subExpr);

		return ir.cast(targetType, sourceType, expr);
	}

	@Override
	public Expression caseExpressionFloat(ExpressionFloat expression) {
		return ir.createExprFloat(expression.getValue());
	}

	@Override
	public Expression caseExpressionIf(ExpressionIf expression) {
		builder.saveBlocks();

		// create block
		BlockIf block = ir.createBlockIf();
		block.setJoinBlock(ir.createBlockBasic());
		int lineNumber = getStartLine(expression);
		block.setLineNumber(lineNumber);

		// translate condition
		Expression condition = transformExpr(expression.getCondition());
		block.setCondition(condition);

		// add block (must be done after condition has been transformed)
		builder.add(block);

		// update target if necessary
		Type type = builder.instantiator.computeType(builder.entity, expression);
		Var target = builder.createLocal(lineNumber, type, "tmp_if");

		// transforms "then" and "else" expressions
		builder.setBlocks(block.getThenBlocks());
		builder.storeExpr(lineNumber, target, null, expression.getThen());

		builder.setBlocks(block.getElseBlocks());
		builder.storeExpr(lineNumber, target, null, expression.getElse());
		builder.restoreBlocks();

		// return expr
		return ir.createExprVar(target);
	}

	@Override
	public Expression caseExpressionInteger(ExpressionInteger expression) {
		return ir.createExprInt(expression.getValue());
	}

	@Override
	public Expression caseExpressionString(ExpressionString expression) {
		return ir.createExprString(expression.getValue());
	}

	@Override
	public Expression caseExpressionUnary(ExpressionUnary expression) {
		if (NAME_SIZEOF.equals(expression.getOperator())) {
			Object value = builder.instantiator.evaluate(builder.entity, expression);
			return ir.createExprInt(ValueUtil.getInt(value));
		}

		OpUnary op = OpUnary.getOperator(expression.getOperator());
		CgExpression subExpr = expression.getExpression();
		switch (op) {
		case MINUS:
			// replace ExprUnary(-, n) by ExprInt(-n)
			if (subExpr instanceof ExpressionInteger) {
				ExpressionInteger exprInt = (ExpressionInteger) subExpr;
				return ir.createExprInt(exprInt.getValue().negate());
			}

		default:
			// fall-through for other expressions
			Expression expr = transformExpr(subExpr);
			return ir.createExprUnary(op, expr);
		}
	}

	@Override
	public Expression caseExpressionVariable(ExpressionVariable expression) {
		Variable variable = expression.getSource().getVariable();
		if (CgUtil.isFunction(variable)) {
			return translateCall(expression);
		}

		// L2 — enum literal access (`IDLE` or `state_t.IDLE`). The literal
		// is a Variable whose container is the Enum; it has no IR Var.
		// Lower to ExprInt of the literal's effective value (iter #2 honours
		// explicit `LIT = N` values). See .claude/L2_ENUM_DESIGN.md §6.
		if (variable != null && variable.eContainer() instanceof com.neosyn.cg.cg.Enum) {
			return ir.createExprInt(
				CgUtil.getEnumLiteralValue(builder.instantiator, builder.entity, variable));
		}

		String prop = expression.getPropertyName();
		if (PROP_LENGTH.equals(prop)) {
			Object value = builder.instantiator.evaluate(builder.entity, expression);
			return ir.createExprInt((BigInteger) value);
		}

		Var source = builder.getMapping(variable);
		if (source == null) {
			// Struct field access (`p.lo`): `CgUtil.getVariable` returns the
			// StructField (shared between struct instances of the same type)
			// which has no direct IR mapping. Resolve through the per-parent
			// flattened map instead. See .claude/L1_STRUCT_DESIGN.md §7.
			source = builder.getStructFieldVar(expression.getSource());
		}
		if (source == null && !expression.getMembers().isEmpty()) {
			// Tier 2.3: `ps[i].lo` / `ps[i].lo.a` — member access after an index.
			// Resolve the flattened leaf array Var; the index below selects the
			// element.
			source = builder.getStructMemberVar(expression);
		}
		if (source == null) {
			// The variable was null (an unresolved cross-reference) or had no IR
			// mapping. This used to assert ONE cause -- an Inst entity that did not
			// resolve -- and measured S171, it had that exactly backwards: an
			// undefined VARIABLE or FUNCTION in a task body lands here and got told
			// to check an import that has nothing to do with it, while a genuinely
			// unresolved entity (`new NoSuchEntity()`) never reaches this code at
			// all -- it is reported properly as "Couldn't resolve reference to
			// Instantiable". So the entity case is now offered as a possibility
			// rather than stated as the diagnosis.
			//
			// The common case by far is a name the front end ALREADY reported
			// ("zzz cannot be resolved", with file and line). This message is the
			// secondary one, so it says so instead of competing with it.
			throw new IllegalStateException("Unresolved reference '" + describeRef(expression)
					+ "' — the name did not resolve, and the error naming it says where. "
					+ "If it is an instance port, check the instantiated entity is imported "
					+ "or fully qualified.");
		}
		// A `const` declared in ANOTHER entity resolves here to THAT entity's IR Var, because
		// InstantiatorData.getMapping deliberately falls back to the declaring entity when the
		// current one holds no mapping. For a Bundle that is right -- file-scope declarations are
		// emitted into a shared package every module includes. For a Task or Network it is wrong,
		// because those ARE modules: the child's generated module never declares the parent's Var.
		//
		// Emitting the reference anyway is TRAPS T38. `print("LIMIT = ", LIMIT)` inside an inline
		// `new task {}` printed 0 in the bytecode simulator -- no error, no warning, it resolved
		// and was worth zero -- and produced `Unable to bind wire/reg/memory 'LIMIT'` under
		// iverilog. The first symptom in the field was an ArrayIndexOutOfBounds from generated
		// bytecode, pointing at the array rather than at the constant that never wrapped it.
		//
		// The VALUE is available: the Evaluator resolves the same const correctly through the
		// same fallback, which is why `u8 arr[N]` inside such a task already gets the right size.
		// So fold it here instead of referring to a Var that will not exist.
		if (isForeignEntityConstant(variable, source)) {
			return foldForeignConstant(expression, variable);
		}

		Type type = source.getType();
		int dimensions = Typer.getNumDimensions(type);

		// loads variable (do not perform bit selection though)
		int lineNumber = getStartLine(expression);
		Var target = builder.loadVariable(lineNumber, source, expression.getIndexes());

		// bit selection
		ExprVar exprVar = ir.createExprVar(target);

		// RANGE SLICE v[hi:lo] -> (v >> lo) & ((1 << (hi-lo+1)) - 1).
		// Lowered here rather than in the back ends on purpose: every backend already
		// handles shift and mask, so no emitter changes are needed, and it sidesteps the
		// signedness trap in Verilog bit-select (feedback_compiler §45), where a select is
		// unsigned regardless of the operand's declared sign. Bounds are compile-time
		// constants — the grammar's SliceBound admits only literals, names and one +/-.
		if (expression.getSliceHigh() != null && expression.getSliceLow() != null) {
			int high = builder.instantiator.evaluateInt(builder.entity, expression.getSliceHigh());
			int low = builder.instantiator.evaluateInt(builder.entity, expression.getSliceLow());

			// Guard here, in the lowering, rather than in a @Check: the validator hooks were
			// tried and do not fire for this node (see TRAPS), and this path provably runs —
			// a bad slice surfaces as "[neosyn] Transform error in <entity>". Reversed bounds
			// are the reason: v[0:7] would build a mask of (1 << (0-7+1)) - 1, a NEGATIVE
			// shift, producing a garbage mask instead of an error. Silent wrong hardware is
			// the one outcome this must not have.
			if (low < 0) {
				throw new IllegalStateException("bit-slice low bound cannot be negative (got "
						+ low + ") in [" + high + ":" + low + "]");
			}
			if (high < low) {
				throw new IllegalStateException("bit-slice is written [high:low]; got [" + high
						+ ":" + low + "], which is reversed \u2014 write [" + low + ":" + high
						+ "] instead");
			}
			Type sliceType = target.getType();
			if (sliceType instanceof TypeInt) {
				int width = ((TypeInt) sliceType).getSize();
				if (high >= width) {
					throw new IllegalStateException("bit-slice [" + high + ":" + low
							+ "] is outside the width of this value, which is " + width
							+ " bits (valid bits are " + (width - 1) + ":0)");
				}
			}
			Expression shifted = (low == 0) ? exprVar
					: ir.createExprBinary(exprVar, OpBinary.SHIFT_RIGHT, ir.createExprInt(low));
			ExprInt sliceMask = ir.createExprInt(ONE.shiftLeft(high - low + 1).subtract(ONE));
			return ir.createExprBinary(shifted, OpBinary.BITAND, sliceMask);
		}

		if (dimensions < expression.getIndexes().size()) {
			CgExpression exprIndex = expression.getIndexes().get(dimensions);
			int index = builder.instantiator.evaluateInt(builder.entity, exprIndex);
			ExprInt mask = ir.createExprInt(ONE.shiftLeft(index));
			ExprBinary exprBin = ir.createExprBinary(exprVar, OpBinary.BITAND, mask);

			ExprInt shift = ir.createExprInt(0);
			return ir.createExprBinary(exprBin, OpBinary.NE, shift);
		} else {
			return exprVar;
		}
	}

	/**
	 * True when {@code variable} is a compile-time constant declared in a DIFFERENT Task or
	 * Network from the one being built, i.e. one whose IR Var the generated module will not
	 * declare.
	 *
	 * <p>A {@code Bundle} is deliberately excluded: file-scope declarations are emitted into a
	 * shared package that every module includes, so referring to them across entities is correct
	 * and must keep emitting a reference rather than being folded.
	 *
	 * <p>The ownership test is on the IR side ({@code source.eContainer()}) rather than on names,
	 * because that is exactly the question being asked -- does the module being built own this
	 * Var, or did {@code InstantiatorData.getMapping} reach into another entity to find it.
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
	 * Replaces a reference to another entity's constant with its value.
	 *
	 * <p>Anything that does not fold to a scalar is an ERROR rather than a silent reference. The
	 * whole point of T38 is that emitting the reference produced a module that reads zero on one
	 * backend and does not elaborate on the other, so falling back to it would keep the defect for
	 * the cases this cannot handle -- a dynamically indexed constant array, say. Naming the
	 * constant and where it was declared is more useful than either.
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

	@Override
	public EObject caseStatementAssert(StatementAssert stmtAssert) {
		hookBefore(stmtAssert);

		int lineNumber = getStartLine(stmtAssert);
		Expression condition = transformExpr(stmtAssert.getCondition());

		InstCall call = ir.createInstCall(lineNumber, null, null, Arrays.asList(condition));
		call.setAssert(true);
		builder.add(call);

		return null;
	}

	@Override
	public EObject caseStatementAssign(StatementAssign assign) {
		hookBefore(assign);

		if (assign.getOp() == null) {
			// no target
			transformExpr(assign.getValue());
		} else {
			// whole-struct assignment `p2 = p;` → field-wise copy (Tier 2.1).
			// Only a one-segment struct target with no indexes; `p.lo = ...`
			// (two segments) falls through to the scalar field-store path.
			Variable targetStructVar = IrBuilder.asWholeStructVar(
					assign.getTarget().getSource());
			boolean noIndexes = assign.getTarget().getIndexes() == null
					|| assign.getTarget().getIndexes().isEmpty();
			if (targetStructVar != null && noIndexes && "=".equals(assign.getOp())) {
				Struct struct = IrBuilder.asStructType(targetStructVar);
				// `q = port.read();` → field-wise load from the struct port.
				if (assign.getValue() instanceof ExpressionVariable) {
					java.util.Map<String, com.neosyn.models.dpn.Port> portFields =
							builder.getStructPortFields(
									((ExpressionVariable) assign.getValue()).getSource());
					if (portFields != null) {
						builder.loadStructFromPort(getStartLine(assign), targetStructVar,
								portFields, struct);
						return null;
					}
				}
				// `q = other;` → field-wise copy.
				Variable srcStruct = IrBuilder.asWholeStructValue(assign.getValue());
				if (srcStruct != null
						&& builder.copyStruct(getStartLine(assign), targetStructVar,
								srcStruct, struct)) {
					return null;
				}
			}

			// get target — handle `p.lo = ...` via the struct-field map first.
			// See .claude/L1_STRUCT_DESIGN.md §7.
			Variable variable = assign.getTarget().getSource().getVariable();
			Var target = builder.getMapping(variable);
			if (target == null) {
				target = builder.getStructFieldVar(assign.getTarget().getSource());
			}
			if (target == null && !assign.getTarget().getMembers().isEmpty()) {
				// Tier 2.3: `ps[i].lo = ...` — store into the flattened leaf array
				// element (the index on the target selects the element below).
				target = builder.getStructMemberVar(assign.getTarget());
			}

			// transform value
			int lineNumber = getStartLine(assign);
			CgExpression value = AstUtil.getAssignValue(assign);
			builder.storeExpr(lineNumber, target, assign.getTarget().getIndexes(), value);
		}

		return null;
	}

	@Override
	public EObject caseStatementIf(StatementIf stmtIf) {
		hookBefore(stmtIf);

		builder.saveBlocks();

		// transforms all branches (including 'else' branch)
		for (Branch stmt : stmtIf.getBranches()) {
			CgExpression condition = stmt.getCondition();
			if (condition == null) {
				// 'else' branch
				doSwitch(stmt.getBody());
			} else {
				// create If block
				BlockIf node = ir.createBlockIf();
				node.setJoinBlock(ir.createBlockBasic());
				node.setLineNumber(getStartLine(stmtIf));
				node.setCondition(transformExpr(condition));

				// add If to blocks
				builder.add(node);

				// transforms body in the "then" blocks
				builder.setBlocks(node.getThenBlocks());
				doSwitch(stmt.getBody());

				// next branch/else will be appended to the "else" blocks
				builder.setBlocks(node.getElseBlocks());
			}
		}

		builder.restoreBlocks();

		return null;
	}

	@Override
	public EObject caseStatementLabeled(StatementLabeled stmt) {
		return doSwitch(stmt.getStmt());
	}

	@Override
	public EObject caseStatementBreak(StatementBreak stmt) {
		// The scheduler decomposes a loop with break/continue into FSM states
		// (routing break -> loop exit, continue -> loop header) BEFORE this
		// transform runs, so a break should never survive to here. If one does,
		// the loop was not FSM-lowered — an internal scheduler bug. Fail loudly
		// rather than miscompile: a silent-wrong loop exit is the worst trap.
		throw new IllegalArgumentException("internal: 'break' reached IR generation un-lowered"
				+ " (the enclosing loop was not FSM-lowered by the scheduler)");
	}

	@Override
	public EObject caseStatementContinue(StatementContinue stmt) {
		throw new IllegalArgumentException("internal: 'continue' reached IR generation un-lowered"
				+ " (the enclosing loop was not FSM-lowered by the scheduler)");
	}

	/** Hard cap on the number of iterations we will unroll a constant loop into. */
	private static final int MAX_UNROLL = 1024;

	@Override
	public EObject caseStatementLoop(StatementLoop stmtFor) {
		hookBefore(stmtFor);

		// A `for` with a constant trip count is unrolled into straight-line code
		// so it lowers to synthesizable Verilog. Anything not provably constant
		// (data-dependent bound/step, `while`, oversized trip count) falls back
		// to the BlockWhile emission below. See project_cg_limitations.md #1.
		if (tryUnrollConstantLoop(stmtFor)) {
			return null;
		}

		// translate init
		doSwitch(stmtFor.getInit());

		builder.saveBlocks();

		// to track the instructions created when condition was transformed
		List<com.neosyn.models.ir.Block> initNodes = new ArrayList<>();
		builder.setBlocks(initNodes);

		// create the while
		BlockWhile nodeWhile = ir.createBlockWhile();
		nodeWhile.setJoinBlock(ir.createBlockBasic());
		int lineNumber = getStartLine(stmtFor);
		nodeWhile.setLineNumber(lineNumber);

		// transform condition
		Expression condition = transformExpr(stmtFor.getCondition());
		nodeWhile.setCondition(condition);

		// transform body and after
		builder.setBlocks(nodeWhile.getBlocks());
		doSwitch(stmtFor.getBody());
		doSwitch(stmtFor.getAfter());

		// copy instructions
		nodeWhile.getBlocks().addAll(IrUtil.copy(initNodes));

		builder.restoreBlocks();

		// add init nodes and while
		builder.addAll(initNodes);
		builder.add(nodeWhile);

		return null;
	}

	/**
	 * Attempts to unroll a constant-bound {@code for} loop into straight-line IR.
	 * The init value, the condition and the step must all evaluate to compile-time
	 * constants (the loop variable being the only "moving" symbol), the trip count
	 * must be at most {@link #MAX_UNROLL}, and the body must not reassign the loop
	 * variable. On success the loop variable is declared (via the original init),
	 * then for each iteration it is bound to the next constant value and the body is
	 * re-emitted. Returns {@code false} (leaving the IR untouched) when any of these
	 * conditions does not hold, so the caller falls back to the {@code while} lowering.
	 */
	private boolean tryUnrollConstantLoop(StatementLoop stmtFor) {
		// `while` loops reuse StatementLoop with no init/after — not unrollable here.
		if (stmtFor.getInit() == null || stmtFor.getAfter() == null
				|| stmtFor.getCondition() == null || stmtFor.getBody() == null) {
			return false;
		}

		// A loop whose subtree contains a break/continue must be FSM-lowered by the
		// scheduler (which owns break/continue), not unrolled here — unrolling would
		// re-emit the control statement straight into FunctionTransformer, which has
		// no lowering for it. The scheduler already forces such loops non-simple, so
		// this is defence in depth.
		if (CgUtil.loopSubtreeHasLoopControl(stmtFor)) {
			return false;
		}

		// identify the loop variable and its constant start value from the init
		Variable loopVar;
		BigInteger start;
		if (stmtFor.getInit() instanceof StatementVariable) {
			StatementVariable sv = (StatementVariable) stmtFor.getInit();
			if (sv.getVariables().size() != 1) {
				return false;
			}
			loopVar = sv.getVariables().get(0);
			start = asInt(evalConst(loopVar.getValue(), null, null));
		} else if (stmtFor.getInit() instanceof StatementAssign) {
			StatementAssign sa = (StatementAssign) stmtFor.getInit();
			if (!"=".equals(sa.getOp()) || !sa.getTarget().getIndexes().isEmpty()) {
				return false;
			}
			loopVar = sa.getTarget().getSource().getVariable();
			start = asInt(evalConst(sa.getValue(), null, null));
		} else {
			return false;
		}
		if (loopVar == null || start == null) {
			return false;
		}

		// the step must assign the loop variable; reduce it to a value expression
		StatementAssign after = stmtFor.getAfter();
		if (after.getTarget() == null
				|| after.getTarget().getSource().getVariable() != loopVar
				|| !after.getTarget().getIndexes().isEmpty()) {
			return false;
		}
		CgExpression stepExpr = AstUtil.getAssignValue(after);

		// a loop whose body rewrites the index can't be safely unrolled
		if (bodyWritesVariable(stmtFor.getBody(), loopVar)) {
			return false;
		}

		// evaluate the trip values entirely at compile time
		List<BigInteger> values = new ArrayList<>();
		BigInteger cur = start;
		while (true) {
			Object cond = evalConst(stmtFor.getCondition(), loopVar, cur);
			if (!(cond instanceof Boolean)) {
				return false; // condition not provably constant → give up
			}
			if (!((Boolean) cond)) {
				break;
			}
			if (values.size() >= MAX_UNROLL) {
				return false; // too large (or non-terminating) → fall back to while
			}
			values.add(cur);
			BigInteger next = asInt(evalConst(stepExpr, loopVar, cur));
			if (next == null) {
				return false; // step not provably constant → give up
			}
			cur = next;
		}

		// commit: declare the loop variable, then emit the body once per iteration
		// with the index bound to its constant value.
		doSwitch(stmtFor.getInit());
		Var loopVarIr = builder.getMapping(loopVar);
		if (loopVarIr == null) {
			return false;
		}
		int lineNumber = getStartLine(stmtFor);
		for (BigInteger value : values) {
			ExpressionInteger lit = CgFactory.eINSTANCE.createExpressionInteger();
			lit.setValue(value);
			builder.storeExpr(lineNumber, loopVarIr, Collections.emptyList(), lit);
			doSwitch(stmtFor.getBody());
		}
		return true;
	}

	/**
	 * Evaluates {@code expr} to a compile-time constant. The single variable
	 * {@code loopVar} (when non-null) resolves to {@code loopVal}; every other
	 * variable must itself be a constant (resolved through the instantiator).
	 * Returns a {@link BigInteger} or {@link Boolean}, or {@code null} when the
	 * expression is not a compile-time constant.
	 */
	private Object evalConst(CgExpression expr, Variable loopVar, BigInteger loopVal) {
		if (expr == null) {
			return null;
		}
		if (expr instanceof ExpressionInteger) {
			return ((ExpressionInteger) expr).getValue();
		}
		if (expr instanceof ExpressionBoolean) {
			return ((ExpressionBoolean) expr).isValue();
		}
		if (expr instanceof ExpressionVariable) {
			ExpressionVariable ev = (ExpressionVariable) expr;
			Variable v = ev.getSource() == null ? null : ev.getSource().getVariable();
			boolean bare = ev.getIndexes().isEmpty() && ev.getMembers().isEmpty()
					&& ev.getParameters().isEmpty() && ev.getPropertyName() == null;
			if (loopVar != null && v == loopVar && bare) {
				return loopVal;
			}
			return builder.instantiator.evaluate(builder.entity, expr);
		}
		if (expr instanceof ExpressionUnary) {
			ExpressionUnary u = (ExpressionUnary) expr;
			Object value = evalConst(u.getExpression(), loopVar, loopVal);
			if (value == null) {
				return null;
			}
			OpUnary op = OpUnary.getOperator(u.getOperator());
			return ValueUtil.compute(op, value);
		}
		if (expr instanceof ExpressionBinary) {
			ExpressionBinary b = (ExpressionBinary) expr;
			Object left = evalConst(b.getLeft(), loopVar, loopVal);
			Object right = evalConst(b.getRight(), loopVar, loopVal);
			if (left == null || right == null) {
				return null;
			}
			OpBinary op = OpBinary.getOperator(b.getOperator());
			return ValueUtil.compute(left, op, right);
		}
		if (expr instanceof ExpressionIf) {
			ExpressionIf eif = (ExpressionIf) expr;
			Object c = evalConst(eif.getCondition(), loopVar, loopVal);
			if (!(c instanceof Boolean)) {
				return null;
			}
			return evalConst(((Boolean) c) ? eif.getThen() : eif.getElse(), loopVar, loopVal);
		}
		if (expr instanceof ExpressionCast) {
			// the synthetic step expression (`k++` → `(T)(k + 1)`) wraps the
			// arithmetic in a cast; evaluate through it. The trip-count cap below
			// guards against an unmodelled wrap turning into a runaway unroll.
			return evalConst(((ExpressionCast) expr).getExpression(), loopVar, loopVal);
		}
		// anything else (function call, list, …) — try a pure-constant evaluation
		return builder.instantiator.evaluate(builder.entity, expr);
	}

	private static BigInteger asInt(Object value) {
		return value instanceof BigInteger ? (BigInteger) value : null;
	}

	/** Returns true if any assignment inside {@code body} targets {@code var}. */
	private static boolean bodyWritesVariable(EObject body, Variable var) {
		Iterator<EObject> it = EcoreUtil.getAllContents(body, true);
		while (it.hasNext()) {
			EObject obj = it.next();
			if (obj instanceof StatementAssign) {
				StatementAssign assign = (StatementAssign) obj;
				if (assign.getOp() != null && assign.getTarget() != null
						&& assign.getTarget().getSource() != null
						&& assign.getTarget().getSource().getVariable() == var) {
					return true;
				}
			}
		}
		return false;
	}

	@Override
	public EObject caseStatementPrint(StatementPrint print) {
		hookBefore(print);

		int lineNumber = getStartLine(print);
		InstCall call = ir.createInstCall(lineNumber, null, null,
				builder.transformExpressions(print.getArgs()));
		call.setPrint(true);
		builder.add(call);

		return null;
	}

	@Override
	public EObject caseStatementReturn(StatementReturn stmtReturn) {
		hookBefore(stmtReturn);

		InstReturn instReturn = ir.createInstReturn(transformExpr(stmtReturn.getValue()));
		builder.add(instReturn);
		return instReturn;
	}

	@Override
	public EObject caseStatementVariable(StatementVariable stmtVar) {
		for (Variable variable : stmtVar.getVariables()) {
			doSwitch(variable);
		}

		return null;
	}

	@Override
	public EObject caseVariable(Variable variable) {
		if (CgUtil.isFunction(variable)) {
			// function
			builder.setProcedure(variable);
			Procedure procedure = builder.getProcedure();

			// Clear existing parameters/blocks to prevent duplication on re-transformation
			procedure.getParameters().clear();
			procedure.getBlocks().clear();

			// transform parameters
			for (Variable parameter : variable.getParameters()) {
				procedure.getParameters().add(builder.transformLocal(parameter));
			}

			// transform body
			doSwitch(variable.getBody());

			return procedure;
		} else {
			// local variable
			hookBefore(variable);

			// struct-typed local: flatten to N scalar field IR Vars (`p$lo`,
			// `p$hi`). A whole-struct initializer (`Pair p = other;`) lowers to
			// a field-wise copy (Tier 2.1) — see .claude/L1_STRUCT_DESIGN.md §2.
			Struct struct = IrBuilder.asStructType(variable);
			if (struct != null) {
				builder.transformStructLocal(variable, struct);
				CgExpression value = (CgExpression) variable.getValue();
				// `Pair q = port.read();` → field-wise load from the struct port
				// (checked first: handles cross-task multi-segment port refs).
				if (value instanceof ExpressionVariable) {
					java.util.Map<String, com.neosyn.models.dpn.Port> portFields =
							builder.getStructPortFields(((ExpressionVariable) value).getSource());
					if (portFields != null) {
						builder.loadStructFromPort(getStartLine(variable), variable, portFields,
								struct);
						return null;
					}
				}
				// `Pair q = other;` → field-wise copy.
				Variable srcStruct = IrBuilder.asWholeStructValue(value);
				if (srcStruct != null) {
					builder.copyStruct(getStartLine(variable), variable, srcStruct, struct);
				}
				return null;
			}

			// creates local variable and adds it to this procedure
			Var var = builder.transformLocal(variable);
			builder.getProcedure().getLocals().add(var);
			builder.noteDeclaration(variable, var);

			// assign a value (if any) to the variable
			CgExpression value = (CgExpression) variable.getValue();
			if (value instanceof ExpressionList) {
				// array-literal init `int<32> a[4] = {10, 20, 30, 40};` → one
				// indexed store per element.
				builder.storeArrayLiteral(var.getLineNumber(), var, (ExpressionList) value);
			} else if (value != null) {
				builder.storeExpr(var.getLineNumber(), var, null, value);
			}

			return null;
		}
	}

	@Override
	public EObject doSwitch(EObject eObject) {
		if (eObject == null) {
			return null;
		}
		return doSwitch(eObject.eClass(), eObject);
	}

	/**
	 * Hook called at the beginning of a statement/variable.
	 */
	protected void hookBefore(EObject eObject) {
		// only used by ActionTransformer
	}

	@Override
	public final Expression transformExpr(CgExpression expression) {
		return (Expression) doSwitch(expression);
	}

	/**
	 * Translates a call represented by the given expression to an IR InstCall.
	 * 
	 * @param expression
	 *            an expression variable referencing a function
	 * @return an ExprVar
	 */
	private Expression translateCall(ExpressionVariable expression) {
		Variable variable = expression.getSource().getVariable();

		// retrieve IR procedure
		Procedure proc = builder.getProcedure(variable);
		if (proc == null) {
			// The called function has no IR Procedure — typically because the
			// function body failed to compile (e.g. a validation error like
			// assigning to a const parameter), so it was never built. Surface a
			// useful error instead of NPE-ing on proc.getReturnType(). Mirrors
			// the unresolved-reference guard above.
			String refText = describeRef(expression);
			// Most common concrete cause: a value-returning function that isn't
			// declared `const` is never built, so the call has no body. Say so.
			if (variable != null && variable.eContainer() instanceof com.neosyn.cg.cg.VarDecl
					&& !CgUtil.isVoid(variable) && !CgUtil.isConstant(variable)) {
				throw new IllegalStateException("Call to value-returning function '" + refText
						+ "': a value-returning function must be declared 'const' "
						+ "(a non-const value-returning function has no compiled body)");
			}
			throw new IllegalStateException("Call to function '" + refText
					+ "' that has no compiled body — check the function for errors");
		}

		// transform parameters
		List<Expression> parameters = builder.transformExpressions(expression.getParameters());

		// add call
		int lineNumber = getStartLine(expression);
		// The result temp must NOT reuse the function's own name: the callee is
		// emitted as a Verilog `function` in the same module scope (directly for
		// same-entity functions, or via `include` for package functions like
		// MacPack.isEndOfFrame), so a local `reg isEndOfFrame` would shadow it
		// and the call `isEndOfFrame(...)` then fails iverilog elaboration with
		// "Object isEndOfFrame ... is not a function". Suffix the hint to avoid
		// the collision (createLocal still uniquifies against other locals).
		Var target = builder.createLocal(lineNumber, proc.getReturnType(), variable.getName() + "_ret");
		InstCall call = ir.createInstCall(lineNumber, target, proc, parameters);
		builder.add(call);

		// return expr
		return ir.createExprVar(target);
	}

	/**
	 * Joins the segment names of a VarRef expression into a dotted string for
	 * use in error messages. Avoids relying on Variable.getName() (which is
	 * null when the cross-ref is unresolved).
	 */
	private static String describeRef(ExpressionVariable expression) {
		StringBuilder sb = new StringBuilder();
		for (com.neosyn.cg.cg.Named n : expression.getSource().getObjects()) {
			if (sb.length() > 0) sb.append('.');
			String name = n != null ? n.getName() : null;
			sb.append(name != null ? name : "?");
		}
		String described = sb.toString();

		// An UNRESOLVED reference has a null name, so this produced a bare "?" --
		// a message about a reference it could not name, which is close to useless
		// for the one case that reaches it most often. Recover what the user
		// actually wrote from the node model, which still has the token text.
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
