/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.CgConstants.NAME_SIZEOF;
import static com.neosyn.cg.validation.IssueCodes.ERR_CANNOT_ASSIGN_CONST;
import static com.neosyn.cg.validation.IssueCodes.ERR_LENGTH_NOT_ARRAY;
import static com.neosyn.cg.validation.IssueCodes.ERR_RANGE_TARGET_COMPOUND;
import static com.neosyn.cg.validation.IssueCodes.ERR_TYPE_MISMATCH;
import static com.neosyn.models.util.SwitchUtil.DONE;
import static com.neosyn.models.util.SwitchUtil.visit;
import static org.eclipse.xtext.EcoreUtil2.getContainerOfType;
import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import com.neosyn.cg.CgConstants;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionFile;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementIdle;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementPrint;
import com.neosyn.cg.cg.StatementReturn;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.AstUtil;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.util.TypePrinter;
import com.neosyn.models.util.Void;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * This class defines the type checker for Cx with package-access methods that are only accessed by
 * the Cx java validator class.
 * 
 */
public class TypeChecker extends Checker {

	private final TypeContext context;

	private final IInstantiator instantiator;

	private final ValueRanges ranges;

	private final WrapWarnings wrapWarnings;

	private final CompareWarnings compareWarnings;

	private final NarrowingChecker narrowing;

	private final IndexChecker indexChecker;

	private final InitialValueChecker initialValues;

	private final ConstantOperandChecker constantOperands;

	private final OperatorChecker operators;

	private final CallChecker callChecker;

	/** Creates a checker that reports to {@code acceptor} and types everything in {@code entity}. */
	public TypeChecker(ValidationMessageAcceptor acceptor, IInstantiator instantiator, Entity entity) {
		super(acceptor);
		this.instantiator = instantiator;
		this.context = new TypeContext(instantiator, entity);
		this.ranges = new ValueRanges(context);
		this.wrapWarnings = new WrapWarnings(acceptor, context, ranges, new AccumulationBounds(context, ranges));
		this.compareWarnings = new CompareWarnings(acceptor, context);
		this.narrowing = new NarrowingChecker(acceptor, context);
		this.indexChecker = new IndexChecker(acceptor, context, new LoopCounterRanges(context));
		this.initialValues = new InitialValueChecker(acceptor, context);
		this.constantOperands = new ConstantOperandChecker(acceptor, context);
		this.operators = new OperatorChecker(acceptor, context, ranges);
		this.callChecker = new CallChecker(acceptor, context, narrowing);
	}

	@Override
	public Void caseBranch(Branch stmt) {
		Type typeExpr = context.typeOf(stmt.getCondition());
		checkAssign(IrFactory.eINSTANCE.createTypeBool(), typeExpr, stmt,
				Literals.BRANCH__CONDITION, INSIGNIFICANT_INDEX);

		return visit(this, stmt.getCondition(), stmt.getBody());
	}

	@Override
	public Void caseExpressionBinary(ExpressionBinary expression) {
		CgExpression e1 = expression.getLeft();
		CgExpression e2 = expression.getRight();
		if (e1 == null || e2 == null) {
			return DONE;
		}

		// An error inside an operand is reported before any error on the operator itself.
		doSwitch(e1);
		doSwitch(e2);

		// A variable divisor or shift amount has no run-time datapath (a variable divisor must use the
		// std.math.Divide built-in); a constant one is lowered later to a shift, a mask or a multiply.
		checkExprBinaryHasConstantRightOperand(expression);

		Type t1 = context.typeOf(e1);
		Type t2 = context.typeOf(e2);
		if (t1 == null || t2 == null) {
			return DONE;
		}

		// Hints about hardware cost and about `~` of a narrower operand; they never block the build.
		OpBinary op = OpBinary.getOperator(expression.getOperator());
		wrapWarnings.checkWideMultiply(op, e1, e2, t1, t2, expression);
		wrapWarnings.warnIfNotOfNarrower(op, e1, t1, t2, expression);
		wrapWarnings.warnIfNotOfNarrower(op, e2, t2, t1, expression);
		compareWarnings.warnIfAlwaysSame(op, expression);

		operators.checkBinary(op, expression, t1, t2);
		return DONE;
	}

	@Override
	public Void caseExpressionCast(ExpressionCast cast) {
		CgExpression expression = cast.getExpression();
		Type source = context.typeOf(expression);
		Type target = context.typeOf(cast.getType());
		operators.checkCast(cast, source, target);

		// Hints about the value the cast changes the meaning of.
		wrapWarnings.warnIfUnsignedSubWraps(target, expression, cast, null, INSIGNIFICANT_INDEX);
		wrapWarnings.warnIfUnsignedWidenedToSigned(source, target, expression, cast);

		return visit(this, expression);
	}

	@Override
	public Void caseExpressionIf(ExpressionIf expr) {
		// A null type means the condition itself does not type (`x == 1` on a bool): visiting it below reports
		// that, whereas printing a null type threw and aborted the WHOLE type check of the entity.
		Type typeExpr = context.typeOf(expr.getCondition());
		if (typeExpr != null && !(typeExpr instanceof TypeBool)) {
			error("Type mismatch: cannot convert from " + new TypePrinter().toString(typeExpr) + " to bool"
					+ Checker.boolIntHint(typeExpr, IrFactory.eINSTANCE.createTypeBool()), expr,
					Literals.EXPRESSION_IF__CONDITION, ERR_TYPE_MISMATCH);
		}

		// All three operands are visited: nothing inside `c ? a : b` was checked otherwise, and
		// `v[3] ? 1 : 0` on a bool crashed the HDL emitter.
		doSwitch(expr.getCondition());
		doSwitch(expr.getThen());
		doSwitch(expr.getElse());
		return DONE;
	}

	@Override
	public Void caseExpressionUnary(ExpressionUnary expression) {
		CgExpression subExpr = expression.getExpression();
		if (subExpr == null) {
			return DONE;
		}

		// check sub expressions
		doSwitch(subExpr);

		if (NAME_SIZEOF.equals(expression.getOperator())) {
			constantOperands.checkSizeof(expression, subExpr);
		}

		Type typeSubExpr = context.typeOf(subExpr);
		if (typeSubExpr == null) {
			return DONE;
		}

		if (NAME_SIZEOF.equals(expression.getOperator())) {
			// no need to get type of sizeof expression
			return DONE;
		}

		operators.checkUnary(expression, typeSubExpr);
		return DONE;
	}

	@Override
	public Void caseExpressionVariable(ExpressionVariable expression) {
		doSwitch(expression.getSource());

		// The index expressions are expressions too: bool arithmetic inside `buf[1 - rowp]` must be reported.
		for (CgExpression index : expression.getIndexes()) {
			doSwitch(index);
		}

		Variable variable = expression.getSource().getVariable();
		if (CgUtil.isFunction(variable)) {
			callChecker.checkArguments(variable, expression);
		} else {
			checkVariableReference(variable, expression);
		}
		return DONE;
	}

	/** Checks a read of a variable that is not a function call: its arguments, indexes, slice and length. */
	private void checkVariableReference(Variable variable, ExpressionVariable expression) {
		if (!expression.getParameters().isEmpty()) {
			error("Type mismatch: '" + variable.getName() + "' is not a function and is given arguments",
					expression, null, ERR_TYPE_MISMATCH);
		}

		// The indexes of a read are checked like those of a write. An ARRAY port's index selects the port, not
		// a bit: ExpressionValidator.checkArrayPortIndex (editor) and the lowering (CLI) check that one, and
		// reading it as a bit select would give the wrong wording.
		boolean indexesSelectBits = !expression.getIndexes().isEmpty()
				&& instantiator.getArrayPortElements(context.entity(), expression.getSource()) == null;
		if (indexesSelectBits) {
			checkBitSelect(expression);
		}

		// A slice of a bool has no bits to take.
		if (expression.getSliceHigh() != null && expression.getSliceLow() != null) {
			indexChecker.checkSliceBounds(expression);
		}

		if (CgConstants.PROP_LENGTH.equals(expression.getPropertyName())) {
			checkLengthProperty(expression);
		}
	}

	/** `.length` only exists on an array. */
	private void checkLengthProperty(ExpressionVariable expression) {
		Type type = context.typeOf(expression);
		if (type == null) {
			Type typeSource = context.typeOf(expression.getSource());
			error("The length property is undefined for the argument type "
					+ new TypePrinter().toString(typeSource), expression, null,
					INSIGNIFICANT_INDEX, ERR_LENGTH_NOT_ARRAY);
		}
	}

	@Override
	public Void caseInst(Inst inst) {
		final Task task = inst.getTask();
		if (task != null) {
			Instance instance = instantiator.getMapping(context.entity(), inst);
			Entity oldEntity = context.enter(instance.getEntity());
			doSwitch(task);
			context.enter(oldEntity);
		}
		return DONE;
	}

	@Override
	public Void caseStatementAssign(StatementAssign stmt) {
		// Whatever is read or computed by the assignment is checked before the assignment itself.
		if (stmt.getValue() == null) {
			// increment or decrement: the variable must have been initialized before
			doSwitch(stmt.getTarget());
		} else {
			doSwitch(stmt.getValue());
			for (CgExpression index : stmt.getTarget().getIndexes()) {
				doSwitch(index);
			}
		}

		ExpressionVariable target = stmt.getTarget();
		VarRef ref = target.getSource();
		Variable variable = ref.getVariable();

		// A function parameter is not constant here: CgUtil.isConstant counts it as one for folding, but
		// assigning it is a local copy that works in the simulator, Verilog and VHDL. Generic entity
		// parameters stay constant.
		boolean functionParameter = variable.eContainingFeature() == Literals.VARIABLE__PARAMETERS;
		if (CgUtil.isConstant(variable) && !functionParameter && stmt.getOp() != null) {
			error("The constant '" + variable.getName() + "' cannot be assigned.", stmt,
					Literals.STATEMENT_ASSIGN__TARGET, ERR_CANNOT_ASSIGN_CONST);
			return DONE;
		}

		if (target.getSliceHigh() != null) {
			checkRangeTarget(stmt, target);
			return DONE;
		}

		Type targetType = context.typeOf(ref);
		if (targetType == null) {
			return DONE;
		}
		indexChecker.checkArrayAccess(stmt, targetType, target.getIndexes());

		Type assignedType = typeAssignedTo(targetType, target);
		if (assignedType == null) {
			// Too few or too many indexes: already reported above. A null result (not DONE) lets the
			// switch try the supertype's case as well, as it always did here.
			return null;
		}

		checkAssignedValue(stmt, assignedType);
		return DONE;
	}

	/** A bit-range target is a read-modify-write of the constant range, so only plain `=` is lowered. */
	private void checkRangeTarget(StatementAssign stmt, ExpressionVariable target) {
		if (stmt.getValue() == null || !"=".equals(stmt.getOp()) || !target.getMembers().isEmpty()) {
			error("A bit-range target supports only plain '=' (not '+=', '++', or a member): "
					+ "write 'w[7:4] = w[7:4] + 1;' instead.", stmt,
					Literals.STATEMENT_ASSIGN__TARGET, ERR_RANGE_TARGET_COMPOUND);
			return;
		}

		int width = indexChecker.checkSliceBounds(target);
		if (width > 0) {
			// The same rule as a plain assignment: a wider value needs a cast.
			narrowing.checkNarrowing(IrFactory.eINSTANCE.createTypeInt(width, false), stmt.getValue(), stmt,
					Literals.STATEMENT_ASSIGN__VALUE, INSIGNIFICANT_INDEX);
		}
	}

	/**
	 * The type one assignment stores: a bit when the target has one index more than the array has
	 * dimensions, the element when it has as many, null for any other count.
	 */
	private Type typeAssignedTo(Type targetType, ExpressionVariable target) {
		int dimensions = Typer.getNumDimensions(targetType);
		int indexCount = target.getIndexes().size();
		if (indexCount == dimensions + 1) {
			return IrFactory.eINSTANCE.createTypeBool();
		}
		if (indexCount != dimensions) {
			return null;
		}
		return targetType.isArray() ? ((TypeArray) targetType).getElementType() : targetType;
	}

	/**
	 * Checks the value fits the target. A LOCAL variable of a declared width tolerates integer narrowing
	 * through arithmetic (truncation to that width is the intent); interface boundaries (write, return,
	 * connect) keep the strict check.
	 */
	private void checkAssignedValue(StatementAssign stmt, Type assignedType) {
		CgExpression value = AstUtil.getAssignValue(stmt);
		boolean narrowed = narrowing.checkNarrowing(assignedType, value, stmt, Literals.STATEMENT_ASSIGN__VALUE,
				INSIGNIFICANT_INDEX);
		if (!narrowed) {
			checkAssignImplicitBool(assignedType, narrowing.storageType(value), stmt,
					Literals.STATEMENT_ASSIGN__VALUE, INSIGNIFICANT_INDEX);
		}
		wrapWarnings.warnIfSumWraps(assignedType, value, stmt, Literals.STATEMENT_ASSIGN__VALUE,
				INSIGNIFICANT_INDEX);
		wrapWarnings.warnIfUnsignedSubWraps(assignedType, value, stmt, Literals.STATEMENT_ASSIGN__VALUE,
				INSIGNIFICANT_INDEX);
	}

	@Override
	public Void caseStatementLoop(StatementLoop stmt) {
		Type typeExpr = context.typeOf(stmt.getCondition());
		checkAssign(IrFactory.eINSTANCE.createTypeBool(), typeExpr, stmt,
				Literals.STATEMENT_LOOP__CONDITION, INSIGNIFICANT_INDEX);

		return visit(this, stmt.getInit(), stmt.getCondition(), stmt.getBody(), stmt.getAfter());
	}

	@Override
	public Void caseStatementPrint(StatementPrint stmt) {
		for (CgExpression expr : stmt.getArgs()) {
			doSwitch(expr);

			Type type = context.typeOf(expr);
			if (type != null && type.isVoid()) {
				error("Type mismatch: cannot print void", expr, null, ERR_TYPE_MISMATCH);
			}
		}

		return DONE;
	}

	@Override
	public Void caseStatementReturn(StatementReturn stmt) {
		Variable function = getContainerOfType(stmt, Variable.class);
		Type target = context.typeOf(function);

		CgExpression value = stmt.getValue();
		if (value == null) {
			if (target != null && !target.isVoid()) {
				error("This method must return a result of type "
						+ new TypePrinter().toString(target), stmt, null, ERR_TYPE_MISMATCH);
			}
		} else {
			if (!narrowing.checkNarrowing(target, value, stmt, Literals.STATEMENT_RETURN__VALUE, INSIGNIFICANT_INDEX)) {
				checkAssign(target, narrowing.storageType(value), stmt,
						Literals.STATEMENT_RETURN__VALUE, INSIGNIFICANT_INDEX);
			}
		}

		return DONE;
	}

	@Override
	public Void caseStatementVariable(StatementVariable stmt) {
		int index = 0;
		for (Variable variable : stmt.getVariables()) {
			Type typeVar = context.typeOf(variable);
			EObject value = variable.getValue();
			if (value != null) {
				doSwitch(value);
				checkLocalInitialValue(stmt, variable, typeVar, value, index);
			}
			index++;
		}

		return DONE;
	}

	/**
	 * Checks the value a local variable is declared with. A local declaration's width is the intent, so
	 * initializing it with a wider integer truncates rather than errors.
	 */
	private void checkLocalInitialValue(StatementVariable stmt, Variable variable, Type typeVar, EObject value,
			int index) {
		if (value instanceof ExpressionFile) {
			// A local array filled from a file: the file is the check, no scalar rules.
			initialValues.checkInitialValue(variable, typeVar, (CgExpression) value);
			return;
		}

		Type valueType = context.typeOf(value);
		boolean narrowed = value instanceof CgExpression expression && narrowing.checkNarrowing(typeVar, expression,
				stmt, Literals.STATEMENT_VARIABLE__VARIABLES, index);
		if (!narrowed) {
			Type declaredType = value instanceof CgExpression expr ? narrowing.storageType(expr) : valueType;
			checkAssignImplicitBool(typeVar, declaredType, stmt, Literals.STATEMENT_VARIABLE__VARIABLES, index);
		}
		wrapWarnings.warnIfSumWraps(typeVar, value, stmt, Literals.STATEMENT_VARIABLE__VARIABLES, index);
		wrapWarnings.warnIfUnsignedSubWraps(typeVar, value, stmt, Literals.STATEMENT_VARIABLE__VARIABLES, index);
	}

	@Override
	public Void caseStatementWrite(StatementWrite stmt) {
		Type typePort = context.typeOf(stmt.getPort());
		if (!narrowing.checkNarrowing(typePort, stmt.getValue(), stmt, Literals.STATEMENT_WRITE__VALUE,
				INSIGNIFICANT_INDEX)) {
			checkAssignImplicitBool(typePort, narrowing.storageType(stmt.getValue()), stmt,
					Literals.STATEMENT_WRITE__VALUE, INSIGNIFICANT_INDEX);
		}

		return visit(this, stmt.getValue(), stmt.getLast());
	}

	@Override
	public Void caseTask(final Task task) {
		visit(this, CgUtil.getFunctions(task));
		return DONE;
	}

	/** Checks the indexes of a variable reference against the dimensions and the bit width of its type. */
	public void checkBitSelect(ExpressionVariable expr) {
		Type type = context.typeOf(expr.getSource());
		indexChecker.checkArrayAccess(expr, type, expr.getIndexes());
	}

	/**
	 * Checks the idle count here: this checker is driven by {@code doSwitch}, not by the {@code @Check}
	 * dispatcher, so the count was never checked and {@code idle(k)} with a run-time {@code k} waited one
	 * cycle in the simulator and the HDL alike.
	 */
	@Override
	public Void caseStatementIdle(StatementIdle idle) {
		checkIdle(idle);
		return visit(this, idle.getNumCycles());
	}

	/** Checks the number of cycles of an {@code idle} is a positive compile-time constant. */
	public void checkIdle(StatementIdle idle) {
		constantOperands.checkIdle(idle);
	}

	/** Checks the right operand of {@code /}, {@code %}, {@code <<} and {@code >>} is a constant. */
	public void checkExprBinaryHasConstantRightOperand(ExpressionBinary expr) {
		constantOperands.checkExprBinaryHasConstantRightOperand(expr);
	}

	/** Checks the initial value of every state variable and port of {@code cxEntity} fits its type. */
	public void checkStateVariableValues(CgEntity cxEntity) {
		initialValues.checkStateVariableValues(cxEntity);
	}

}
