/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.CopyOf;
import com.neosyn.cg.internal.TransformerUtil;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.ValueUtil;
import java.math.BigInteger;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/**
 * This class defines a dataflow builder that inherits from the IR builder.
 * 
 */
public class ActorBuilder extends IrBuilder {

	private boolean ignoreWrites;

	protected Integer line;

	private Transition transition;

	/**
	 * Creates a builder that fills {@code actor}'s actions, resolving types through {@code instantiator}.
	 */
	public ActorBuilder(IInstantiator instantiator, Actor actor) {
		super(instantiator, actor);
	}

	/**
	 * Creates the body of the action associated with the given transition info. This method simply
	 * uses the transformer to visit the objects associated with the info's body.
	 * 
	 * @param info
	 *            transition info
	 */
	private void createBody() {
		// use the 'body' procedure
		setProcedure(transition.getAction().getBody());
		for (EObject object : transition.getBody()) {
			transformer.doSwitch(object);
		}
	}

	/**
	 * Creates the scheduler of the action associated with the given transition info.
	 * 
	 * @param info
	 *            transition info
	 */
	private void createScheduler() {
		// use the 'scheduler' procedure
		setProcedure(transition.getAction().getScheduler());

		// translate statements and condition
		ignoreWrites = true;
		Expression expr = null;
		List<EObject> objects = transition.getScheduler();
		int guardLine = 0;
		for (EObject object : objects) {
			// translate object
			EObject irObject = transformer.doSwitch(object);
			if (irObject instanceof Expression) {
				expr = translateCondition(expr, (Expression) irObject);
				// the source line of the first condition this action waits on: the generated `if (...)`
				// is printed with it (`// line N`), not with the line of the first statement of the body
				if (guardLine == 0) {
					guardLine = sourceLine(object);
				}
			}
		}
		ignoreWrites = false;

		// adds a return if the expression is not null
		if (expr == null) {
			expr = ir.createExprBool(true);
		}
		InstReturn guardReturn = ir.createInstReturn(expr);
		guardReturn.setLineNumber(guardLine);
		add(guardReturn);
		// NOTE: scheduler procedures intentionally contain InstStore to state
		// variables. This is the compilation strategy for within-cycle data
		// dependencies between sibling if-guards. See
		// .claude/SCHEDULER_LEAK_INVESTIGATION.md.
	}

	final Actor getActor() {
		return (Actor) entity;
	}

	/**
	 * Returns the IR port that corresponds to the given variable reference.
	 * 
	 * @param ref
	 *            a variable reference
	 * @return an IR port
	 */
	public Port getPort(VarRef ref) {
		return instantiator.getPort(entity, ref);
	}

	/**
	 * Returns true if writes should be ignored, which is the case when translating the scheduler.
	 * 
	 * @return whether writes are ignored
	 */
	public boolean ignoreWrites() {
		return ignoreWrites;
	}

	private Expression translateCondition(Expression expr, Expression condition) {
		// assign to new 'cond' variable
		Var condVar = createLocal(0, ir.createTypeBool(), "cond");
		add(ir.createInstAssign(condVar, condition));
		Expression cond = ir.createExprVar(condVar);

		if (expr == null) {
			return cond;
		} else {
			return ir.createExprBinary(expr, OpBinary.LOGIC_AND, cond);
		}
	}

	/**
	 * The source line of {@code object}. A condition the scheduler built (`!c`, `a && c`) is a copy with no
	 * node of its own: take the line of the first part that is a copy of something written in the source.
	 */
	private static int sourceLine(EObject object) {
		EObject original = CopyOf.getOriginal(object);
		if (NodeModelUtils.getNode(original) != null) {
			return TransformerUtil.getStartLine(original);
		}
		for (java.util.Iterator<EObject> it = object.eAllContents(); it.hasNext();) {
			original = CopyOf.getOriginal(it.next());
			if (NodeModelUtils.getNode(original) != null) {
				return TransformerUtil.getStartLine(original);
			}
		}
		return 0;
	}

	final void updateLineInfo(int lineNumber) {
		if (line == null) {
			transition.getLines().add(lineNumber);
		} else {
			transition.getLines().add(line);
		}
	}

	/**
	 * Visits the given transition and creates the IR of the action associated with it.
	 * 
	 * @param transition
	 *            a transition
	 */
	public void visitTransition(Transition transition) {
		this.transition = transition;

		createScheduler();
		createBody();

		transition.getBody().clear();
		transition.getScheduler().clear();
	}

	/**
	 * The index-ordered element ports of an array port reference, or null if
	 * {@code ref} is not an array port. See InstantiatorImpl#getArrayPortElements.
	 */
	public List<Port> getArrayPortElements(VarRef ref) {
		return instantiator.getArrayPortElements(entity, ref);
	}

	/**
	 * Resolves one element of an array port. {@code index} is evaluated as a
	 * constant -- a port index selects a physical port, so it cannot depend on
	 * run-time state. Returns null if {@code ref} is not an array port; throws
	 * if it is one and the index is out of range.
	 */
	public Port getArrayPortElement(VarRef ref, CgExpression index) {
		List<Port> elements = getArrayPortElements(ref);
		if (elements == null) {
			return null;
		}
		// evaluateInt returns -1 for anything it cannot fold rather than throwing, so a
		// non-constant index must be detected BEFORE the range check -- otherwise `W[i]`
		// reports "index -1 is out of range", which names neither the index nor the real
		// problem. Measured: that is exactly what the first version of this did.
		Object value = instantiator.evaluate(entity, index);
		if (!ValueUtil.isInt(value)) {
			throw new RuntimeException("Port index for array port '"
					+ ref.getVariable().getName() + "' must be a constant -- it selects a "
					+ "physical port, so it cannot depend on run-time state. Use a literal, "
					+ "a `const`, or an `if` over the elements.");
		}
		int i = ((BigInteger) value).intValue();
		if (i < 0 || i >= elements.size()) {
			throw new RuntimeException("Port index " + i + " is out of range for array port '"
					+ ref.getVariable().getName() + "' (declared with " + elements.size()
					+ " element" + (elements.size() == 1 ? "" : "s") + ", so the last valid "
					+ "index is " + (elements.size() - 1) + ")");
		}
		return elements.get(i);
	}
}
