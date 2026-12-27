/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.internal.TransformerUtil.getStartLine;
import static com.neosyn.cg.internal.TransformerUtil.isOne;
import static com.neosyn.cg.internal.TransformerUtil.isZero;
import static java.math.BigInteger.ONE;

import com.google.common.collect.Iterables;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionList;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.ir.util.TypeUtil;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * This class defines an IR builder. The build state is composed of the current entity, procedure,
 * blocks, etc.
 * 
 */
public class IrBuilder extends StructIrBuilder {

	private List<Block> blocks;

	private final Deque<List<Block>> deque;

	private final Set<String> existingSet;

	private Map<Variable, Var> localMap;

	/**
	 * Every IR Var created for one local DECLARATION (`u8 c = word.read();`), in creation order. A
	 * declaration is visited once per transition that contains it; the scheduler copies the code
	 * before a multi-cycle `if` into each branch, so one declaration can give several Vars, while
	 * {@link #localMap} keeps only the last.
	 */
	private final com.google.common.collect.ListMultimap<Variable, Var> declarationCopies =
			com.google.common.collect.ArrayListMultimap.create();

	/**
	 * The procedure being built.
	 */
	private Procedure procedure;

	protected Transformer transformer;

	/**
	 * Creates a builder of the given entity.
	 * 
	 * @param entity
	 *            target IR entity
	 */
	public IrBuilder(IInstantiator instantiator, Entity entity) {
		super(instantiator, entity);

		deque = new ArrayDeque<>();
		localMap = new HashMap<>();

		// Struct state variables are flattened to one entity Var per field: register them for every builder,
		// so `state.field` resolves in the task's actions and in its `const` functions alike.
		importStructFields(instantiator.getStructStateVars(entity));

		// A parse error can leave a member with a NULL name -- a reserved word used as a
		// port name (`out push bool ack;`) or a misplaced `const` is enough, and the two
		// arrive by completely different routes, so this is a whole CLASS of inputs rather
		// than one shape. Those nulls used to reach this case-insensitive TreeSet and NPE
		// inside the comparator, and the resulting
		// "Transform error ... Cannot read field \"value\" because \"s1\" is null"
		// printed ABOVE the real diagnostic, pointing at the IR layer when the actual
		// problem was one token in the source.
		//
		// Skipping the nulls is not papering over it: this set exists only so a generated
		// temporary does not collide with an existing name, and a member that failed to
		// parse HAS no name to collide with. A well-formed program is unaffected, because
		// none of its members can be nameless. The parse error remains, and is now the
		// only thing reported.
		existingSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
		if (entity.getSimpleName() != null) {
			existingSet.add(entity.getSimpleName());
		}
		for (Var var : Iterables.concat(entity.getInputs(), entity.getOutputs(),
				entity.getVariables())) {
			if (var.getName() != null) {
				existingSet.add(var.getName());
			}
		}
	}

	final void add(Block block) {
		blocks.add(block);
	}

	/**
	 * Appends {@code instruction} to the last block of the procedure being built.
	 */
	@Override
	public final void add(Instruction instruction) {
		IrUtil.getLast(blocks).add(instruction);
	}

	final void addAll(Collection<Block> blocks) {
		this.blocks.addAll(blocks);
	}

	/**
	 * Creates a new temporary local variable based on the given hint. The local variable is
	 * guaranteed to have a unique name.
	 * 
	 * @param lineNumber
	 *            line number
	 * @param type
	 *            type
	 * @param hint
	 *            suggestion for a name
	 * @return a new local variable
	 */
	@Override
	public Var createLocal(int lineNumber, Type type, String hint) {
		Var var = ir.createVar(lineNumber, type, getUniqueName(hint), true, 0);
		procedure.getLocals().add(var);
		return var;
	}

	/**
	 * Returns the IR variable that corresponds to the given Cx variable.
	 * 
	 * @param variable
	 *            a Cx variable
	 * @return the IR variable that corresponds to the given variable
	 */
	final Var getMapping(Variable variable) {
		Var var = localMap.get(variable);
		if (var == null) {
			var = instantiator.getMapping(entity, variable);
		}
		return var;
	}

	@Override
	public final Procedure getProcedure() {
		return procedure;
	}

	/**
	 * Returns the IR procedure that corresponds to the given Cx function.
	 * 
	 * @param function
	 *            a Cx function
	 * @return the IR procedure that corresponds to the given function
	 */
	final Procedure getProcedure(Variable function) {
		return instantiator.getMapping(entity, function);
	}

	@Override
	protected String getUniqueName(String hint) {
		// The LOOKUP half of the null-name defect guarded in the constructor. A parse error
		// can leave a LOCAL with no name -- `int<32> in = x.read();`, where `in` is a
		// reserved word, is enough -- and a null hint reached `existingSet.contains(null)`,
		// which NPEs inside the same case-insensitive comparator. Guarding only the ADD side
		// left this reachable, with the identical symptom: a "Transform error ... Cannot read
		// field \"value\"" printed ABOVE the real parse error and naming the wrong layer.
		//
		// A nameless local cannot collide with anything, so any non-null base will do; the
		// design is already failing to compile and the generated name is never emitted. What
		// matters is that the parse error stays the only thing reported.
		String base = hint == null ? "unnamed" : hint;
		String name = base;
		int i = 0;
		while (existingSet.contains(name) || procedure.getLocal(name) != null) {
			name = base + "_" + i;
			i++;
		}

		return name;
	}

	/**
	 * Creates a new target scalar variable, and loads the given source into it. Do not perform bit
	 * selection though.
	 * 
	 * @param lineNumber
	 *            line number
	 * @param source
	 *            source variable
	 * @param indexes
	 *            indexes
	 * @return the new target scalar variable
	 */
	@Override
	final Var loadVariable(int lineNumber, Var source, List<CgExpression> indexes) {
		Type type = source.getType();
		int dimensions = Typer.getNumDimensions(type);

		// creates local target variable (will be cleaned up later if necessary)
		Type varType;
		if (type.isArray()) {
			varType = ((TypeArray) type).getElementType();
		} else {
			varType = type;
		}
		Var target = createLocal(lineNumber, varType, source.getName());

		// loads (but do not perform bit selection)
		List<CgExpression> subIndexes = indexes.subList(0, dimensions);
		List<Expression> expressions = transformIndexes(type, subIndexes);

		InstLoad load = ir.createInstLoad(lineNumber, target, source, expressions);
		add(load);

		return target;
	}

	/**
	 * Restores the value of blocks that was previously saved.
	 */
	public final void restoreBlocks() {
		blocks = deque.pollFirst();
	}

	/**
	 * Saves the current value of 'blocks'.
	 */
	public final void saveBlocks() {
		if (blocks != null) {
			deque.addFirst(blocks);
		}
	}

	final void setBlocks(List<Block> blocks) {
		this.blocks = blocks;
	}

	/**
	 * Starts building {@code procedure}: new instructions go into its blocks. A null procedure stops building.
	 */
	public final void setProcedure(Procedure procedure) {
		this.procedure = procedure;
		if (procedure == null) {
			this.blocks = null;
		} else {
			this.blocks = procedure.getBlocks();
		}
	}

	/**
	 * Sets the current procedure of this builder from the given function.
	 * 
	 * @param function
	 *            the function whose procedure is built
	 */
	final void setProcedure(Variable function) {
		procedure = instantiator.getMapping(entity, function);
		blocks = procedure.getBlocks();
	}

	/** Sets the transformer that turns Cx expressions into IR. */
	public void setTransformer(Transformer transformer) {
		this.transformer = transformer;
	}

	/**
	 * Stores {@code value} into bits {@code high..low} of target, as
	 * target = (local & ~mask) | ((value & lowMask) &lt;&lt; low). A value wider than the range is
	 * truncated to it (Verilog habit).
	 */
	public final void storeSlice(int lineNumber, Var target, List<CgExpression> indexes,
			CgExpression value, int high, int low) {
		if (low < 0 || high < low) {
			throw new IllegalStateException("bit-slice is written [high:low] with 0 <= low <= high; got ["
					+ high + ":" + low + "]");
		}
		Type type = target.getType();
		if (type instanceof TypeArray) {
			type = ((TypeArray) type).getElementType();
		}
		if (!(type instanceof TypeInt)) {
			throw new IllegalStateException("bit-slice assignment needs an integer target");
		}
		int size = ((TypeInt) type).getSize();
		if (high >= size) {
			throw new IllegalStateException("bit-slice [" + high + ":" + low
					+ "] is outside the " + size + "-bit target");
		}
		Expression expr = transformExpr(value, type);
		List<CgExpression> idx = indexes == null ? Collections.<CgExpression>emptyList() : indexes;
		Var local = loadVariable(lineNumber, target, idx);
		int dimensions = Typer.getNumDimensions(target.getType());
		List<Expression> expressions = transformIndexes(target.getType(), idx.subList(0, dimensions));

		BigInteger lowMask = ONE.shiftLeft(high - low + 1).subtract(ONE);
		BigInteger fullMask = ONE.shiftLeft(size).subtract(ONE);
		BigInteger keep = fullMask.xor(lowMask.shiftLeft(low));
		Expression kept = ir.createExprBinary(ir.createExprVar(local), OpBinary.BITAND,
				ir.createExprInt(keep));
		Expression ins = ir.createExprBinary(expr, OpBinary.BITAND, ir.createExprInt(lowMask));
		if (low != 0) {
			ins = ir.createExprBinary(ins, OpBinary.SHIFT_LEFT, ir.createExprInt(low));
		}
		add(ir.createInstStore(lineNumber, target, expressions,
				ir.createExprBinary(kept, OpBinary.BITOR, ins)));
	}

	/**
	 * Stores {@code value} into {@code target}, a whole variable, an array element or a bit of one,
	 * according to {@code indexes}.
	 */
	public final void storeExpr(int lineNumber, Var target, List<CgExpression> indexes,
			CgExpression value) {
		Type type = target.getType();
		boolean hasIndexes = indexes != null && !indexes.isEmpty();
		int dimensions = Typer.getNumDimensions(type);
		boolean storeBit = hasIndexes && dimensions < indexes.size();

		// transform expression (with implicit cast to boolean)
		if (storeBit) {
			type = ir.createTypeBool();
		} else if (hasIndexes) {
			type = ((TypeArray) type).getElementType();
		}
		Expression expr = transformExpr(value, type);

		// bit store
		if (storeBit) {
			// loads variable (but do not perform bit selection)
			Var local = loadVariable(lineNumber, target, indexes);

			// select indexes (but not bit selection)
			List<CgExpression> subIndexes = indexes.subList(0, dimensions);
			List<Expression> expressions = transformIndexes(target.getType(), subIndexes);

			// select bit index
			CgExpression exprIndex = indexes.get(indexes.size() - 1);
			int index = instantiator.evaluateInt(entity, exprIndex);

			// store the bit
			BitStoreEmitter.storeBit(this, lineNumber, target, expressions, local, index, expr);
			return;
		}

		// transform indexes
		List<Expression> expressions = hasIndexes ? transformIndexes(target.getType(), indexes)
				: Collections.<Expression>emptyList();

		// "normal" store
		InstStore store = ir.createInstStore(lineNumber, target, expressions, expr);
		add(store);
	}

	/**
	 * Stores an array-literal initializer (<code>a = {e0, e1, ...}</code>) as one
	 * indexed store per element, recursing into nested <code>{...}</code> for
	 * multi-dimensional arrays. Used for local array variables (task-level state
	 * vars take their initial value via the instantiator instead).
	 */
	public final void storeArrayLiteral(int lineNumber, Var target, ExpressionList list) {
		storeArrayLiteralRec(lineNumber, target, list, new ArrayList<Expression>());
	}

	private void storeArrayLiteralRec(int lineNumber, Var target, ExpressionList list,
			List<Expression> prefix) {
		List<CgExpression> elements = list.getValues();
		for (int i = 0; i < elements.size(); i++) {
			CgExpression element = elements.get(i);
			List<Expression> indexes = new ArrayList<>(prefix);
			indexes.add(ir.createExprInt(i));
			if (element instanceof ExpressionList) {
				storeArrayLiteralRec(lineNumber, target, (ExpressionList) element, indexes);
			} else {
				Type elementType = target.getType();
				for (int d = 0; d < indexes.size() && elementType instanceof TypeArray; d++) {
					elementType = ((TypeArray) elementType).getElementType();
				}
				Expression value = transformExpr(element, elementType);
				add(ir.createInstStore(lineNumber, target, indexes, value));
			}
		}
	}

	/**
	 * Transforms the given expression, and cast to boolean if <code>target</code> is a boolean
	 * type.
	 * 
	 * @param expression
	 *            an AST expression
	 * @param target
	 *            target type
	 * @return an IR expression
	 */
	protected Expression transformExpr(CgExpression expression, Type target) {
		Expression expr = transformer.transformExpr(expression);
		if (target.isBool()) {
			Type type = TypeUtil.getType(expr);
			if (isOne(expr)) {
				return ir.createExprBool(true);
			} else if (isZero(expr)) {
				return ir.createExprBool(false);
			} else if (type == null || !type.isBool()) {
				// A null type means the source expression had no reconciled type
				// (e.g. a `bool == int` comparison the validator flags as an undefined
				// operator). Treat it like any other non-bool value being stored to a
				// bool target — coerce with `!= 0` — instead of NPEing on isBool().
				return ir.createExprBinary(expr, OpBinary.NE, ir.createExprInt(0));
			}
		}

		return expr;
	}

	/**
	 * Transforms the given AST expressions to a list of IR expressions. In the process nodes may be
	 * created and added to the current {@link #procedure}, since many expressions are expressed
	 * with IR statements.
	 * 
	 * @param expressions
	 *            a list of AST expressions
	 * @return a list of IR expressions
	 */
	final List<Expression> transformExpressions(List<CgExpression> expressions) {
		int length = expressions.size();
		List<Expression> irExpressions = new ArrayList<Expression>(length);
		for (CgExpression expression : expressions) {
			irExpressions.add(transformer.transformExpr(expression));
		}

		return irExpressions;
	}

	/**
	 * Transforms the given AST expressions to a list of IR expressions and convert them to
	 * unsigned.
	 * 
	 * @param expressions
	 *            a list of AST expressions
	 * @return a list of IR expressions
	 */
	private List<Expression> transformIndexes(Type type, List<CgExpression> expressions) {
		List<Expression> irExpressions = transformExpressions(expressions);
		List<Expression> casted = new ArrayList<>(irExpressions.size());

		// cast indexes (only if type is an array => there are indexes to cast)
		if (type.isArray()) {
			Iterator<Integer> itD = ((TypeArray) type).getDimensions().iterator();

			// cast indexes
			for (Expression index : irExpressions) {
				int size = itD.next();
				int amount = TypeUtil.getSize(size - 1);
				casted.add(ir.castToUnsigned(amount, index));
			}
		}
		return casted;
	}

	/**
	 * Transforms the given Cx local variable/parameter to a new IR Var.
	 *
	 * @param variable
	 *            a variable
	 * @return an IR Var
	 */
	public Var transformLocal(Variable variable) {
		int lineNumber = getStartLine(variable);
		Type type = instantiator.computeType(entity, variable);
		String name = getUniqueName(variable.getName());
		boolean assignable = !CgUtil.isConstant(variable);

		// create local variable with the given name
		Var var = ir.createVar(lineNumber, type, name, assignable);
		localMap.put(variable, var);
		return var;
	}

	/** Records that {@code var} was created for the local declaration {@code variable}. */
	public final void noteDeclaration(Variable variable, Var var) {
		declarationCopies.put(variable, var);
	}

	/** The IR Vars created for each local declaration, for {@code VariablePromoter}. */
	public final Collection<List<Var>> getDeclarationCopies() {
		List<List<Var>> groups = new ArrayList<>();
		for (Variable variable : declarationCopies.keySet()) {
			groups.add(declarationCopies.get(variable));
		}
		return groups;
	}
}
