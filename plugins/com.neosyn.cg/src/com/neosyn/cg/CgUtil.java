/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg;

import static com.neosyn.cg.CgConstants.DIR_IN;
import static com.neosyn.cg.cg.CgPackage.Literals.INSTANTIABLE__PARAMS;
import static com.neosyn.cg.cg.CgPackage.Literals.VARIABLE__PARAMETERS;
import static org.eclipse.xtext.EcoreUtil2.getContainerOfType;

import com.google.common.collect.Iterables;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgType;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.NamedType;
import com.neosyn.cg.cg.PortDecl;
import com.neosyn.cg.cg.PortDef;
import com.neosyn.cg.cg.SinglePortDecl;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementBreak;
import com.neosyn.cg.cg.StatementContinue;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.TypeRef;
import com.neosyn.cg.cg.Typedef;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.services.IfSimpleSwitch;
import com.neosyn.cg.internal.services.LoopSwitch;
import com.neosyn.cg.internal.services.ScheduleModifierSwitch;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.InterfaceType;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * This class defines utility functions for analysis of Cx.
 */
public class CgUtil {

	/**
	 * Instantiation-argument keys reserved by the framework (clock-domain and reset assignment), e.g.
	 * {@code new Foo({clock: "clk_a"})}. They are consumed by the properties system rather than bound to a
	 * {@code const} parameter, so the generics validator must not flag them as unknown. The single source of
	 * truth: the instantiation context references this too.
	 */
	public static final Set<String> RESERVED_INSTANTIATION_KEYS = Collections
			.unmodifiableSet(new HashSet<>(Arrays.asList("clock", "clocks", "reset")));

	/**
	 * This class defines a switch that visits a function to find out if it has side effects. A side
	 * effect is any action on a port, any cycle modifier, and any assignment to state variables.
	 */
	public static class SideEffectSwitch extends ScheduleModifierSwitch {

		@Override
		public Boolean caseStatementAssign(StatementAssign stmt) {
			ExpressionVariable target = stmt.getTarget();
			Variable variable = getVariable(target.getSource());
			if (isGlobal(variable) && stmt.getOp() != null) {
				// The target of this assignment is a state variable: a side effect.
				return true;
			}

			return super.caseStatementAssign(stmt);
		}
	}

	/**
	 * The package of a file: the one it declares or, when it declares none, the one its folder mates or its
	 * path give. Every reader of a module's package goes through here, never {@link Module#getPackage()}
	 * (which is the parsed text, null when absent).
	 *
	 * @return the package of the module
	 */
	public static String packageOf(Module module) {
		return ModulePackages.of(module);
	}

	/**
	 * The package a file at {@code uri} gets when it declares none; see {@link #packageOf}.
	 *
	 * @param uri the file
	 * @return its package
	 */
	public static String packageFromPath(URI uri) {
		return ModulePackages.fromPath(uri);
	}

	/**
	 * Puts all types of the given bundle, after those of the bundle it extends, in the given map.
	 *
	 * @param typeMap map from name to typedef
	 */
	private static void fillTypesMap(Map<String, Typedef> typeMap, Bundle bundle) {
		Bundle extended = bundle.getExtends();
		if (extended != null) {
			fillTypesMap(typeMap, extended);
		}

		for (Typedef typedef : bundle.getTypes()) {
			typeMap.put(typedef.getName(), typedef);
		}
	}

	/**
	 * Puts all variables of the given bundle, after those of the bundle it extends, in the given map.
	 *
	 * @param varMap map from name to variable
	 */
	private static void fillVariablesMap(Map<String, Variable> varMap, Bundle bundle) {
		Bundle extended = bundle.getExtends();
		if (extended != null) {
			fillVariablesMap(varMap, extended);
		}

		for (VarDecl decl : bundle.getDecls()) {
			for (Variable variable : decl.getVariables()) {
				varMap.put(variable.getName(), variable);
			}
		}
	}

	/**
	 * Returns the direction of the given port.
	 *
	 * @return the direction of the given port, or null if it is not declared in a port declaration
	 */
	public static String getDirection(Variable port) {
		EObject container = port.eContainer();
		if (container == null) {
			return null;
		}

		SinglePortDecl decl = (SinglePortDecl) container.eContainer();
		if (decl == null) {
			return null;
		}
		return decl.getDirection();
	}

	/**
	 * Returns the file name of this module.
	 *
	 * @return the module's file name
	 */
	public static String getFileName(Module module) {
		URI uri = module.eResource().getURI();
		if (uri.isPlatform()) {
			return uri.toPlatformString(true);
		}
		return uri.path();
	}

	/**
	 * Returns the function of the given task that has the given name, or <code>null</code>.
	 *
	 * @param name name of a function
	 * @return a function, or <code>null</code>
	 */
	public static Variable getFunction(Task task, final String name) {
		return Iterables.find(getFunctions(task), variable -> name.equals(variable.getName()), null);
	}

	/**
	 * Returns the functions declared by the given task.
	 *
	 * @return an iterable of the variables that have a body
	 */
	public static Iterable<Variable> getFunctions(Task task) {
		Iterable<Variable> variables = Iterables.concat(Iterables.transform(task.getDecls(), VarDecl::getVariables));
		return Iterables.filter(variables, CgUtil::isFunction);
	}

	/**
	 * Whether the port was declared {@code framed}: its stream carries a frame boundary, written as
	 * {@code write(v, last)} and read as {@code port.last}. A port without a type of its own takes it from the
	 * nearest previous port that has one.
	 */
	public static boolean isFramed(Variable port) {
		return PortInterfaces.isFramed(port);
	}

	/**
	 * Returns the interface type (bare, push, stream, confirm) of the given port variable.
	 *
	 * @return an interface type
	 */
	public static InterfaceType getInterface(Variable port) {
		return PortInterfaces.interfaceOf(port);
	}

	/**
	 * Returns the variables of all the ports declared by the given port declarations.
	 *
	 * @return an iterable of variables that represent ports
	 */
	public static Iterable<Variable> getPorts(Iterable<PortDecl> portDecls) {
		return PortCollector.portsOf(portDecls);
	}

	/**
	 * Returns all ports that match the given direction.
	 *
	 * @param direction a direction, or null for all ports
	 * @return an iterable of port variables
	 */
	public static Iterable<Variable> getPorts(Iterable<PortDecl> portDecls, final String direction) {
		Iterable<Variable> ports = getPorts(portDecls);
		if (direction == null) {
			return ports;
		}

		return Iterables.filter(ports, port -> port.getName() != null && direction.equals(getDirection(port)));
	}

	/**
	 * Returns the target of the expression, which is defined as the first object in the containment
	 * hierarchy that is not an expression.
	 */
	public static EObject getTarget(CgExpression expression) {
		EObject result = expression;
		do {
			result = result.eContainer();
		} while (result instanceof CgExpression);
		return result;
	}

	/**
	 * Returns the type of the given variable. If the variable itself does not have a type, and it
	 * is contained in a local or state variable declaration, the type of its container is returned.
	 * Otherwise this method returns <code>null</code> (should never happen).
	 *
	 * @return type of the variable
	 */
	public static CgType getType(Variable variable) {
		CgType type = variable.getType();
		if (type != null) {
			// Parameters of a function are variables with a type.
			return type;
		}

		EObject container = variable.eContainer();
		if (container instanceof StatementVariable) {
			return ((StatementVariable) container).getType();
		}
		if (container instanceof VarDecl) {
			return ((VarDecl) container).getType();
		}
		if (container instanceof PortDef) {
			PortDef typeSource = PortInterfaces.typeSource((PortDef) container);
			if (typeSource != null) {
				return typeSource.getVar().getType();
			}
		}

		// The container is null when the variable is a proxy: an expression or statement references a
		// variable that is not defined in its scope.
		return null;
	}

	/**
	 * If {@code type} is a {@link TypeRef} resolving directly to a {@link Struct}, returns that struct;
	 * otherwise null. Walks one level (no Typedef to Struct chain), which is enough for the struct surface of
	 * the language.
	 *
	 * <p>This is the single canonical struct resolver: scoping, validation and IR generation all delegate here
	 * so the {@code TypeRef -> Struct} rule lives in exactly one place.
	 *
	 * @param type a type, possibly null
	 * @return the struct, or null
	 */
	public static Struct asStruct(CgType type) {
		if (type instanceof TypeRef) {
			NamedType typeDef = ((TypeRef) type).getTypeDef();
			if (typeDef instanceof Struct) {
				return (Struct) typeDef;
			}
		}
		return null;
	}

	/**
	 * Computes the effective value of an enum literal: an explicit {@code LIT = N} value, or, for an implicit
	 * one, the previous literal's value plus one (starting at 0), as in C.
	 *
	 * <p>Walks the parent enum's literals in declaration order, evaluating each explicit value via the
	 * instantiator. Returns {@link BigInteger#ZERO} if the literal is not a member of an enum (which a valid AST
	 * never has). An explicit value that does not fold to a BigInteger counts as the running value: the
	 * validator reports the underlying error separately.
	 *
	 * @param instantiator evaluates the explicit values
	 * @param entity the entity the values are evaluated in
	 * @param literal an enum literal
	 * @return its value
	 */
	public static BigInteger getEnumLiteralValue(IInstantiator instantiator, Entity entity, Variable literal) {
		EObject parent = literal.eContainer();
		if (!(parent instanceof com.neosyn.cg.cg.Enum)) {
			return BigInteger.ZERO;
		}

		BigInteger next = BigInteger.ZERO;
		for (Variable sibling : ((com.neosyn.cg.cg.Enum) parent).getLiterals()) {
			BigInteger value = next;
			CgExpression explicit = (CgExpression) sibling.getValue();
			if (explicit != null) {
				Object evaluated = instantiator.evaluate(entity, explicit);
				value = evaluated instanceof BigInteger ? (BigInteger) evaluated : next;
			}

			if (sibling == literal) {
				return value;
			}
			next = value.add(BigInteger.ONE);
		}
		return BigInteger.ZERO;
	}

	/**
	 * Returns the types declared by the given bundle (and any bundle it extends).
	 */
	public static Iterable<Typedef> getTypes(Bundle bundle) {
		Map<String, Typedef> typeMap = new LinkedHashMap<>();
		fillTypesMap(typeMap, bundle);
		return typeMap.values();
	}

	/**
	 * Returns the variable associated with the given VarRef.
	 */
	public static Variable getVariable(VarRef ref) {
		ListIterator<Named> it = ref.getObjects().listIterator(ref.getObjects().size());
		while (it.hasPrevious()) {
			Named named = it.previous();
			if (named instanceof Variable && !(named.eContainer() instanceof ExpressionVariable)) {
				return (Variable) named;
			}
		}

		return null;
	}

	/**
	 * Returns the variables declared by the given bundle (and any bundle it extends).
	 */
	public static Iterable<Variable> getVariables(Bundle bundle) {
		Map<String, Variable> varMap = new LinkedHashMap<>();
		fillVariablesMap(varMap, bundle);
		return varMap.values();
	}

	/**
	 * Returns the variables declared by the given instantiable (task or network): its angle-bracket formal
	 * parameters, which are implicitly const entity variables (so they are in the entity's reference scope and
	 * monomorphization finds them by name), then the declared ones.
	 *
	 * @param instantiable a task or a network
	 */
	public static List<Variable> getVariables(Instantiable instantiable) {
		List<Variable> variables = new ArrayList<>(instantiable.getParams());
		for (VarDecl vars : instantiable.getDecls()) {
			variables.addAll(vars.getVariables());
		}
		return variables;
	}

	/**
	 * Returns true if the given object has side effects (performs reads, writes, or assigns to
	 * state variables).
	 *
	 * @return a boolean indicating if the given object has side effects
	 */
	public static boolean hasSideEffects(EObject object) {
		return new SideEffectSwitch().doSwitch(object);
	}

	/**
	 * Returns true if the variable is a constant: a const local or state variable, anything declared outside a
	 * task, a function parameter or an entity formal parameter.
	 */
	public static boolean isConstant(Variable variable) {
		EObject container = variable.eContainer();
		if (container instanceof StatementVariable) {
			return ((StatementVariable) container).isConstant();
		}

		if (container instanceof VarDecl) {
			VarDecl stateVars = (VarDecl) container;
			if (stateVars.isConstant()) {
				return true;
			}

			// Variables in bundles and networks are implicitly constant: the variable is thus constant unless
			// it is contained in a task.
			return getContainerOfType(stateVars, Task.class) == null;
		}

		// Function parameters and generic entity formal parameters are constant.
		EStructuralFeature feature = variable.eContainingFeature();
		return feature == VARIABLE__PARAMETERS || feature == INSTANTIABLE__PARAMS;
	}

	/**
	 * Returns true if this variable is a function, i.e. if it has a body. A null variable (a cross-reference
	 * that could not be resolved, e.g. a partial qualified name in {@code new arith.gcd.Gcd();}) is not a
	 * function, so visitors fall through to property handling instead of failing; the instantiation reports the
	 * real error.
	 */
	public static boolean isFunction(Variable variable) {
		return variable != null && variable.getBody() != null;
	}

	/**
	 * Returns true if this variable is a constant function.
	 */
	public static boolean isFunctionConstant(Variable variable) {
		return isFunction(variable) && isConstant(variable);
	}

	/**
	 * Returns true if this variable is a function and has side-effects.
	 */
	public static boolean isFunctionNotConstant(Variable variable) {
		return isFunction(variable) && !isConstant(variable);
	}

	/**
	 * Returns true if the variable is global.
	 */
	public static boolean isGlobal(Variable variable) {
		return variable.eContainer() instanceof VarDecl;
	}

	/**
	 * Returns true if the variable is an entity formal parameter, i.e. an angle-bracket generic param such as
	 * the W of {@code task Foo<int W = 8>}. Such a param is entity-scoped and implicitly const, exactly like a
	 * body {@code const}, but it is NOT held in a VarDecl and so is not {@link #isGlobal(Variable) global}.
	 */
	public static boolean isEntityParam(Variable variable) {
		return variable.eContainingFeature() == INSTANTIABLE__PARAMS;
	}

	/**
	 * Returns <code>true</code> if the given if statement can be translated as a simple 'if' IR
	 * statement, which is only the case when the statement cannot have any influence on the
	 * schedule.
	 *
	 * @param stmt if statement
	 * @return boolean indicating if the 'if' can be translated in a simple way or not
	 */
	public static boolean isIfSimple(StatementIf stmt) {
		return !new IfSimpleSwitch().doSwitch(stmt);
	}

	/**
	 * Returns <code>true</code> if the given port is an input port.
	 */
	public static boolean isInput(Variable port) {
		return DIR_IN.equals(getDirection(port));
	}

	/**
	 * Returns true if the variable is a local variable declaration.
	 */
	public static boolean isLocal(Variable variable) {
		return variable.eContainer() instanceof StatementVariable;
	}

	/**
	 * Returns <code>true</code> if the given loop statement can be translated as a simple 'loop' IR
	 * statement, which is only the case when the loop cannot have any influence on the schedule and
	 * has a compile-time known number of iterations.
	 *
	 * @param instantiator evaluates the loop bounds
	 * @param entity the entity the loop belongs to
	 * @param stmt loop statement
	 * @return boolean indicating if the loop can be translated in a simple way or not
	 */
	public static boolean isLoopSimple(IInstantiator instantiator, Entity entity, StatementLoop stmt) {
		return !new LoopSwitch(instantiator, entity).doSwitch(stmt);
	}

	/**
	 * Returns <code>true</code> if a <code>break</code> or <code>continue</code> appears anywhere in the loop's
	 * subtree (including inside nested loops). Such a loop must be FSM-lowered by the scheduler, which routes
	 * break/continue to the loop exit/header, and must NOT be left to the constant-loop unroller, which has no
	 * lowering for them. Both the scheduler and the cycle detector treat such a loop as non-simple, and an
	 * enclosing <code>if</code> as multi-cycle, so the lowering runs with a live loop context.
	 */
	public static boolean loopSubtreeHasLoopControl(StatementLoop stmt) {
		for (Iterator<EObject> it = stmt.eAllContents(); it.hasNext();) {
			EObject content = it.next();
			if (content instanceof StatementBreak || content instanceof StatementContinue) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns <code>true</code> if the given variable is a port.
	 */
	public static boolean isPort(Variable variable) {
		return variable != null && variable.eContainer() instanceof PortDef;
	}

	/**
	 * Returns true if the variable is declared in a variable declaration.
	 */
	public static boolean isVarDecl(Variable variable) {
		return variable.eContainer() instanceof VarDecl;
	}

	/**
	 * Returns true if this function has "void" return type.
	 */
	public static boolean isVoid(Variable function) {
		VarDecl decl = (VarDecl) function.eContainer();
		return decl.isVoid();
	}
}
