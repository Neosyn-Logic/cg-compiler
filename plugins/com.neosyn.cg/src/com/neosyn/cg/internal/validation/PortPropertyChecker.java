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
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_ASSIGNED;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_DIRECTION;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_INDEX;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_PROPERTY;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_WITHOUT_READ;
import static com.neosyn.cg.validation.IssueCodes.WARN_READ_NOT_SHORT_CIRCUITED;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.dpn.Direction;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * The direction and interface rules for a port reference ({@code p.read()}, {@code p.available()},
 * {@code p[i].write(..)}), shared by scalar ports and by the elements of an array port.
 *
 * <p>Array ports do not reach the scalar check: without the shared rules they silently escaped every
 * one of them, and {@code y[1].write(y[0].read())} (reading an OUTPUT port) compiled clean.
 */
class PortPropertyChecker extends Checker {

	/** Largest edit distance at which a method name is still offered as a "did you mean". */
	private static final int MAX_TYPO_DISTANCE = 2;

	/** The names a port offers, in the order the "did you mean" search tries them. */
	private static final String[] PORT_METHODS = { PROP_READ, PROP_AVAILABLE, PROP_LAST, PROP_READY, "write" };

	PortPropertyChecker(ValidationMessageAcceptor acceptor) {
		super(acceptor);
	}

	/** Checks the property used on a (scalar or array element) port against its direction and interface. */
	void checkProperty(ExpressionVariable expr, Port port) {
		String prop = expr.getPropertyName();

		// The linker fabricates a property for ANY unresolved name after a port, so a typo such as
		// `x.get()` would otherwise compile clean, as a plain read of x.
		if (prop != null && !isKnownProperty(prop)) {
			reportUnknownProperty(expr, port, prop);
			return;
		}

		checkDirectionAndInterface(expr, port, prop);

		if (!expr.getParameters().isEmpty()) {
			error("Port error: the '" + prop + "' function does not accept arguments", expr, null,
					ERR_PORT_PROPERTY);
		}
	}

	/**
	 * Checks the index of an array port reference in the editor. The same rules are enforced again in
	 * the lowering, which is what protects the {@code generate-ir} CLI path, where checks like this
	 * one do not fire. Duplicated deliberately: this one carries a squiggle and a file:line, the
	 * lowering one carries the guarantee.
	 */
	void checkArrayIndex(ExpressionVariable expr, List<Port> elements) {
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

		// The index is read straight off the AST rather than folded through the instantiator, so a
		// validator does no constant evaluation and cannot drag the instantiator's machinery into the
		// editor path. That covers the literal case only, the one worth a squiggle; a `const` index is
		// left to the lowering, which owns the verdict on every path anyway.
		CgExpression index = expr.getIndexes().get(0);
		if (!(index instanceof ExpressionInteger)) {
			return;
		}
		BigInteger literal = ((ExpressionInteger) index).getValue();
		if (literal == null) {
			return;
		}

		int position = literal.intValue();
		if (position < 0 || position >= elements.size()) {
			reportIndexOutOfRange(expr, name, position, elements.size());
			return;
		}

		// The element is an ordinary port, so it obeys the ordinary direction rules.
		Port element = elements.get(position);
		if (element != null) {
			checkProperty(expr, element);
		}
	}

	private void reportIndexOutOfRange(ExpressionVariable expr, String name, int position, int size) {
		String plural = size == 1 ? "" : "s";
		error("Port error: index " + position + " is out of range for array port '" + name
				+ "' (declared with " + size + " element" + plural + ", so the last valid index is "
				+ (size - 1) + ")", expr, null, ERR_PORT_INDEX);
	}

	private static boolean isKnownProperty(String prop) {
		return PROP_AVAILABLE.equals(prop) || PROP_READ.equals(prop) || PROP_LAST.equals(prop)
				|| PROP_READY.equals(prop);
	}

	private void reportUnknownProperty(ExpressionVariable expr, Port port, String prop) {
		String near = nearestPortMethod(prop);
		String suggestion = near == null ? "" : " -- did you mean '" + near + "()'?";
		error("Port error: '" + port.getName() + "' has no '" + prop + "'" + suggestion
				+ ": a port offers read() and, on a push or stream input, available(); last() on a framed "
				+ "input; ready() on a ready output; an output is written with write(value)",
				expr, null, ERR_PORT_PROPERTY);
	}

	/** Dispatches on the property: each one is legal only for some directions and interfaces. */
	private void checkDirectionAndInterface(ExpressionVariable expr, Port port, String prop) {
		if (PROP_AVAILABLE.equals(prop)) {
			checkAvailable(expr, port);
		} else if (PROP_READ.equals(prop)) {
			checkRead(expr, port);
		} else if (PROP_LAST.equals(prop)) {
			checkLast(expr, port);
		} else if (PROP_READY.equals(prop)) {
			checkReady(expr, port);
		} else if (port.getDirection() == Direction.OUTPUT) {
			checkOutputAccess(expr);
		} else if (prop == null && port.getInterface().isSync() && !isReadOrTestedInTask(expr)) {
			reportBareSyncInput(expr, port);
		}
	}

	private void checkAvailable(ExpressionVariable expr, Port port) {
		if (port.getDirection() == Direction.OUTPUT || !port.getInterface().isSync()) {
			error("Port error: '" + PROP_AVAILABLE + "' can only be used on 'sync' and 'ready' input ports",
					expr, null, ERR_PORT_PROPERTY);
		}
	}

	private void checkRead(ExpressionVariable expr, Port port) {
		if (port.getDirection() == Direction.OUTPUT) {
			error("Port error: '" + PROP_READ + "' can only be used on input ports: '" + port.getName()
					+ "' is an output, so this task writes it and never reads it", expr, null,
					ERR_PORT_DIRECTION);
		} else if (port.getInterface().isSync()) {
			checkReadNotShortCircuited(expr, port);
		}
	}

	private void checkLast(ExpressionVariable expr, Port port) {
		Variable variable = expr.getSource() == null ? null : expr.getSource().getVariable();
		boolean notFramedInput = port.getDirection() == Direction.OUTPUT || variable == null
				|| !CgUtil.isFramed(variable);
		if (notFramedInput) {
			error("Port error: '" + PROP_LAST + "' can only be used on a 'framed' input port"
					+ " (declare it `in framed ...`)", expr, null, ERR_FRAMED_MISUSE);
		}
	}

	private void checkReady(ExpressionVariable expr, Port port) {
		InterfaceType iface = port.getInterface();
		if (port.getDirection() == Direction.INPUT || !iface.isSyncReady()) {
			error("Port error: '" + PROP_READY + "' can only be used on 'ready' output ports", expr, null,
					ERR_PORT_PROPERTY);
		}
	}

	/** An output port is only accessed through {@code write}; the target of an assignment is judged elsewhere. */
	private void checkOutputAccess(ExpressionVariable expr) {
		if (expr.getPropertyName() == null && isTargetOfCompoundAssign(expr)) {
			// StructuralValidator.checkAssign decides: legal for `=` on a bare output (its write), else one
			// message saying what to write instead.
			return;
		}
		error("Port error: an output port can only be accessed with write", expr, null, ERR_PORT_ASSIGNED);
	}

	private static boolean isTargetOfCompoundAssign(ExpressionVariable expr) {
		if (!(expr.eContainer() instanceof StatementAssign)) {
			return false;
		}
		StatementAssign assign = (StatementAssign) expr.eContainer();
		return assign.getTarget() == expr && assign.getOp() != null;
	}

	/**
	 * A bare use of a push or stream input that the task never reads: the simulator treated it as a
	 * read and waited for the input, while the generated Verilog dropped the {@code x_valid} guard and
	 * used the data wires on every clock. Bare (wire) inputs are read by name and stay allowed, and so
	 * does a bare use of a port the task ALSO reads or tests ({@code din.read(); ... din ^ k}): there
	 * the bare name is the value just read, and the shipped cores rely on it.
	 */
	private void reportBareSyncInput(ExpressionVariable expr, Port port) {
		Variable variable = expr.getSource().getVariable();
		String name = variable == null ? "x" : variable.getName();
		String kind = port.getInterface().isSyncReady() ? "stream" : "push";
		error("Port error: '" + name + "' is a " + kind + " input: read it with '" + name
				+ ".read()' -- a bare '" + name + "' is not a read, and the generated"
				+ " hardware would not wait for a value", expr, null, ERR_PORT_WITHOUT_READ);
	}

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
			String property = other.getPropertyName();
			boolean isReadOrTest = PROP_READ.equals(property) || PROP_AVAILABLE.equals(property);
			if (isReadOrTest && namesSamePort(ref, other.getSource())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * {@code x.read()} is ONE reference whose objects are [x, fabricated {@code read}], so the bare
	 * reference's path [x] (or [demux, falling]) is a PREFIX of it, never equal to it.
	 */
	private static boolean namesSamePort(VarRef bare, VarRef other) {
		if (other == null) {
			return false;
		}
		int length = bare.getObjects().size();
		return other.getObjects().size() >= length
				&& other.getObjects().subList(0, length).equals(bare.getObjects());
	}

	/**
	 * A read of a push or stream input in the right operand of {@code &&} / {@code ||}, or in a
	 * branch of {@code ?:}. C⏚ does not short-circuit a read: {@code p.available() && p.read()} reads
	 * {@code p} on every pass, and a read waits for a value, so the task stalls until one comes, on
	 * every backend, where a C reader expects the read to happen only when one is there. The
	 * {@code if} form does that. Reported as a warning: the behaviour is kept.
	 */
	private void checkReadNotShortCircuited(ExpressionVariable expr, Port port) {
		EObject child = expr;
		for (EObject parent = expr.eContainer(); parent instanceof CgExpression; parent = parent.eContainer()) {
			String why = whyNotShortCircuited(parent, child);
			if (why != null) {
				String name = port.getName();
				warning("The read of `" + name + "` always happens (" + why + ") and waits for a value; to read"
						+ " only when one is there, write: if (" + name + ".available()) { t = " + name
						+ ".read(); }", expr, null, WARN_READ_NOT_SHORT_CIRCUITED);
				return;
			}
			child = parent;
		}
	}

	/** The reason the read in {@code child} is evaluated unconditionally inside {@code parent}, or null. */
	private static String whyNotShortCircuited(EObject parent, EObject child) {
		if (parent instanceof ExpressionBinary) {
			ExpressionBinary binary = (ExpressionBinary) parent;
			String op = binary.getOperator();
			boolean isRightOfShortCircuit = binary.getRight() == child && ("&&".equals(op) || "||".equals(op));
			return isRightOfShortCircuit ? "it is not short-circuited by `" + op + "`" : null;
		}
		if (parent instanceof ExpressionIf && ((ExpressionIf) parent).getCondition() != child) {
			return "both branches of `?:` are evaluated";
		}
		return null;
	}

	/** The port method {@code name} is a typo of (at most 2 edits away), or null. */
	private static String nearestPortMethod(String name) {
		String best = null;
		int bestDistance = MAX_TYPO_DISTANCE + 1;
		for (String method : PORT_METHODS) {
			int distance = editDistance(name.toLowerCase(Locale.ROOT), method);
			if (distance < bestDistance) {
				best = method;
				bestDistance = distance;
			}
		}
		return best;
	}

	/** Levenshtein distance, computed with two rolling rows. */
	private static int editDistance(String a, String b) {
		int[] prev = new int[b.length() + 1];
		int[] cur = new int[b.length() + 1];
		for (int j = 0; j <= b.length(); j++) {
			prev[j] = j;
		}
		for (int i = 1; i <= a.length(); i++) {
			cur[0] = i;
			for (int j = 1; j <= b.length(); j++) {
				int substitution = prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
				cur[j] = Math.min(substitution, Math.min(prev[j] + 1, cur[j - 1] + 1));
			}
			int[] swap = prev;
			prev = cur;
			cur = swap;
		}
		return prev[b.length()];
	}
}
