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
import static com.neosyn.cg.internal.TransformerUtil.getStartLine;
import static com.neosyn.models.ir.OpBinary.DIV;
import static com.neosyn.models.ir.OpBinary.MOD;
import static com.neosyn.models.ir.OpBinary.SHIFT_LEFT;
import static com.neosyn.models.ir.OpBinary.SHIFT_RIGHT;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Block;
import com.neosyn.cg.cg.Branch;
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
import com.neosyn.cg.internal.instantiation.ArrayFileLoader;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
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
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;

/**
 * This class transforms Cx statement into IR blocks and instructions.
 * 
 * @see IrBuilder
 */
public class FunctionTransformer extends CgSwitch<EObject> implements Transformer {

	protected static final IrFactory ir = IrFactory.eINSTANCE;

	protected final IrBuilder builder;

	private final ConstantDivisionLowering divisions;

	private final ConstantLoopUnroller unroller;

	private final VariableReferenceLowering references;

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
		this.divisions = new ConstantDivisionLowering(builder);
		this.unroller = new ConstantLoopUnroller(builder, this::doSwitch);
		this.references = new VariableReferenceLowering(builder);
		builder.setTransformer(this);
	}

	@Override
	public EObject caseBlock(Block block) {
		for (var statement : block.getStmts()) {
			doSwitch(statement);
		}

		return null;
	}

	@Override
	public Expression caseExpressionBinary(ExpressionBinary expression) {
		OpBinary op = OpBinary.getOperator(expression.getOperator());
		Expression e1 = transformExpr(expression.getLeft());

		boolean needsConstantRightOperand = op == DIV || op == MOD || op == SHIFT_LEFT || op == SHIFT_RIGHT;
		if (!needsConstantRightOperand) {
			Expression e2 = transformExpr(expression.getRight());
			Expression widened1 = widenLiteral(op, expression.getLeft(), e1, e2);
			Expression widened2 = widenLiteral(op, expression.getRight(), e2, e1);
			return ir.createExprBinary(widened1, op, widened2);
		}

		BigInteger n = constantRightOperand(op, expression);
		if (op == DIV || op == MOD) {
			return divisions.lower(op, e1, n, expression);
		}
		return ir.createExprBinary(e1, op, ir.createExprInt(n));
	}

	/**
	 * The constant right operand of {@code /}, {@code %}, {@code <<} or {@code >>}: they have no run-time
	 * datapath, so a variable one is an error. A {@code /} or {@code %} by a constant that is not a power of
	 * two is lowered to a reciprocal multiply; a variable divisor must go through the std.math.Divide
	 * built-in.
	 */
	private BigInteger constantRightOperand(OpBinary op, ExpressionBinary expression) {
		Object value = builder.instantiator.evaluate(builder.entity, expression.getRight());
		if (!(value instanceof BigInteger constant)) {
			String hint = op == DIV || op == MOD ? " (use the std.math.Divide built-in for a variable divisor)"
					: " (no variable shifter is generated)";
			throw new IllegalArgumentException("the right operand of '" + expression.getOperator()
					+ "' must be a compile-time constant" + hint);
		}
		return constant;
	}

	/**
	 * Applies the C rule to a constant written as a {@code ~} of literals ({@code ~030},
	 * {@code ~(0x10 | 0x08)}), or as a negative literal under a bitwise operator ({@code -2}),
	 * next to a WIDER integer operand: it takes that operand's type (the shapes are in
	 * {@link Typer#takesWiderOperandsType}). A literal is typed by its value: 030 is a u5 and -2 an i2, so
	 * with {@code u8 x}, {@code (x & ~030) == 0006} would type the `&` as a u5 (an AND takes the narrower
	 * width) and match x = 0xFE, and {@code x + ~030} would flip the bits up to the SUM's width. The
	 * constant is built as {@code (T) c}, T the other operand's
	 * type: the cast the reader would have written, which every back end evaluates as C does and which the IR
	 * keeps (a computed type on the literal would not survive the IR file). Anything else is left alone: a
	 * narrower or equal other operand, a named constant, a `~` of a variable (the type checker warns about the
	 * narrower one). The front end types it the same way ({@code Typer.widenLiteral}).
	 */
	private static Expression widenLiteral(OpBinary op, CgExpression source, Expression constant, Expression other) {
		if (!Typer.takesWiderOperandsType(op, source)) {
			return constant;
		}

		Type otherType = TypeUtil.getType(other);
		Type type = TypeUtil.getType(constant);
		boolean widerOther = otherType instanceof TypeInt wide && type instanceof TypeInt narrow
				&& wide.getSize() > narrow.getSize();
		if (!widerOther) {
			return constant;
		}
		return ir.cast(IrUtil.copy(otherType), type, constant);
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

		BlockIf block = ir.createBlockIf();
		block.setJoinBlock(ir.createBlockBasic());
		int lineNumber = getStartLine(expression);
		block.setLineNumber(lineNumber);

		// The block is added after the condition is transformed, so the condition's own instructions come
		// before it.
		Expression condition = transformExpr(expression.getCondition());
		block.setCondition(condition);
		builder.add(block);

		// Both arms store into one temporary, which is the value of the whole expression.
		Type type = builder.instantiator.computeType(builder.entity, expression);
		Var target = builder.createLocal(lineNumber, type, "tmp_if");

		builder.setBlocks(block.getThenBlocks());
		builder.storeExpr(lineNumber, target, null, expression.getThen());

		builder.setBlocks(block.getElseBlocks());
		builder.storeExpr(lineNumber, target, null, expression.getElse());
		builder.restoreBlocks();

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
		if (op == OpUnary.MINUS && subExpr instanceof ExpressionInteger literal) {
			// Replace ExprUnary(-, n) by ExprInt(-n).
			return ir.createExprInt(literal.getValue().negate());
		}
		return ir.createExprUnary(op, transformExpr(subExpr));
	}

	@Override
	public Expression caseExpressionVariable(ExpressionVariable expression) {
		return references.lower(expression);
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
			// An expression statement: no target, only the value's side effects.
			transformExpr(assign.getValue());
			return null;
		}

		if (copiesWholeStruct(assign)) {
			return null;
		}

		// A struct field `p.lo` has no direct mapping: it goes through the struct-field map first.
		Variable variable = assign.getTarget().getSource().getVariable();
		Var target = builder.getMapping(variable);
		if (target == null) {
			target = builder.getStructFieldVar(assign.getTarget().getSource());
		}
		if (target == null && !assign.getTarget().getMembers().isEmpty()) {
			// `ps[i].lo = ...` stores into the flattened leaf array; the target's index selects the element.
			target = builder.getStructMemberVar(assign.getTarget());
		}

		int lineNumber = getStartLine(assign);
		CgExpression value = AstUtil.getAssignValue(assign);
		if (assign.getTarget().getSliceHigh() != null) {
			// `w[hi:lo] = v` is a read-modify-write of bits hi..lo only.
			int high = builder.instantiator.evaluateInt(builder.entity, assign.getTarget().getSliceHigh());
			int low = builder.instantiator.evaluateInt(builder.entity, assign.getTarget().getSliceLow());
			builder.storeSlice(lineNumber, target, assign.getTarget().getIndexes(), value, high, low);
			return null;
		}
		builder.storeExpr(lineNumber, target, assign.getTarget().getIndexes(), value);
		return null;
	}

	/**
	 * A whole-struct assignment {@code p2 = p;} becomes a field-wise copy, or a field-wise load when the
	 * source is a struct port ({@code q = port.read();}). Only a one-segment struct target with no indexes
	 * qualifies; {@code p.lo = ...} (two segments) goes through the scalar field store. Returns true when it
	 * emitted the copy.
	 */
	private boolean copiesWholeStruct(StatementAssign assign) {
		Variable targetStructVar = IrBuilder.asWholeStructVar(assign.getTarget().getSource());
		boolean noIndexes = assign.getTarget().getIndexes() == null || assign.getTarget().getIndexes().isEmpty();
		if (targetStructVar == null || !noIndexes || !"=".equals(assign.getOp())) {
			return false;
		}

		Struct struct = IrBuilder.asStructType(targetStructVar);
		if (assign.getValue() instanceof ExpressionVariable source) {
			Map<String, Port> portFields = builder.getStructPortFields(source.getSource());
			if (portFields != null) {
				builder.loadStructFromPort(getStartLine(assign), targetStructVar, portFields, struct);
				return true;
			}
		}

		Variable srcStruct = IrBuilder.asWholeStructValue(assign.getValue());
		return srcStruct != null && builder.copyStruct(getStartLine(assign), targetStructVar, srcStruct, struct);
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
		// The scheduler decomposes a loop with break or continue into FSM states (break goes to the loop exit,
		// continue to the loop header) BEFORE this transform runs, so a break never survives to here. If one
		// does, the loop was not FSM-lowered: an internal scheduler bug. Fail loudly rather than build a loop
		// that exits at the wrong place.
		throw unlowered("break");
	}

	@Override
	public EObject caseStatementContinue(StatementContinue stmt) {
		throw unlowered("continue");
	}

	private static IllegalArgumentException unlowered(String keyword) {
		String message = "internal: '" + keyword + "' reached IR generation un-lowered"
				+ " (the enclosing loop was not FSM-lowered by the scheduler)";
		return new IllegalArgumentException(message);
	}

	@Override
	public EObject caseStatementLoop(StatementLoop stmtFor) {
		hookBefore(stmtFor);

		// A `for` with a constant trip count is unrolled into straight-line code so it lowers to
		// synthesizable Verilog. Anything not provably constant (a data-dependent bound or step, a `while`,
		// an oversized trip count) is emitted as a while block below.
		if (unroller.tryUnroll(stmtFor)) {
			return null;
		}

		doSwitch(stmtFor.getInit());

		builder.saveBlocks();

		// Collects the instructions created while the condition is transformed. (The IR block is spelled
		// out: `Block` is the C⏚ statement block here.)
		List<com.neosyn.models.ir.Block> initNodes = new ArrayList<>();
		builder.setBlocks(initNodes);

		BlockWhile nodeWhile = ir.createBlockWhile();
		nodeWhile.setJoinBlock(ir.createBlockBasic());
		int lineNumber = getStartLine(stmtFor);
		nodeWhile.setLineNumber(lineNumber);

		Expression condition = transformExpr(stmtFor.getCondition());
		nodeWhile.setCondition(condition);

		builder.setBlocks(nodeWhile.getBlocks());
		doSwitch(stmtFor.getBody());
		doSwitch(stmtFor.getAfter());

		// The condition's instructions also run at the end of every iteration.
		nodeWhile.getBlocks().addAll(IrUtil.copy(initNodes));

		builder.restoreBlocks();

		builder.addAll(initNodes);
		builder.add(nodeWhile);

		return null;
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
			return transformFunction(variable);
		}

		hookBefore(variable);

		Struct struct = IrBuilder.asStructType(variable);
		if (struct != null) {
			transformStructLocal(variable, struct);
			return null;
		}

		// Create the local variable and add it to this procedure.
		Var var = builder.transformLocal(variable);
		builder.getProcedure().getLocals().add(var);
		builder.noteDeclaration(variable, var);

		// Assign the initial value, if any.
		CgExpression value = (CgExpression) variable.getValue();
		if (value instanceof ExpressionFile file) {
			storeFileContents(var, file);
		} else if (value instanceof ExpressionList list) {
			// An array literal `int<32> a[4] = {10, 20, 30, 40};` is one indexed store per element.
			builder.storeArrayLiteral(var.getLineNumber(), var, list);
		} else if (value != null) {
			builder.storeExpr(var.getLineNumber(), var, null, value);
		}
		return null;
	}

	/** A function becomes a procedure: its parameters, then its body. */
	private EObject transformFunction(Variable function) {
		builder.setProcedure(function);
		Procedure procedure = builder.getProcedure();

		// Clear the parameters and blocks of an earlier transformation, so a re-transformation does not
		// duplicate them.
		procedure.getParameters().clear();
		procedure.getBlocks().clear();

		for (Variable parameter : function.getParameters()) {
			procedure.getParameters().add(builder.transformLocal(parameter));
		}
		doSwitch(function.getBody());
		return procedure;
	}

	/**
	 * A struct-typed local is flattened to one scalar IR variable per field ({@code p$lo}, {@code p$hi}). A
	 * whole-struct initializer is a field-wise load from a struct port ({@code Pair q = port.read();}, checked
	 * first because it handles cross-task multi-segment port references) or a field-wise copy
	 * ({@code Pair q = other;}).
	 */
	private void transformStructLocal(Variable variable, Struct struct) {
		builder.transformStructLocal(variable, struct);

		CgExpression value = (CgExpression) variable.getValue();
		if (value instanceof ExpressionVariable source) {
			Map<String, Port> portFields = builder.getStructPortFields(source.getSource());
			if (portFields != null) {
				builder.loadStructFromPort(getStartLine(variable), variable, portFields, struct);
				return;
			}
		}

		Variable srcStruct = IrBuilder.asWholeStructValue(value);
		if (srcStruct != null) {
			builder.copyStruct(getStartLine(variable), variable, srcStruct, struct);
		}
	}

	/** A local array filled from a file stores the same elements as the equivalent literals would. */
	private void storeFileContents(Var var, ExpressionFile file) {
		ArrayFileLoader.Result loaded = ArrayFileLoader.load(file, var.getType());
		if (loaded.isError()) {
			return;
		}

		ExpressionList list = CgFactory.eINSTANCE.createExpressionList();
		for (BigInteger element : loaded.values) {
			ExpressionInteger literal = CgFactory.eINSTANCE.createExpressionInteger();
			literal.setValue(element);
			list.getValues().add(literal);
		}
		builder.storeArrayLiteral(var.getLineNumber(), var, list);
	}

	@Override
	public EObject doSwitch(EObject object) {
		if (object == null) {
			return null;
		}
		return doSwitch(object.eClass(), object);
	}

	/**
	 * Hook called at the beginning of a statement/variable.
	 */
	protected void hookBefore(EObject object) {
		// only used by ActionTransformer
	}

	@Override
	public final Expression transformExpr(CgExpression expression) {
		return (Expression) doSwitch(expression);
	}

}
