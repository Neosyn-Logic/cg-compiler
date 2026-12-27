/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.CgConstants.PROP_AVAILABLE;
import static com.neosyn.cg.CgConstants.PROP_READ;
import static com.neosyn.cg.validation.IssueCodes.ERR_FRAMED_MISUSE;
import static com.neosyn.cg.validation.IssueCodes.ERR_LOCAL_NOT_INITIALIZED;
import static com.neosyn.cg.validation.IssueCodes.ERR_LOOP_CTRL_OUTSIDE_LOOP;
import static com.neosyn.cg.validation.IssueCodes.ERR_MULTIPLE_READS;
import static com.neosyn.cg.validation.IssueCodes.ERR_NO_SIDE_EFFECTS;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_DIRECTION;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_INDEX;
import static com.neosyn.cg.validation.IssueCodes.ERR_SWITCH;
import static com.neosyn.cg.validation.IssueCodes.ERR_WRITE_NOT_PORT;
import static com.neosyn.cg.validation.IssueCodes.WARN_CROSS_INSTANCE_STATE_ACCESS;
import static com.neosyn.models.util.SwitchUtil.check;
import static org.eclipse.xtext.validation.CheckType.NORMAL;

import com.google.common.collect.LinkedHashMultiset;
import com.google.common.collect.Multiset;
import com.google.common.collect.Multiset.Entry;
import com.google.inject.Inject;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementBreak;
import com.neosyn.cg.cg.StatementContinue;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.services.BoolCxSwitch;
import com.neosyn.models.dpn.Direction;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.util.Executable;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.validation.AbstractDeclarativeValidator;
import org.eclipse.xtext.validation.Check;
import org.eclipse.xtext.validation.EValidatorRegistrar;

/**
 * Validator for C⏚ expressions: port reads and writes, loop control, {@code switch} selectors and
 * local-variable initialisation.
 */
public class ExpressionValidator extends AbstractDeclarativeValidator {

	/** Visitor that returns true when a function called is not constant. */
	private static final class ConstantCallSwitch extends BoolCxSwitch {

		@Override
		public Boolean caseExpressionVariable(ExpressionVariable expr) {
			Variable variable = expr.getSource().getVariable();
			if (CgUtil.isFunctionNotConstant(variable)) {
				return true;
			}

			return super.caseExpressionVariable(expr);
		}

	}

	@Inject
	private IInstantiator instantiator;

	/** A {@code break} must leave a loop, or be the last statement of its {@code switch} case. */
	@Check
	public void checkBreak(StatementBreak stmt) {
		// A case's own closing `break` never gets here: the grammar consumes it (CaseBody). One
		// that does sits inside a block of a case, and after the switch is lowered to if/else it
		// would break the enclosing LOOP, or nothing -- so it is refused, nearest construct first.
		for (EObject c = stmt.eContainer(); c != null; c = c.eContainer()) {
			if (c instanceof StatementLoop) {
				return;
			}
			if (isSwitchCase(c)) {
				error("A `break` leaves a `switch` only as the LAST statement of its case; this one is"
						+ " inside a nested block of the case. C⏚ cases never fall through, so the"
						+ " case needs no early exit: put the rest of the case in an `else`.", stmt, null,
						ERR_SWITCH);
				return;
			}
		}
		error("'break' can only appear inside a loop", stmt, null,
				ERR_LOOP_CTRL_OUTSIDE_LOOP);
	}

	private static boolean isSwitchCase(EObject c) {
		return c instanceof Branch && c.eContainer() instanceof StatementIf
				&& ((StatementIf) c.eContainer()).getSelector() != null;
	}

	/** A `switch` takes a plain variable and holds at least one `case`. */
	@Check
	public void checkSwitch(StatementIf stmt) {
		CgExpression selector = stmt.getSelector();
		if (selector == null) {
			return;
		}
		// The selector is copied into every case's condition (CgLinker), so it must read the same
		// value each time and have no effect: a port read or a call would happen once per case.
		if (selector instanceof ExpressionVariable) {
			ExpressionVariable var = (ExpressionVariable) selector;
			Variable v = var.getSource() == null ? null : var.getSource().getVariable();
			boolean hasEffectWhenRead = v != null
					&& (CgUtil.isPort(v) || CgUtil.isFunction(v) || !var.getParameters().isEmpty());
			if (hasEffectWhenRead) {
				error("`switch` takes a variable, as in `switch (state)`: read the port or call the"
						+ " function into a local first -- `u8 b = din.read(); switch (b) { ... }`.", stmt,
						Literals.STATEMENT_IF__SELECTOR, ERR_SWITCH);
			}
		} else {
			error("`switch` takes a variable, as in `switch (state)`: put the expression in a local"
					+ " first -- `u8 k = a + b; switch (k) { ... }`.", stmt, Literals.STATEMENT_IF__SELECTOR,
					ERR_SWITCH);
		}
		if (stmt.getBranches().stream().allMatch(b -> b.getLabels().isEmpty())) {
			error("A `switch` needs at least one `case`.", stmt, Literals.STATEMENT_IF__SELECTOR,
					ERR_SWITCH);
		}
	}

	/** A {@code continue} must sit inside a loop. */
	@Check
	public void checkContinue(StatementContinue stmt) {
		if (!isInsideLoop(stmt)) {
			error("'continue' can only appear inside a loop", stmt, null,
					ERR_LOOP_CTRL_OUTSIDE_LOOP);
		}
	}

	/** Walks the containment chain for an enclosing {@code for}/{@code while} loop. */
	private static boolean isInsideLoop(EObject stmt) {
		for (EObject c = stmt.eContainer(); c != null; c = c.eContainer()) {
			if (c instanceof StatementLoop) {
				return true;
			}
		}
		return false;
	}

	/** A branch condition cannot call a function with side effects. */
	@Check
	public void checkCondition(Branch stmt) {
		checkFunctionCalls(stmt.getCondition());
	}

	/** A loop condition cannot call a function with side effects. */
	@Check
	public void checkCondition(StatementLoop stmt) {
		checkFunctionCalls(stmt.getCondition());
	}

	private void checkFunctionCalls(CgExpression condition) {
		if (check(new ConstantCallSwitch(), condition)) {
			error("Scheduling: this expression cannot call functions with side effects", condition,
					null, ERR_NO_SIDE_EFFECTS);
		}
	}

	/** A scalar local must be initialised before it is read. */
	@Check
	public void checkLocalVariableUse(ExpressionVariable expr) {
		Variable variable = expr.getSource().getVariable();
		if (!CgUtil.isLocal(variable)) {
			return;
		}

		boolean isArray = !variable.getDimensions().isEmpty();
		if (!isArray && !variable.isInitialized()) {
			error("The local variable '" + variable.getName() + "' may not have been initialized",
					expr, Literals.EXPRESSION_VARIABLE__SOURCE, ERR_LOCAL_NOT_INITIALIZED);
		}
	}

	/** An expression may read each port at most once. */
	@Check(NORMAL)
	public void checkMultipleReads(final CgExpression expr) {
		// Checks that there are at most one read per port in the expression. Otherwise indicate an
		// error.
		Task task = EcoreUtil2.getContainerOfType(expr, Task.class);
		if (task == null) {
			return;
		}

		instantiator.forEachMapping(task, new Executable<Entity>() {
			@Override
			public void exec(Entity entity) {
				Multiset<Port> portsRead = LinkedHashMultiset.create();
				Multiset<Port> portsAvailable = LinkedHashMultiset.create();
				computePortSets(entity, portsAvailable, portsRead, expr);

				boolean hasMultipleReads = false;
				for (Entry<Port> entry : portsRead.entrySet()) {
					hasMultipleReads |= entry.getCount() > 1;
				}

				if (hasMultipleReads) {
					error("Port error: cannot have more than one read per port in expression", expr,
							null, ERR_MULTIPLE_READS);
				}
			}
		});
	}

	/** A port reference must use the property its direction and interface allow. */
	@Check(NORMAL)
	public void checkPort(final ExpressionVariable expr) {
		Variable variable = expr.getSource().getVariable();
		if (CgUtil.isPort(variable)) {
			Task task = EcoreUtil2.getContainerOfType(expr, Task.class);
			if (task == null) {
				return;
			}

			// checks that the given reference to a port variable has the proper semantics.
			instantiator.forEachMapping(task, new Executable<Entity>() {
				@Override
				public void exec(Entity entity) {
					Port port = instantiator.getPort(entity, expr.getSource());
					if (port != null) {
						checkPortExpression(expr, port);
						return;
					}
					// An ARRAY port has no single IR port -- it fanned out to one per
					// element -- so getPort returns null and the check above would skip
					// it entirely. Validate the index against the elements instead.
					List<Port> elements = instantiator.getArrayPortElements(entity, expr.getSource());
					if (elements != null) {
						newPortPropertyChecker().checkArrayIndex(expr, elements);
					}
				}
			});
		}
	}

	/** Warns about reading another instance's state variable, which the simulation does not support. */
	@Check(NORMAL)
	public void checkCrossInstanceStateAccess(ExpressionVariable expr) {
		VarRef ref = expr.getSource();
		List<Named> objects = ref.getObjects();
		if (objects.size() < 2) {
			return;
		}

		// Check if first element is an instance and last element is a non-port variable
		Named first = objects.get(0);
		if (!(first instanceof Inst)) {
			return;
		}

		Variable variable = ref.getVariable();
		if (variable == null || CgUtil.isPort(variable)) {
			return;
		}

		// This is a cross-instance state variable access (e.g., bus.read_count)
		// Not supported in bytecode simulation - produces empty IR actions
		String instanceName = first.getName();
		String varName = variable.getName();
		warning("Cross-instance state variable access '" + instanceName + "." + varName
				+ "' is not supported in simulation. "
				+ "Use ports to communicate between instances instead.",
				expr, Literals.EXPRESSION_VARIABLE__SOURCE, WARN_CROSS_INSTANCE_STATE_ACCESS);
	}

	/**
	 * Checks the given expression that refers to an input port.
	 */
	private void checkPortExpression(ExpressionVariable expr, Port port) {
		newPortPropertyChecker().checkProperty(expr, port);

		// A scalar port is not indexable. An ARRAY port never reaches here (it has no
		// single IR port); checkArrayPortIndex handles that case and then checks the
		// property itself, so the direction rules apply to both.
		if (!expr.getIndexes().isEmpty()) {
			error("Port error: an input port cannot be used with indexes", expr, null, ERR_PORT_INDEX);
		}
	}

	private PortPropertyChecker newPortPropertyChecker() {
		return new PortPropertyChecker(getMessageAcceptor());
	}

	/** Only an output port can be written, and a framed port takes its frame boundary with every value. */
	@Check(NORMAL)
	public void checkWrite(StatementWrite stmt) {
		Variable variable = stmt.getPort().getVariable();
		if (CgUtil.isPort(variable)) {
			// The frame boundary goes with the value on a framed stream, and only there.
			boolean framed = CgUtil.isFramed(variable);
			if (stmt.getLast() != null && !framed) {
				error("Port error: write(value, last) needs a 'framed' output port"
						+ " (declare it `out framed ...`)", stmt, null, ERR_FRAMED_MISUSE);
			} else if (stmt.getLast() == null && framed) {
				error("Port error: '" + variable.getName() + "' is framed -- write its frame boundary"
						+ " with every value: " + variable.getName() + ".write(value, last)", stmt, null,
						ERR_FRAMED_MISUSE);
			}
			Task task = EcoreUtil2.getContainerOfType(stmt, Task.class);

			// checks that the given reference to a port variable has the proper semantics.
			instantiator.forEachMapping(task, new Executable<Entity>() {
				@Override
				public void exec(Entity entity) {
					Port port = instantiator.getPort(entity, stmt.getPort());
					if (port != null && port.getDirection() != Direction.OUTPUT) {
						error("Port error: '" + port.getName() + "' is an input port and cannot be"
								+ " written: only an output port has write() (the generated HDL would"
								+ " assign to an input)", stmt, null, ERR_PORT_DIRECTION);
					}
				}
			});
		} else {
			error("Port error: only ports can be written.", stmt, null, ERR_WRITE_NOT_PORT);
		}
	}

	/**
	 * A struct port fans out to one port per field, and reading or writing its frame boundary as a
	 * whole is not lowered yet. Refused, rather than generated with `last` on one field.
	 */
	@Check(NORMAL)
	public void checkFramedStructPort(Variable variable) {
		if (CgUtil.isPort(variable) && CgUtil.isFramed(variable)
				&& CgUtil.asStruct(CgUtil.getType(variable)) != null) {
			error("A struct port cannot be 'framed' yet (TRAPS T58): frame a scalar stream, or send the"
					+ " struct's fields over separate ports", variable, null, ERR_FRAMED_MISUSE);
		}
	}

	/**
	 * Computes the two port sets: one containing ports that are available, the other one containing
	 * ports that are read.
	 * 
	 * @param available
	 *            a set in which ports available are put
	 * @param read
	 *            a set in which ports read are put
	 * @param condition
	 *            the condition to visit
	 */
	public void computePortSets(Entity entity, Multiset<Port> available, Multiset<Port> read,
			CgExpression condition) {
		List<ExpressionVariable> exprs;
		if (condition == null) {
			return;
		}

		exprs = EcoreUtil2.eAllOfType(condition, ExpressionVariable.class);
		for (ExpressionVariable expr : exprs) {
			VarRef ref = expr.getSource();
			Variable variable = ref.getVariable();
			if (CgUtil.isPort(variable)) {
				Port port = instantiator.getPort(entity, ref);
				String prop = expr.getPropertyName();
				if (PROP_AVAILABLE.equals(prop)) {
					available.add(port);
				} else if (PROP_READ.equals(prop)) {
					read.add(port);
				}
			}
		}
	}

	/** Registers nothing: the packages are already registered by CgJavaValidator. */
	@Override
	public void register(EValidatorRegistrar registrar) {
		// Nothing to register.
	}

	/** Marks the assigned local, and the base of a struct field write, as initialised. */
	@Check
	public void setInitialized(StatementAssign stmt) {
		if (stmt.getValue() == null) {
			return;
		}
		VarRef ref = stmt.getTarget().getSource();
		Variable variable = ref.getVariable();

		// set variable as defined if the assignment has a value
		// MUST NOT USE variable.setDefined EVER BECAUSE IT WILL CLEAR THE INSTANTIATOR'S CACHE
		// don't use setInitialized(value != null)
		// because once a value has been defined, it must not be un-defined
		if (CgUtil.isLocal(variable)) {
			setInitialized(variable);
		}

		// A struct field write (`p.lo = ...`) initializes the base struct local `p`: getVariable()
		// resolves a multi-segment ref to the field, not the base, so mark the base explicitly. This
		// lets a whole-struct read or copy of a field-initialized struct pass.
		if (ref.getObjects().size() >= 2) {
			Named base = ref.getObjects().get(0);
			if (base instanceof Variable && CgUtil.isLocal((Variable) base)) {
				setInitialized((Variable) base);
			}
		}
	}

	/** Marks each declared local that has a value as initialised. */
	@Check
	public void setInitialized(StatementVariable stmt) {
		// set the 'defined' flag for each variable that has a value
		for (Variable variable : stmt.getVariables()) {
			if (variable.getValue() != null) {
				// MUST NOT USE variable.setDefined EVER
				setInitialized(variable);
			}
		}
	}

	/**
	 * Sets the 'initialized' field of variable to <code>true</code> without notifying adapters.
	 * Necessary so that resources stay cached.
	 * 
	 * @param variable
	 *            a variable
	 */
	private void setInitialized(Variable variable) {
		boolean deliver = variable.eDeliver();
		variable.eSetDeliver(false);
		variable.setInitialized(true);
		variable.eSetDeliver(deliver);
	}

}
