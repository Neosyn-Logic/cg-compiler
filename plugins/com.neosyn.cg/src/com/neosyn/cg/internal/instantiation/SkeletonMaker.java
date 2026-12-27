/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import static com.neosyn.cg.internal.TransformerUtil.getStartLine;
import static com.neosyn.models.ir.IrFactory.eINSTANCE;
import static com.neosyn.models.ir.util.ValueUtil.isBool;
import static com.neosyn.models.ir.util.ValueUtil.isFloat;
import static com.neosyn.models.ir.util.ValueUtil.isInt;
import static com.neosyn.models.ir.util.ValueUtil.isList;
import static com.neosyn.models.ir.util.ValueUtil.isString;
import static com.neosyn.models.util.SwitchUtil.DONE;

import com.google.inject.Inject;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.ExpressionFile;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.PortDef;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Typedef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.IrBuilder;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.Unit;
import com.neosyn.models.dpn.util.DpnSwitch;
import com.neosyn.models.ir.ExprList;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.ArrayFileSource;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.Void;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;

/**
 * Creates the skeleton of an IR entity: its state variables, constants, functions and ports, before any behaviour is
 * translated.
 */
public class SkeletonMaker extends DpnSwitch<Void> {

	/**
	 * Converts an integer initial value (scalar or array elements) of a bool-typed variable to true/false:
	 * `bool b = 1;` passes the check (0 and 1 are allowed) but the IR wants a boolean.
	 *
	 * @param type
	 *            the declared type of the variable
	 * @param value
	 *            the evaluated initial value, or null
	 * @return the value as the IR expects it
	 */
	public static Object boolInitialValue(Type type, Object value) {
		if (value == null) {
			return null;
		}
		if (type instanceof TypeBool) {
			return value instanceof BigInteger ? (Object) !BigInteger.ZERO.equals(value) : value;
		}
		if (type instanceof TypeArray arrayType && value.getClass().isArray()
				&& !value.getClass().getComponentType().isPrimitive()) {
			Type elem = arrayType.getElementType();
			int n = Array.getLength(value);
			Object[] out = new Object[n];
			for (int i = 0; i < n; i++) {
				out[i] = boolInitialValue(elem, Array.get(value, i));
			}
			return out;
		}
		return value;
	}

	/**
	 * Converts a POJO into an Expression. Special case for strings, a string is converted to a list
	 * of ints.
	 *
	 * @param value
	 *            a runtime value
	 * @return an IR expression
	 */
	public static Expression getExpression(Object value) {
		if (isBool(value)) {
			return eINSTANCE.createExprBool((Boolean) value);
		} else if (isFloat(value)) {
			return eINSTANCE.createExprFloat((BigDecimal) value);
		} else if (isInt(value)) {
			return eINSTANCE.createExprInt((BigInteger) value);
		} else if (isString(value)) {
			return stringToList((String) value);
		} else if (isList(value)) {
			return arrayToList(value);
		} else {
			return null;
		}
	}

	/** A string becomes a list with one int per character. */
	private static ExprList stringToList(String str) {
		ExprList list = eINSTANCE.createExprList();
		for (int i = 0; i < str.length(); i++) {
			list.getValue().add(eINSTANCE.createExprInt(str.charAt(i)));
		}
		return list;
	}

	private static ExprList arrayToList(Object array) {
		ExprList list = eINSTANCE.createExprList();
		int length = Array.getLength(array);
		for (int i = 0; i < length; i++) {
			list.getValue().add(getExpression(Array.get(array, i)));
		}
		return list;
	}

	private CgEntity cxEntity;

	@Inject
	private IInstantiator instantiator;

	@Override
	public Void caseActor(Actor actor) {
		Task task = (Task) cxEntity;
		translateTypesAndVars(actor, task.getTypes(), CgUtil.getVariables(task));
		translatePorts(actor, task);
		return DONE;
	}

	@Override
	public Void caseDPN(DPN dpn) {
		Network network = (Network) cxEntity;
		setFileAndLine(dpn, network);
		// A network's const params are translated to IR Vars exactly as a task's are: Evaluator.caseExpressionVariable
		// takes the "already mapped by the instantiator" branch for any entity-scoped const (isGlobal() is true for
		// anything held in a VarDecl), so leaving them untranslated makes forwarding a const to a child instance NPE
		// on a null mapping.
		translateTypesAndVars(dpn, network.getTypes(), CgUtil.getVariables(network));
		translatePorts(dpn, network);
		return DONE;
	}

	@Override
	public Void caseUnit(Unit unit) {
		Bundle bundle = (Bundle) cxEntity;
		setFileAndLine(unit, bundle);
		translateTypesAndVars(unit, CgUtil.getTypes(bundle), CgUtil.getVariables(bundle));
		return DONE;
	}

	/**
	 * Creates the skeleton of the IR entity from its source entity.
	 *
	 * @param cxEntity
	 *            the source entity
	 * @param entity
	 *            the IR entity that receives the variables and ports
	 */
	public void createSkeleton(CgEntity cxEntity, Entity entity) {
		this.cxEntity = cxEntity;
		try {
			doSwitch(entity);
		} finally {
			this.cxEntity = null;
		}
	}

	/**
	 * Sets filename and line number of IR entity from Cx entity.
	 *
	 * @param entity
	 *            IR entity
	 * @param cxEntity
	 *            Cx entity
	 */
	private void setFileAndLine(Entity entity, CgEntity cxEntity) {
		Module module = EcoreUtil2.getContainerOfType(cxEntity, Module.class);
		String fileName = CgUtil.getFileName(module);
		entity.setFileName(fileName);

		int lineNumber = getStartLine(cxEntity);
		entity.setLineNumber(lineNumber);
	}

	private void transformPort(final Entity entity, final Variable port) {
		// A struct-typed port fans out to scalar field ports.
		Struct struct = IrBuilder.asStructType(port);
		if (struct != null) {
			transformStructPort(entity, port, struct);
			return;
		}

		// An array port fans out to scalar element ports.
		if (!port.getDimensions().isEmpty()) {
			transformArrayPort(entity, port);
			return;
		}

		InterfaceType ifType = CgUtil.getInterface(port);
		String name = port.getName();
		List<Port> ports = CgUtil.isInput(port) ? entity.getInputs() : entity.getOutputs();
		boolean combinational = ((PortDef) port.eContainer()).isCombinational();
		// A framed stream also carries its frame boundary (`<name>_last`).
		boolean framed = CgUtil.isFramed(port);

		Type type = instantiator.computeType(entity, port);
		Port dpnPort = DpnFactory.eINSTANCE.createPort(type, name, ifType, framed, ports);
		if (combinational) {
			dpnPort.setSynchronous(false);
		}

		// `out bool txd = true;` gives a bare output its reset value (the validator restricts it to a scalar bare
		// `out`).
		if (port.getValue() != null) {
			Object init = instantiator.evaluate(entity, port.getValue());
			if (type instanceof TypeBool && init instanceof BigInteger) {
				// `out bool g = 1;` passes the check (0 and 1 are allowed), but the IR wants a boolean.
				init = !BigInteger.ZERO.equals(init);
			}
			dpnPort.setInitialValue(getExpression(init));
		}

		instantiator.putMapping(entity, port, dpnPort);
	}

	/**
	 * Fans a struct-typed port out to one scalar port per leaf field (`p$lo`, `p$hi`), registered in the
	 * struct-port map so port reads and writes lower field-wise. The validator restricts struct ports to the bare
	 * interface in v1, so every field port is bare, with no per-field handshake.
	 */
	private void transformStructPort(Entity entity, Variable port, Struct struct) {
		InterfaceType ifType = CgUtil.getInterface(port);
		String name = port.getName();
		List<Port> ports = CgUtil.isInput(port) ? entity.getInputs() : entity.getOutputs();
		boolean combinational = ((PortDef) port.eContainer()).isCombinational();
		boolean framed = CgUtil.isFramed(port);

		// Nested structs flatten recursively to leaf fields, so a field key is the `$`-joined path (`lo$a`),
		// matching the struct locals created in IrBuilder#transformStructLocal. For a non-bare interface
		// (push/stream/confirm) only the first field carries the handshake (valid/ready/ack) and the others are bare
		// data, so one shared handshake gates the whole struct atomically.
		boolean firstField = true;
		for (IrBuilder.StructLeaf leaf : IrBuilder.leafFields(struct)) {
			Type fieldType = instantiator.computeType(entity, leaf.field);
			String fieldName = name + "$" + leaf.path;
			InterfaceType fieldIface = firstField ? ifType : InterfaceType.BARE;
			Port fieldPort = DpnFactory.eINSTANCE.createPort(fieldType, fieldName, fieldIface,
					framed && firstField, ports);
			if (combinational) {
				fieldPort.setSynchronous(false);
			}
			instantiator.putStructPort(entity, port, leaf.path, fieldPort);
			firstField = false;
		}
	}

	/**
	 * Fans an array port out to one scalar port per element, `W_0`..`W_N-1`. Unlike the struct fan-out, every
	 * element keeps the declared interface and so its own handshake: `in push u8 W[4]` is four independent push
	 * ports. That is the shape one would hand-write, so this adds sugar and no new hardware semantics.
	 *
	 * <p>Elements are named `W_0`, not `W$0` as the struct fan-out does: a `$` cannot appear in a properties key
	 * (`Pair: key=ID`), so a design with an array port could not carry a `test:` block. `_` is a legal ID; the cost
	 * is that it can collide with a hand-declared port, which {@link #translatePorts} rejects explicitly.
	 */
	private void transformArrayPort(Entity entity, Variable port) {
		InterfaceType ifType = CgUtil.getInterface(port);
		String name = port.getName();
		List<Port> ports = CgUtil.isInput(port) ? entity.getInputs() : entity.getOutputs();
		boolean combinational = ((PortDef) port.eContainer()).isCombinational();
		boolean framed = CgUtil.isFramed(port);

		if (port.getDimensions().size() > 1) {
			throw new RuntimeException("Array port '" + name + "' has "
					+ port.getDimensions().size() + " dimensions, but a port array is "
					+ "one-dimensional -- each element is a physical port. Declare "
					+ "'" + name + "[N]' and flatten the index, or use a memory.");
		}
		Type arrayType = instantiator.computeType(entity, port);
		Type elementType = (arrayType instanceof TypeArray array)
				? array.getElementType()
				: arrayType;
		int size = instantiator.evaluateInt(entity, port.getDimensions().get(0));
		for (int i = 0; i < size; i++) {
			// Each element needs its own type instance: Type is a containment feature, so sharing one would
			// re-parent it onto the last port.
			Port element = DpnFactory.eINSTANCE.createPort(IrUtil.copy(elementType),
					name + "_" + i, ifType, framed, ports);
			if (combinational) {
				element.setSynchronous(false);
			}
			instantiator.putArrayPort(entity, port, i, element);
		}
	}

	/**
	 * Translates the given Cx variable into an IR Procedure or Var.
	 *
	 * @param entity
	 *            the IR entity that receives it
	 * @param variable
	 *            the source variable
	 */
	private void transformVariable(Entity entity, Variable variable) {
		int lineNumber = getStartLine(variable);
		Type type = instantiator.computeType(entity, variable);
		String name = variable.getName();

		if (CgUtil.isFunction(variable)) {
			Procedure procedure = eINSTANCE.createProcedure(name, lineNumber, type);
			entity.getProcedures().add(procedure);
			instantiator.putMapping(entity, variable, procedure);
		} else {
			// A struct-typed state variable fans out to persistent leaf field Vars (as a struct port does),
			// registered so `state.field` access resolves like a struct local. No whole-struct Var is created:
			// struct variables are used field-wise or copied, and both go through the flattened field Vars.
			Struct struct = IrBuilder.asStructType(variable);
			if (struct != null) {
				transformStructStateVar(entity, variable, struct);
				return;
			}

			boolean assignable = !CgUtil.isConstant(variable);

			// The initial value may be null.
			Object value = instantiator.evaluate(entity, variable.getValue());
			Expression init = getExpression(boolInitialValue(type, value));

			Var var = eINSTANCE.createVar(lineNumber, type, name, assignable, init);

			// Remember the file, so the Verilog back end can $readmemh it.
			if (variable.getValue() instanceof ExpressionFile source) {
				new ArrayFileSource(source.getPath(), ArrayFileLoader.resolve(source),
						"dec".equals(source.getFormat())).record(entity, var);
			}

			// The entity owns its variables.
			entity.getVariables().add(var);
			instantiator.putMapping(entity, variable, var);
		}
	}

	/**
	 * Flattens a struct-typed state variable into one persistent leaf field Var
	 * per primitive leaf (recursively for nested structs; arrayed per the var's
	 * dimensions). Each leaf is added to the entity's variables and registered
	 * via {@link IInstantiator#putStructStateField} so that {@code ActorBuilder}
	 * can seed its struct-field lookup.
	 */
	private void transformStructStateVar(Entity entity, Variable structVar, Struct struct) {
		int lineNumber = getStartLine(structVar);
		boolean assignable = !CgUtil.isConstant(structVar);
		for (IrBuilder.StructLeaf leaf : IrBuilder.leafFields(struct)) {
			Type elementType = instantiator.computeType(entity, leaf.field);
			Type type = IrBuilder.applyStructArrayDims(instantiator, entity, elementType,
					structVar.getDimensions());
			String fieldName = structVar.getName() + "$" + leaf.path;
			Var var = eINSTANCE.createVar(lineNumber, type, fieldName, assignable, null);
			entity.getVariables().add(var);
			instantiator.putStructStateField(entity, structVar, leaf.path, var);
		}
	}

	private void translatePorts(Entity entity, Instantiable instantiable) {
		Iterable<Variable> declared = CgUtil.getPorts(instantiable.getPortDecls());

		checkNoElementNameClash(entity, declared);

		for (Variable variable : declared) {
			transformPort(entity, variable);
		}
	}

	/**
	 * Rejects a hand-declared port that has the name of an array port element. An array port `W[4]` fans out to
	 * `W_0`..`W_3`, ordinary identifiers a declared port could already use, and the element would then silently
	 * overwrite it in the generated HDL. The clash is rare and the alternative is two ports with one name.
	 */
	private void checkNoElementNameClash(Entity entity, Iterable<Variable> declared) {
		Set<String> declaredNames = new HashSet<>();
		for (Variable variable : declared) {
			if (variable.getName() != null) {
				declaredNames.add(variable.getName());
			}
		}

		for (Variable variable : declared) {
			if (variable.getName() == null || variable.getDimensions().isEmpty()
					|| variable.getDimensions().size() > 1) {
				continue;
			}
			int size = instantiator.evaluateInt(entity, variable.getDimensions().get(0));
			for (int i = 0; i < size; i++) {
				String elementName = variable.getName() + "_" + i;
				if (declaredNames.contains(elementName)) {
					throw new RuntimeException("Array port '" + variable.getName()
							+ "' fans out to '" + elementName + "', but a port of that name "
							+ "is already declared. Rename one of them.");
				}
			}
		}
	}

	private void translateTypesAndVars(Entity entity, Iterable<Typedef> types,
			Iterable<Variable> variables) {
		DependencySolver solver = new DependencySolver();

		// Variables and constant functions are translated; other functions are not.
		for (Variable variable : variables) {
			if (CgUtil.isConstant(variable) || !CgUtil.isFunction(variable)) {
				solver.add(variable);
			}
		}

		solver.addAll(types);

		solver.computeOrder();

		// The solver orders them so that each is translated after what it depends on.
		for (EObject object : solver.getObjects()) {
			if (object instanceof Variable variable) {
				transformVariable(entity, variable);
			} else if (object instanceof Typedef typedef) {
				Type type = instantiator.computeType(entity, typedef.getType());
				instantiator.putMapping(entity, typedef, type);
			}
		}
	}

}
