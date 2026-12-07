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
import static com.neosyn.cg.CgConstants.PROP_LAST;
import static com.neosyn.cg.CgConstants.PROP_READ;
import static com.neosyn.cg.CgConstants.PROP_READY;
import static com.neosyn.cg.validation.IssueCodes.ERR_FRAMED_MISUSE;
import static com.neosyn.cg.validation.IssueCodes.ERR_LOCAL_NOT_INITIALIZED;
import static com.neosyn.cg.validation.IssueCodes.ERR_MULTIPLE_READS;
import static com.neosyn.cg.validation.IssueCodes.ERR_NO_SIDE_EFFECTS;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_DIRECTION;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_INDEX;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_PROPERTY;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_WITHOUT_READ;
import static com.neosyn.cg.validation.IssueCodes.ERR_WRITE_NOT_PORT;
import static com.neosyn.cg.validation.IssueCodes.WARN_CROSS_INSTANCE_STATE_ACCESS;
import static com.neosyn.models.util.SwitchUtil.check;
import static org.eclipse.xtext.validation.CheckType.NORMAL;

import java.util.List;

import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.validation.AbstractDeclarativeValidator;
import org.eclipse.xtext.validation.Check;
import org.eclipse.xtext.validation.EValidatorRegistrar;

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
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.util.Executable;

/**
 * This class defines a validator for Cx expressions.
 * 
 */
public class ExpressionValidator extends AbstractDeclarativeValidator {

	/**
	 * This class defines a visitor that returns true when a function called is not constant.
	 * 
	 */
	private static class ConstantCallSwitch extends BoolCxSwitch {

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

	@Check
	public void checkBreak(com.neosyn.cg.cg.StatementBreak stmt) {
		// A case's own closing `break` never gets here: the grammar consumes it (CaseBody). One
		// that does sits inside a block of a case, and after the switch is lowered to if/else it
		// would break the enclosing LOOP, or nothing -- so it is refused, nearest construct first.
		for (org.eclipse.emf.ecore.EObject c = stmt.eContainer(); c != null; c = c.eContainer()) {
			if (c instanceof StatementLoop) {
				return;
			}
			if (isSwitchCase(c)) {
				error("A `break` leaves a `switch` only as the LAST statement of its case; this one is"
						+ " inside a nested block of the case. C\u23DA cases never fall through, so the"
						+ " case needs no early exit: put the rest of the case in an `else`.", stmt, null,
						com.neosyn.cg.validation.IssueCodes.ERR_SWITCH);
				return;
			}
		}
		error("'break' can only appear inside a loop", stmt, null,
				com.neosyn.cg.validation.IssueCodes.ERR_LOOP_CTRL_OUTSIDE_LOOP);
	}

	private static boolean isSwitchCase(org.eclipse.emf.ecore.EObject c) {
		return c instanceof Branch && c.eContainer() instanceof com.neosyn.cg.cg.StatementIf
				&& ((com.neosyn.cg.cg.StatementIf) c.eContainer()).getSelector() != null;
	}

	/** Redesign #4: `switch` takes a plain variable and holds at least one `case`. */
	@Check
	public void checkSwitch(com.neosyn.cg.cg.StatementIf stmt) {
		CgExpression selector = stmt.getSelector();
		if (selector == null) {
			return;
		}
		// The selector is copied into every case's condition (CgLinker), so it must read the same
		// value each time and have no effect: a port read or a call would happen once per case.
		if (selector instanceof ExpressionVariable) {
			ExpressionVariable var = (ExpressionVariable) selector;
			com.neosyn.cg.cg.Variable v = var.getSource() == null ? null : var.getSource().getVariable();
			if (v != null && (CgUtil.isPort(v) || CgUtil.isFunction(v) || !var.getParameters().isEmpty())) {
				error("`switch` takes a variable, as in `switch (state)`: read the port or call the"
						+ " function into a local first -- `u8 b = din.read(); switch (b) { ... }`.", stmt,
						Literals.STATEMENT_IF__SELECTOR, com.neosyn.cg.validation.IssueCodes.ERR_SWITCH);
			}
		} else {
			error("`switch` takes a variable, as in `switch (state)`: put the expression in a local"
					+ " first -- `u8 k = a + b; switch (k) { ... }`.", stmt, Literals.STATEMENT_IF__SELECTOR,
					com.neosyn.cg.validation.IssueCodes.ERR_SWITCH);
		}
		if (stmt.getBranches().stream().allMatch(b -> b.getLabels().isEmpty())) {
			error("A `switch` needs at least one `case`.", stmt, Literals.STATEMENT_IF__SELECTOR,
					com.neosyn.cg.validation.IssueCodes.ERR_SWITCH);
		}
	}

	@Check
	public void checkContinue(com.neosyn.cg.cg.StatementContinue stmt) {
		if (!isInsideLoop(stmt)) {
			error("'continue' can only appear inside a loop", stmt, null,
					com.neosyn.cg.validation.IssueCodes.ERR_LOOP_CTRL_OUTSIDE_LOOP);
		}
	}

	/** Walks the containment chain for an enclosing {@code for}/{@code while} loop. */
	private static boolean isInsideLoop(org.eclipse.emf.ecore.EObject stmt) {
		for (org.eclipse.emf.ecore.EObject c = stmt.eContainer(); c != null; c = c.eContainer()) {
			if (c instanceof StatementLoop) {
				return true;
			}
		}
		return false;
	}

	@Check
	public void checkCondition(Branch stmt) {
		checkFunctionCalls(stmt.getCondition());
	}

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
					java.util.List<Port> elements =
							instantiator.getArrayPortElements(entity, expr.getSource());
					if (elements != null) {
						checkArrayPortIndex(expr, elements);
					}
				}
			});
		}
	}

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
	 *
	 * @param expr
	 *            an expression variable
	 */
	private void checkPortExpression(ExpressionVariable expr, Port port) {
		checkPortProperty(expr, port);

		// A scalar port is not indexable. An ARRAY port never reaches here (it has no
		// single IR port); checkArrayPortIndex handles that case and then calls
		// checkPortProperty itself, so the direction rules apply to both.
		if (!expr.getIndexes().isEmpty()) {
			error("Port error: an input port cannot be used with indexes", expr, null, ERR_PORT_INDEX);
		}
	}

	/**
	 * The direction / interface rules for a port property, shared by scalar ports and by the
	 * ELEMENT of an array port. Split out because array ports do not reach
	 * {@link #checkPortExpression}: without this they silently escaped every rule here, and
	 * `y[1].write(y[0].read())` -- reading an OUTPUT port -- compiled clean.
	 */
	/**
	 * True when the port that {@code expr} names (through the same instance path) is used with
	 * {@code .read()} or {@code .available()} somewhere in the task that contains {@code expr}.
	 */
	private static boolean isReadOrTestedInTask(ExpressionVariable expr) {
		Task task = EcoreUtil2.getContainerOfType(expr, Task.class);
		VarRef ref = expr.getSource();
		if (task == null || ref == null || ref.getVariable() == null) {
			return true; // cannot tell: do not refuse
		}
		for (ExpressionVariable other : EcoreUtil2.getAllContentsOfType(task, ExpressionVariable.class)) {
			String p = other.getPropertyName();
			if (!PROP_READ.equals(p) && !PROP_AVAILABLE.equals(p)) {
				continue;
			}
			// `x.read()` is ONE VarRef whose objects are [x, <fabricated `read`>] (CgLinkingService
			// .linkObjects), so the bare reference's path [x] -- or [demux, falling] -- is a PREFIX
			// of it, never equal to it (r79b: whole-list equality matched nothing).
			VarRef o = other.getSource();
			int n = ref.getObjects().size();
			if (o != null && o.getObjects().size() >= n && o.getObjects().subList(0, n).equals(ref.getObjects())) {
				return true;
			}
		}
		return false;
	}

	/** The port method {@code name} is a typo of (at most 2 edits away), or null. */
	private static String nearestPortMethod(String name) {
		String best = null;
		int bestDistance = 3;
		for (String m : new String[] { PROP_READ, PROP_AVAILABLE, PROP_LAST, PROP_READY, "write" }) {
			int d = editDistance(name.toLowerCase(), m);
			if (d < bestDistance) {
				best = m;
				bestDistance = d;
			}
		}
		return best;
	}

	private static int editDistance(String a, String b) {
		int[] prev = new int[b.length() + 1];
		int[] cur = new int[b.length() + 1];
		for (int j = 0; j <= b.length(); j++) {
			prev[j] = j;
		}
		for (int i = 1; i <= a.length(); i++) {
			cur[0] = i;
			for (int j = 1; j <= b.length(); j++) {
				int sub = prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
				cur[j] = Math.min(sub, Math.min(prev[j] + 1, cur[j - 1] + 1));
			}
			int[] t = prev;
			prev = cur;
			cur = t;
		}
		return prev[b.length()];
	}

	private void checkPortProperty(ExpressionVariable expr, Port port) {
		String prop = expr.getPropertyName();
		InterfaceType iface = port.getInterface();
		if (prop != null && !PROP_AVAILABLE.equals(prop) && !PROP_READ.equals(prop) && !PROP_LAST.equals(prop)
				&& !PROP_READY.equals(prop)) {
			// TRAPS T204 (repair F4): CgLinkingService fabricates a property for ANY unresolved name after a
			// port, and nothing here knew `get`, so `y.write(x.get())` compiled clean -- as a read of x.
			String near = nearestPortMethod(prop);
			error("Port error: '" + port.getName() + "' has no '" + prop + "'"
					+ (near == null ? "" : " -- did you mean '" + near + "()'?")
					+ ": a port offers read() and, on a push or stream input, available(); last() on a framed "
					+ "input; ready() on a ready output; an output is written with write(value)",
					expr, null, ERR_PORT_PROPERTY);
			return;
		}
		if (PROP_AVAILABLE.equals(prop)) {
			if (port.getDirection() == Direction.OUTPUT || !iface.isSync()) {
				error("Port error: '" + PROP_AVAILABLE
						+ "' can only be used on 'sync' and 'ready' input ports", expr, null, ERR_PORT_PROPERTY);
			}
		} else if (PROP_READ.equals(prop)) {
			if (port.getDirection() == Direction.OUTPUT) {
				error("Port error: '" + PROP_READ + "' can only be used on input ports: '"
						+ port.getName() + "' is an output, so this task writes it and never reads it",
						expr, null, ERR_PORT_DIRECTION);
			}
		} else if (PROP_LAST.equals(prop)) {
			Variable variable = expr.getSource() == null ? null : expr.getSource().getVariable();
			if (port.getDirection() == Direction.OUTPUT || variable == null || !CgUtil.isFramed(variable)) {
				error("Port error: '" + PROP_LAST + "' can only be used on a 'framed' input port"
						+ " (declare it `in framed ...`)", expr, null, ERR_FRAMED_MISUSE);
			}
		} else if (PROP_READY.equals(prop)) {
			if (port.getDirection() == Direction.INPUT || !iface.isSyncReady()) {
				error("Port error: '" + PROP_READY + "' can only be used on 'ready' output ports",
						expr, null, ERR_PORT_PROPERTY);
			}
		} else if (port.getDirection() == Direction.OUTPUT) {
			if (prop == null && expr.eContainer() instanceof StatementAssign
					&& ((StatementAssign) expr.eContainer()).getTarget() == expr
					&& ((StatementAssign) expr.eContainer()).getOp() != null) {
				// the TARGET of an assignment: StructuralValidator.checkAssign decides -- legal for `=` on a
				// bare output (its write, decision 11-10), else one message saying what to write instead
				return;
			}
			error("Port error: an output port can only be accessed with write", expr, null,
					com.neosyn.cg.validation.IssueCodes.ERR_PORT_ASSIGNED);
		} else if (prop == null && iface.isSync() && !isReadOrTestedInTask(expr)) {
			// TRAPS T214: `acc + x` on a push input that the task never reads. The simulator treated
			// it as a read and waited for the input; the generated Verilog dropped the `x_valid` guard
			// and used the data wires on every clock. Bare (wire) inputs are read by name, and stay
			// allowed. So does a bare use of a port the task ALSO reads or tests (`din.read(); ...
			// din ^ k` in AES AddRoundKey, `demux.falling` next to `demux.falling.available()` in
			// RGMII): there the bare name is the value just read, and the shipped cores rely on it
			// (r79 measured all four sites).
			String name = expr.getSource().getVariable() == null ? "x"
					: expr.getSource().getVariable().getName();
			error("Port error: '" + name + "' is a " + (iface.isSyncReady() ? "stream" : "push") + " input: read it with '"
					+ name + ".read()' -- a bare '" + name + "' is not a read, and the generated"
					+ " hardware would not wait for a value", expr, null, ERR_PORT_WITHOUT_READ);
		}

		if (!expr.getParameters().isEmpty()) {
			error("Port error: the '" + prop + "' function does not accept arguments", expr, null,
					ERR_PORT_PROPERTY);
		}
	}

	/**
	 * Checks the index of an array port reference in the EDITOR. The same rules are enforced
	 * again in the lowering, which is what actually protects the `generate-ir` CLI path --
	 * checks like this one do not fire there (TRAPS T69). Duplicated deliberately: this one
	 * carries a squiggle and a file:line, the lowering one carries the guarantee.
	 */
	private void checkArrayPortIndex(ExpressionVariable expr, List<Port> elements) {
		Variable portVar = expr.getSource().getVariable();
		String name = portVar == null ? "?" : portVar.getName();
		if (expr.getIndexes().isEmpty()) {
			error("Port error: '" + name + "' is an array port and must be indexed to select "
					+ "one element, for example '" + name + "[0].read()'", expr, null, ERR_PORT_INDEX);
			return;
		}
		if (expr.getIndexes().size() > 1) {
			error("Port error: an array port takes exactly one index", expr, null, ERR_PORT_INDEX);
			return;
		}
		// The index is read straight off the AST rather than folded through the
		// instantiator, so a validator does no constant evaluation and cannot drag the
		// instantiator's machinery into the editor path. That covers the literal case
		// only -- the one worth a squiggle. A `const` index is left to the lowering,
		// which owns the verdict on every path anyway.
		//
		// (An earlier version called evaluate() here and I blamed it for the
		// `warning: Error executing EValidator` that array ports produced. That was
		// WRONG: removing it changed nothing. The real cause was Typer.caseVarRef
		// falling into printError -- whose Eclipse marker API the CLI does not carry --
		// because getPort() returns null for an array port. Fixed there.)
		com.neosyn.cg.cg.CgExpression index = expr.getIndexes().get(0);
		if (!(index instanceof com.neosyn.cg.cg.ExpressionInteger)) {
			return;
		}
		java.math.BigInteger literal = ((com.neosyn.cg.cg.ExpressionInteger) index).getValue();
		if (literal == null) {
			return;
		}
		int i = literal.intValue();
		if (i < 0 || i >= elements.size()) {
			error("Port error: index " + i + " is out of range for array port '" + name
					+ "' (declared with " + elements.size() + " element"
					+ (elements.size() == 1 ? "" : "s") + ", so the last valid index is "
					+ (elements.size() - 1) + ")", expr, null, ERR_PORT_INDEX);
			return;
		}
		// The element is an ordinary port, so it obeys the ordinary direction rules.
		Port element = elements.get(i);
		if (element != null) {
			checkPortProperty(expr, element);
		}
	}

	@Check(NORMAL)
	public void checkWrite(StatementWrite stmt) {
		Variable variable = stmt.getPort().getVariable();
		if (CgUtil.isPort(variable)) {
			// TRAPS T58: the frame boundary goes with the value on a framed stream, and only there.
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
	 * TRAPS T58: a struct port fans out to one port per field, and reading or writing its frame
	 * boundary as a whole is not lowered yet. Refused, rather than generated with `last` on one field.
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

	@Override
	public void register(EValidatorRegistrar registrar) {
		// do nothing: packages are already registered by CgJavaValidator
	}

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

		// A struct field write (`p.lo = ...`) initializes the base struct local
		// `p` — getVariable() resolves a multi-segment ref to the field, not the
		// base, so mark the base explicitly. Enables Tier 2.1 whole-struct
		// reads/copies of a field-initialized struct.
		if (ref.getObjects().size() >= 2) {
			Named base = ref.getObjects().get(0);
			if (base instanceof Variable && CgUtil.isLocal((Variable) base)) {
				setInitialized((Variable) base);
			}
		}
	}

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
