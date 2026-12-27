/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.CgConstants.PROP_AVAILABLE;
import static com.neosyn.cg.CgConstants.PROP_LAST;
import static com.neosyn.cg.CgConstants.PROP_READY;
import static com.neosyn.cg.internal.TransformerUtil.getStartLine;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgFactory;
import com.neosyn.cg.cg.Enter;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Leave;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementGoto;
import com.neosyn.cg.cg.StatementIdle;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Goto;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Var;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;

/**
 * This class transforms AST statements into IR instructions and/or nodes at the actor level.
 * 
 */
public class ActorTransformer extends FunctionTransformer {

	private Deque<Integer> lines;

	/**
	 * Creates a new actor transformer with the given actor.
	 * 
	 * @param actor
	 *            actor
	 */
	public ActorTransformer(IInstantiator instantiator, Actor actor) {
		super(new ActorBuilder(instantiator, actor));
		lines = new ArrayDeque<>();
	}

	@Override
	public EObject caseEnter(Enter enter) {
		Variable function = enter.getFunction().getVariable();
		int lineNumber = enter.getLineNumber();
		getBuilder().updateLineInfo(lineNumber);

		// all transitions will now correspond to this line
		if (getBuilder().line == null) {
			getBuilder().line = lineNumber;
		} else {
			lines.addFirst(getBuilder().line);
		}

		// transform arguments
		List<CgExpression> arguments = enter.getParameters();
		Iterator<CgExpression> it = arguments.iterator();
		for (Variable variable : function.getParameters()) {
			Var var = builder.transformLocal(variable);
			builder.getProcedure().getLocals().add(var);
			// A parameter is a local declaration too: the scheduler copies the call into each
			// branch's transition after a multi-cycle `if`, each copy makes its own Var, and only
			// the copy a later state reads is promoted to a register. Without this note the other
			// copy stayed local and that path never stored the argument (a declared local
			// has the same defect).
			builder.noteDeclaration(variable, var);

			CgExpression value = it.next();
			builder.storeExpr(getBuilder().line, var, null, value);
		}

		// no need to include void function
		// this has been done by the cycle scheduler
		return null;
	}

	/**
	 * A call statement `f(a);` of a void function in an `if` that is translated whole
	 * (IfSimpleSwitch.isInlinable). The scheduler has not expanded it into Enter / body / Leave, so
	 * do what it does for a call it meets -- bind the arguments, translate the body, restore the
	 * line -- right here. Without this the statement is a target-only assignment, which translates
	 * To nothing.
	 */
	@Override
	public EObject caseStatementAssign(StatementAssign assign) {
		ExpressionVariable call = assign.getTarget();
		if (assign.getOp() == null && assign.getValue() == null && call != null && call.getSource() != null
				&& CgUtil.isFunctionNotConstant(call.getSource().getVariable())) {
			hookBefore(assign);
			Enter enter = CgFactory.eINSTANCE.createEnter();
			enter.setFunction(call.getSource());
			enter.setLineNumber(getStartLine(assign));
			enter.getParameters().addAll(call.getParameters());
			caseEnter(enter);
			doSwitch(call.getSource().getVariable().getBody());
			caseLeave(CgFactory.eINSTANCE.createLeave());
			return null;
		}
		return super.caseStatementAssign(assign);
	}

	@Override
	public Expression caseExpressionVariable(ExpressionVariable expression) {
		VarRef ref = expression.getSource();
		Variable variable = ref.getVariable();
		if (!CgUtil.isPort(variable)) {
			return super.caseExpressionVariable(expression);
		}

		int lineNumber = getStartLine(expression);

		// translate expression to load from port. An ARRAY port reference (`W[0].read()`)
		// selects one element port; the index is a constant, since it picks a physical port.
		Port port;
		if (!expression.getIndexes().isEmpty()
				&& getBuilder().getArrayPortElements(ref) != null) {
			port = getBuilder().getArrayPortElement(ref, expression.getIndexes().get(0));
		} else {
			port = getBuilder().getPort(ref);
		}
		if (port == null) {
			if (getBuilder().getArrayPortElements(ref) != null) {
				throw new RuntimeException("Array port '" + variable.getName() + "' must be "
						+ "indexed to select one element, for example '" + variable.getName()
						+ "[0].read()'");
			}
			throw new RuntimeException("Port not found for variable: " + variable.getName()
				+ " (ref objects: " + ref.getObjects().size() + ")");
		}
		String prop = expression.getPropertyName();
		Var source;
		Var target;
		// name the local after the ELEMENT port, not the array: reading W[0] and W[1] in one
		// action would otherwise ask for two locals of the same name.
		String baseName = port.getName();
		if (PROP_READY.equals(prop) && !port.getAdditionalOutputs().isEmpty()) {
			// `out.ready` means "a write now will not wait": the consumer takes the value
			// this clock OR no value is presented (`ready || !valid`) -- the slot test every backend
			// already gates a write with. The raw `ready` alone deadlocks a consumer whose ready
			// follows its valid (GHDL/iverilog got 0 of 16) and in the simulator never saw the empty
			// slot (11 of 16).
			Var ready = builder.createLocal(lineNumber, ir.createTypeBool(), "is_" + baseName + "_ready");
			builder.add(ir.createInstLoad(lineNumber, ready, port.getAdditionalInputs().get(0)));
			Var valid = builder.createLocal(lineNumber, ir.createTypeBool(), "is_" + baseName + "_valid");
			builder.add(ir.createInstLoad(lineNumber, valid, port.getAdditionalOutputs().get(0)));
			return ir.or(ir.createExprVar(ready), ir.not(valid));
		}
		if (PROP_AVAILABLE.equals(prop) || PROP_READY.equals(prop)) {
			source = port.getAdditionalInputs().get(0);

			String targetName = "is_" + baseName + "_" + prop;
			target = builder.createLocal(lineNumber, ir.createTypeBool(), targetName);
		} else if (PROP_LAST.equals(prop)) {
			// The frame boundary of a framed input, a wire that travels with the data
			// (AXI-Stream TLAST) -- read in the cycle of the read, it belongs to the value read.
			source = port.getLast();
			if (source == null) {
				throw new RuntimeException("'" + variable.getName() + ".last' needs a framed input port"
						+ " (declare it `in framed ...`)");
			}
			target = builder.createLocal(lineNumber, ir.createTypeBool(), "is_" + baseName + "_" + prop);
		} else {
			source = port;
			target = builder.createLocal(lineNumber, port.getType(), baseName);
		}

		builder.add(ir.createInstLoad(lineNumber, target, source));
		return ir.createExprVar(target);
	}

	@Override
	public EObject caseLeave(Leave leave) {
		// restore previous line behavior
		getBuilder().line = lines.pollFirst();
		return null;
	}

	@Override
	public EObject caseStatementGoto(StatementGoto stmt) {
		Goto gotoInstr = DpnFactory.eINSTANCE.createGoto();
		gotoInstr.setTarget(stmt.getTarget());
		builder.add(gotoInstr);

		return null;
	}

	@Override
	public EObject caseStatementIdle(StatementIdle idle) {
		hookBefore(idle);
		return null;
	}

	@Override
	public EObject caseStatementWrite(StatementWrite write) {
		// check if this write should be ignored (if it is translated as part of the scheduler)
		if (getBuilder().ignoreWrites()) {
			return null;
		}

		hookBefore(write);

		// Tier 2.2: writing a whole struct to a struct port lowers field-wise.
		Map<String, Port> portFields = builder.getStructPortFields(write.getPort());
		if (portFields != null) {
			Variable srcVar = IrBuilder.asWholeStructValue(write.getValue());
			Struct struct = srcVar != null ? IrBuilder.asStructType(srcVar) : null;
			if (struct != null) {
				builder.storeStructToPort(getStartLine(write), portFields, srcVar, struct);
				return null;
			}
		}

		// An array port write (`y[0].write(v)`) selects one element port. The index is a
		// constant: it picks a physical port, so it cannot depend on run-time state.
		Port port;
		if (!write.getIndexes().isEmpty()) {
			port = getBuilder().getArrayPortElement(write.getPort(), write.getIndexes().get(0));
		} else {
			port = getBuilder().getPort(write.getPort());
		}
		if (port == null) {
			if (getBuilder().getArrayPortElements(write.getPort()) != null) {
				throw new RuntimeException("Array port '"
					+ write.getPort().getVariable().getName() + "' must be indexed to select "
					+ "one element, for example '"
					+ write.getPort().getVariable().getName() + "[0].write(v)'");
			}
			VarRef writePort = write.getPort();
			String portDesc = writePort != null && writePort.getObjects() != null && !writePort.getObjects().isEmpty()
					? writePort.getObjects().get(writePort.getObjects().size() - 1).getName()
					: "unknown";
			throw new RuntimeException("Port not found for write: " + portDesc);
		}
		Expression expr = builder.transformExpr(write.getValue(), port.getType());
		// `write(v, last)` on a framed port -- the boundary is the second argument
		Expression last = write.getLast() == null ? null
				: builder.transformExpr(write.getLast(), ir.createTypeBool());
		InstStore store = ir.createInstStore(getStartLine(write), port, expr);
		builder.add(store);

		// for additional output signals: the handshake is raised; the frame boundary, if the port
		// carries one, gets the written flag (never a constant true: that would end every frame)
		for (Var signal : port.getAdditionalOutputs()) {
			Expression value;
			if (signal == port.getLast()) {
				value = last != null ? last : ir.createExprBool(false);
			} else {
				value = ir.createExprBool(true);
			}
			store = ir.createInstStore(getStartLine(write), signal, value);
			builder.add(store);
		}

		return null;
	}

	private ActorBuilder getBuilder() {
		return (ActorBuilder) builder;
	}

	@Override
	protected void hookBefore(EObject object) {
		int lineNumber = getStartLine(object);
		getBuilder().updateLineInfo(lineNumber);
	}

	/** The IR Vars made for each local declaration -- see {@code IrBuilder.getDeclarationCopies}. */
	public Collection<List<Var>> getDeclarationCopies() {
		return builder.getDeclarationCopies();
	}

	/**
	 * Translates the code of every transition of the actor's FSM into IR.
	 */
	public void visit() {
		ActorBuilder builder = getBuilder();
		FSM fsm = builder.getActor().getFsm();
		for (Transition transition : fsm.getTransitions()) {
			builder.visitTransition(transition);
		}
	}

}
