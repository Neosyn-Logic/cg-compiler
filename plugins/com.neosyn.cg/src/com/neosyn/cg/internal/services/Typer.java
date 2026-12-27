/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.services;

import static com.neosyn.cg.CgConstants.NAME_SIZEOF;
import static com.neosyn.cg.CgConstants.PROP_AVAILABLE;
import static com.neosyn.cg.CgConstants.PROP_LAST;
import static com.neosyn.cg.CgConstants.PROP_LENGTH;
import static com.neosyn.cg.CgConstants.PROP_READ;
import static com.neosyn.cg.CgConstants.PROP_READY;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgType;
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
import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.cg.TypeRef;
import com.neosyn.cg.cg.Typedef;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.cg.util.CgSwitch;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.ir.util.ValueUtil;
import java.math.BigInteger;
import java.util.Iterator;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * This class defines a typer for Cx AST. Note that types must have been
 * transformed to IR types first.
 * 
 */
public class Typer extends CgSwitch<Type> {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	private static final String BITWISE_NOT = "~";

	private static final String NEGATE = "-";

	/**
	 * Returns an array containing the dimensions of the given type. Returns an
	 * empty array if <code>type</code> is not an array.
	 * 
	 * @param type
	 *            a type
	 * @return an array of dimensions
	 */
	public static int getNumDimensions(final Type type) {
		if (type instanceof TypeArray) {
			return ((TypeArray) type).getDimensions().size();
		} else {
			return 0;
		}
	}

	private Entity entity;

	private IInstantiator instantiator;

	private final ConditionalNot conditionals = new ConditionalNot(this::doSwitch);

	/** Creates a typer that evaluates constants and looks up types through {@code instantiator}. */
	public Typer(IInstantiator instantiator) {
		this.instantiator = instantiator;
	}

	@Override
	public Type caseExpressionBinary(ExpressionBinary expression) {
		OpBinary op = OpBinary.getOperator(expression.getOperator());
		Type t1 = doSwitch(expression.getLeft());
		Type t2 = doSwitch(expression.getRight());

		// A `~` of literals, or a negative literal under a bitwise operator, next to a wider
		// operand takes that operand's type (the C rule). The IR side is FunctionTransformer.widenLiteral,
		// and the two must agree.
		Type w1 = widenLiteral(op, expression.getLeft(), t1, t2);
		t2 = widenLiteral(op, expression.getRight(), t2, t1);
		t1 = w1;

		CgExpression right = expression.getRight();
		Object amount = instantiator.evaluate(entity, right);
		return TypeUtil.getTypeBinary(op, t1, t2, amount);
	}

	/**
	 * The type of {@code operand} in a binary operation: {@code type}, unless the operand
	 * {@link #takesWiderOperandsType takes the other operand's type} and that one is a wider integer, which
	 * it then takes. Returns {@code type} itself when the operand keeps it. Shared with the compile-time
	 * evaluator ({@code Evaluator}).
	 */
	public static Type widenLiteral(OpBinary op, CgExpression operand, Type type, Type other) {
		boolean widerOther = type instanceof TypeInt narrow && other instanceof TypeInt wide
				&& wide.getSize() > narrow.getSize();
		if (!widerOther || !takesWiderOperandsType(op, operand)) {
			return type;
		}
		return IrUtil.copy(other);
	}

	/**
	 * Whether {@code operand}, as written, is one of the constants that take the other operand's type in a
	 * binary {@code op} when that operand is a wider integer (the C rule). A literal is typed by its value
	 * (030 is a u5, -2 an i2), which C does not do; these are the shapes where that width changed the result:
	 * <ul>
	 * <li>a `~` of a literal, or of an expression made only of literals ({@code ~030},
	 * {@code ~(0x10 | 0x08)}), under any operator but a shift: next to a u8 it is 0xE7, where it was
	 * a u5 -- {@code (x & ~030) == 6} compared 5 bits and {@code x + ~030} added 0x1E7;</li>
	 * <li>a negative literal ({@code -2}) under {@code &}, {@code |} or {@code ^}: next
	 * to a u8 it is 0xFE, sign-extended, where it was an i2 -- {@code (x & -2) == 6} compared 2 bits.
	 * Not under {@code +}, {@code -} or {@code *}: {@code x + -2} is x - 2 (it would be x + 254). Not
	 * directly in a compare either: a compare is between numbers, so a u8 is never equal to -2
	 * ({@code CompareType}).</li>
	 * </ul>
	 * Decided on the source, so that a named constant, an enum literal or a sizeof (their width is
	 * declared) is left alone. Shared by the front end (here) and the IR
	 * (FunctionTransformer.widenLiteral).
	 */
	public static boolean takesWiderOperandsType(OpBinary op, CgExpression operand) {
		boolean isShift = op == OpBinary.SHIFT_LEFT || op == OpBinary.SHIFT_RIGHT;
		if (isShift || !(operand instanceof ExpressionUnary unary)) {
			return false;
		}

		if (BITWISE_NOT.equals(unary.getOperator())) {
			return isLiteralOnly(unary.getExpression());
		}
		if (NEGATE.equals(unary.getOperator())) {
			boolean bitwise = op == OpBinary.BITAND || op == OpBinary.BITOR || op == OpBinary.BITXOR;
			return unary.getExpression() instanceof ExpressionInteger && bitwise;
		}
		return false;
	}

	/** An expression made only of integer literals and operators: {@code 030}, {@code 0x10 | 0x08}. */
	public static boolean isLiteralOnly(CgExpression e) {
		if (e instanceof ExpressionInteger) {
			return true;
		}
		if (e instanceof ExpressionUnary unary) {
			boolean literalOperator = BITWISE_NOT.equals(unary.getOperator()) || NEGATE.equals(unary.getOperator());
			return literalOperator && isLiteralOnly(unary.getExpression());
		}
		if (e instanceof ExpressionBinary binary) {
			return isLiteralOnly(binary.getLeft()) && isLiteralOnly(binary.getRight());
		}
		return false;
	}

	@Override
	public Type caseExpressionBoolean(ExpressionBoolean expression) {
		return ir.createTypeBool();
	}

	@Override
	public Type caseExpressionCast(ExpressionCast expression) {
		return doSwitch(expression.getType());
	}

	@Override
	public Type caseExpressionFloat(ExpressionFloat expr) {
		return ir.createTypeFloat();
	}

	@Override
	public Type caseExpressionIf(ExpressionIf expression) {
		return conditionals.type(expression);
	}

	/** `file(...)` has the declared type of the array it fills. */
	@Override
	public Type caseExpressionFile(ExpressionFile expression) {
		return expression.eContainer() instanceof Variable ? doSwitch(expression.eContainer()) : null;
	}

	@Override
	public Type caseExpressionInteger(ExpressionInteger expression) {
		BigInteger value = expression.getValue();
		return ir.createTypeIntOrUint(value);
	}

	@Override
	public Type caseExpressionList(ExpressionList list) {
		List<CgExpression> values = list.getValues();
		int size = values.size();

		// compute the LUB of all expressions
		Type type = getType(values);
		return ir.createTypeArray(type, size);
	}

	@Override
	public Type caseExpressionString(ExpressionString expression) {
		return ir.createTypeString();
	}

	@Override
	public Type caseExpressionUnary(ExpressionUnary expression) {
		if (NAME_SIZEOF.equals(expression.getOperator())) {
			Object size = instantiator.evaluate(entity, expression);
			if (size == null) {
				// cannot evaluate size => returns null type
				return null;
			}
			return ir.createTypeIntOrUint((BigInteger) size);
		}

		OpUnary op = OpUnary.getOperator(expression.getOperator());
		CgExpression subExpr = expression.getExpression();
		Type type = doSwitch(subExpr);
		Object amount = instantiator.evaluate(entity, subExpr);
		return TypeUtil.getTypeUnary(op, type, amount);
	}

	@Override
	public Type caseExpressionVariable(ExpressionVariable expression) {
		VarRef ref = expression.getSource();
		Type type = doSwitch(ref);

		String prop = expression.getPropertyName();
		if (isTypedProperty(prop)) {
			return propertyType(expression, prop);
		}

		boolean validType = type != null && !(type.isArray() && ((TypeArray) type).getElementType() == null);
		if (!validType) {
			return null;
		}
		if (expression.getSliceHigh() != null && expression.getSliceLow() != null) {
			return sliceType(expression);
		}
		return indexedType(type, expression.getIndexes());
	}

	/** The type of {@code v.prop}: a flag of a port, the value read from a port, or the length of an array. */
	private Type propertyType(ExpressionVariable expression, String prop) {
		VarRef ref = expression.getSource();
		boolean isPort = CgUtil.isPort(ref.getVariable());
		if (PROP_READ.equals(prop)) {
			return isPort ? doSwitch(ref) : null;
		}
		if (PROP_LENGTH.equals(prop)) {
			Object length = instantiator.evaluate(entity, expression);
			return ValueUtil.isInt(length) ? ir.createTypeIntOrUint((BigInteger) length) : null;
		}

		// available, ready and last
		return isPort ? ir.createTypeBool() : null;
	}

	/** Whether {@code prop} is one of the properties that have a type of their own. */
	private static boolean isTypedProperty(String prop) {
		boolean portFlag = PROP_AVAILABLE.equals(prop) || PROP_READY.equals(prop) || PROP_LAST.equals(prop);
		return portFlag || PROP_READ.equals(prop) || PROP_LENGTH.equals(prop);
	}

	/**
	 * A RANGE SLICE {@code v[hi:lo]} is an unsigned integer of width hi-lo+1. A single-bit select
	 * {@code v[n]} stays {@code bool} (see {@link #indexedType}): the two are different types on purpose. The
	 * bounds are compile-time constants (the grammar admits only literals, names and one +/-), so the width is
	 * known here.
	 */
	private Type sliceType(ExpressionVariable expression) {
		Object hi = instantiator.evaluate(entity, expression.getSliceHigh());
		Object lo = instantiator.evaluate(entity, expression.getSliceLow());
		if (!ValueUtil.isInt(hi) || !ValueUtil.isInt(lo)) {
			return null;
		}

		int high = ((BigInteger) hi).intValue();
		int low = ((BigInteger) lo).intValue();
		return high < low ? null : ir.createTypeInt(high - low + 1, false);
	}

	/** The type left after indexing: the whole value, one array element, a bit; null for too many indexes. */
	private static Type indexedType(Type type, List<CgExpression> indexes) {
		int numDims = getNumDimensions(type);
		if (indexes.isEmpty()) {
			return type;
		}
		if (indexes.size() > numDims + 1) {
			return null;
		}
		if (indexes.size() == numDims + 1) {
			// A bit selection.
			return ir.createTypeBool();
		}
		return IrUtil.copy(((TypeArray) type).getElementType());
	}

	@Override
	public Type caseTypeDecl(TypeDecl type) {
		return new TypeDeclTyper(instantiator, entity).typeOf(type);
	}

	@Override
	public Type caseTypedef(Typedef typedef) {
		Type type = instantiator.getMapping(entity, typedef);
		return EcoreUtil.copy(type);
	}

	@Override
	public Type caseTypeRef(TypeRef type) {
		return doSwitch(type.getTypeDef());
	}

	/**
	 * Returns the underlying integer type of an enum. An explicit {@code enum N : u<W> { ... }} wins;
	 * otherwise the width is derived from the largest effective literal value (an explicit {@code LIT = N}
	 * is honoured, and the others follow C's "previous + 1").
	 */
	@Override
	public Type caseEnum(com.neosyn.cg.cg.Enum enm) {
		CgType underlying = enm.getUnderlying();
		if (underlying != null) {
			return doSwitch(underlying);
		}
		BigInteger max = BigInteger.ZERO;
		for (Variable lit : enm.getLiterals()) {
			BigInteger v = CgUtil.getEnumLiteralValue(instantiator, entity, lit);
			if (v.compareTo(max) > 0) {
				max = v;
			}
		}
		int width = Math.max(1, max.bitLength());
		return ir.createTypeInt(width, false);
	}

	@Override
	public Type caseVariable(Variable variable) {
		if (CgUtil.isFunction(variable) && CgUtil.isVoid(variable)) {
			return ir.createTypeVoid();
		}

		// An enum literal has the enclosing enum's underlying type. It has no `type` slot in the grammar, so
		// CgUtil.getType would return null.
		if (variable.eContainer() instanceof com.neosyn.cg.cg.Enum) {
			return doSwitch(variable.eContainer());
		}

		CgType varType = CgUtil.getType(variable);

		Type type = doSwitch(varType);
		List<CgExpression> dimensions = variable.getDimensions();
		if (dimensions.isEmpty()) {
			return type;
		}

		TypeArray array = ir.createTypeArray();
		array.setElementType(type);

		for (CgExpression dimension : dimensions) {
			Object value = instantiator.evaluate(entity, dimension);
			if (ValueUtil.isInt(value)) {
				array.getDimensions().add(((BigInteger) value).intValue());
			} else {
				array.getDimensions().add(0);
			}
		}
		return array;
	}

	@Override
	public Type caseVarRef(VarRef ref) {
		Variable variable = ref.getVariable();
		if (CgUtil.isPort(variable)) {
			Port port = instantiator.getPort(entity, ref);
			if (port == null) {
				// An ARRAY port has no single IR port (it fans out to one per element), so getPort is null
				// for it by design. Every element carries the same type, so the first one answers the
				// question. Without this the reference fell into printError, whose Eclipse marker API is
				// absent from the CLI: `(u8) W[0].read()` died with NoClassDefFoundError rather than typing.
				List<Port> elements = instantiator.getArrayPortElements(entity, ref);
				if (elements != null && !elements.isEmpty() && elements.get(0) != null) {
					return elements.get(0).getType();
				}
				printError(variable);
				return null;
			}
			return port.getType();
		}
		return doSwitch(ref.getVariable());
	}

	/**
	 * A port reference that has no IR port. In the Eclipse IDE that raises a workspace marker; in the
	 * standalone jar there is no workspace, and the marker call threw NoClassDefFoundError out of the
	 * validator, which printed only "Error executing EValidator" and skipped every check after it for that
	 * object (a STRUCT port, which flattens to one IR port per field like an array port does, reached here on
	 * every write). The type stays null, which every caller already treats as "not checkable".
	 */
	public void printError(Variable variable) {
		if (variable.eResource() != null && variable.eResource().getURI() != null
				&& variable.eResource().getURI().isPlatform()) {
			WorkspaceMarkers.portProblem(entity.getName(), variable.getName());
		}
	}

	@Override
	public Type doSwitch(EObject object) {
		if (object == null) {
			return null;
		}

		return super.doSwitch(object);
	}

	/**
	 * Computes and returns the type of the given object.
	 *
	 * @param entity the entity the type is computed in
	 * @param object an AST node
	 * @return the type of the given object
	 */
	public Type getType(Entity entity, EObject object) {
		Entity oldEntity = this.entity;
		this.entity = entity;
		try {
			return doSwitch(object);
		} finally {
			this.entity = oldEntity;
		}
	}

	/**
	 * Returns the largest type of the given objects, or null for an empty list.
	 *
	 * @param objects AST nodes
	 * @return the type that holds the type of every object
	 */
	public Type getType(List<? extends EObject> objects) {
		Iterator<? extends EObject> it = objects.iterator();
		if (!it.hasNext()) {
			return null;
		}

		Type type = doSwitch(it.next());
		while (it.hasNext()) {
			type = TypeUtil.getLargest(type, doSwitch(it.next()));
		}

		return type;
	}

}
