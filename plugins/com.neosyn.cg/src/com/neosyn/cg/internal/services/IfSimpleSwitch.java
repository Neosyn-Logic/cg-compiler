/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.services;

import static com.neosyn.cg.CgConstants.PROP_AVAILABLE;
import static com.neosyn.models.util.SwitchUtil.check;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Statement;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.dpn.InterfaceType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Decides whether an {@code if} must be developed into one action per branch ({@link CgUtil#isIfSimple}).
 * As {@link ScheduleModifierSwitch}, except that a read of or a write to a BARE port does not count:
 * it has no handshake -- no {@code valid} to wait on, no {@code ready} to raise --
 * so the branch can stay an {@code if} inside one action. Developing such ifs multiplied a core's
 * actions for nothing: DivRegs printed its cycle 72 times for its `bready.read()` / `rready.read()` arms.
 * A write to a PUSH output does not count either (option B): it sets the port and raises its
 * {@code valid} where it runs, so it can stay inside the {@code if}.
 *
 * <p>A read of a PUSH input counts (it waits on {@code valid}) -- unless the
 * branch it is in is guarded by that port's own {@code available()} (option C): there the read can
 * never wait, so the {@code if} stays one action and the read stays out of the action's guard
 * ({@code Schedule.visitSimpleBranch}, which uses {@link #guardedPushPorts} so the two agree).
 * {@code available()} of a push input does not count either: it is a test of {@code valid}.
 *
 * <p>Step 3.1: a read of a STREAM input guarded the same way stays too, in the shapes
 * {@link GuardedStreamRead} accepts (AddReadyAssignments then drives its {@code ready} from the
 * arm's condition); its {@code available()} in that condition does not count.
 *
 * <p>For the {@code if} only. A loop inside it is judged by the strict {@link ScheduleModifierSwitch}:
 * a loop that writes a bare port once per iteration takes one cycle per iteration, so it still makes
 * the {@code if} multi-cycle. (This relaxation first sat in ScheduleModifierSwitch itself, which
 * {@code LoopSwitch} and {@code hasSideEffects} extend: `for (i < 4) b.write(v + i)` collapsed into one
 * cycle showing only `v + 3`, and a function writing only a bare port counted as side-effect free.)
 */
public class IfSimpleSwitch extends ScheduleModifierSwitch {

	/** The push inputs whose read the enclosing branches guard with their own available(). */
	private final Deque<List<Variable>> guarded = new ArrayDeque<>();

	/**
	 * The push inputs {@code P} for which {@code P.available()} is an {@code &&} conjunct of
	 * {@code condition}: in a branch taken under that condition, a read of {@code P} never waits.
	 */
	public static List<VarRef> guardedPushPorts(CgExpression condition) {
		List<VarRef> refs = new ArrayList<>();
		for (VarRef ref : availableConjuncts(condition)) {
			if (isPush(ref.getVariable())) {
				refs.add(ref);
			}
		}
		return refs;
	}

	/**
	 * The ports whose read in {@code branch} stays inside its {@code if}, out of the action's pattern
	 * (option C): the push inputs of {@link #guardedPushPorts}, and the stream inputs whose own
	 * {@code available()} guards the branch in a shape {@link GuardedStreamRead} accepts (step 3.1).
	 * The one rule both this switch and {@code Schedule.visitSimpleBranch} apply.
	 */
	public static List<VarRef> guardedPorts(Branch branch) {
		List<VarRef> refs = new ArrayList<>();
		for (VarRef ref : availableConjuncts(branch.getCondition())) {
			Variable port = ref.getVariable();
			if (isPush(port) || GuardedStreamRead.accepts(branch, port)) {
				refs.add(ref);
			}
		}
		return refs;
	}

	/** The ports {@code P} for which {@code P.available()} is an {@code &&} conjunct of {@code condition}. */
	public static List<VarRef> availableConjuncts(CgExpression condition) {
		List<VarRef> refs = new ArrayList<>();
		collect(condition, refs);
		return refs;
	}

	private static void collect(CgExpression e, List<VarRef> refs) {
		if (e instanceof ExpressionBinary && "&&".equals(((ExpressionBinary) e).getOperator())) {
			collect(((ExpressionBinary) e).getLeft(), refs);
			collect(((ExpressionBinary) e).getRight(), refs);
		} else if (e instanceof ExpressionVariable) {
			ExpressionVariable v = (ExpressionVariable) e;
			if (PROP_AVAILABLE.equals(v.getPropertyName()) && v.getSource() != null
					&& CgUtil.isPort(v.getSource().getVariable())) {
				refs.add(v.getSource());
			}
		}
	}

	private static boolean isPush(Variable port) {
		return port != null && CgUtil.isPort(port) && CgUtil.getInterface(port) == InterfaceType.SYNC;
	}

	/** Stream inputs whose available() in the condition being visited is a guard of their own read (3.1). */
	private final List<Variable> exemptAvailable = new ArrayList<>();

	@Override
	public Boolean caseBranch(Branch branch) {
		List<Variable> ports = new ArrayList<>();
		for (VarRef ref : guardedPorts(branch)) {
			ports.add(ref.getVariable());
		}
		if (branch.getCondition() != null) {
			// the available() of a guarded stream input is a test of valid, as for a push input
			for (Variable port : ports) {
				if (!isPush(port)) {
					exemptAvailable.add(port);
				}
			}
			try {
				if (doSwitch(branch.getCondition())) {
					return true;
				}
			} finally {
				exemptAvailable.clear();
			}
		}
		guarded.push(ports);
		try {
			return branch.getBody() != null && doSwitch(branch.getBody());
		} finally {
			guarded.pop();
		}
	}

	/** {@code port.available()} on a push port, or on one whose availability is already guarded. */
	private boolean isAvailableTestWithoutWait(ExpressionVariable expr) {
		if (!PROP_AVAILABLE.equals(expr.getPropertyName()) || expr.getSource() == null) {
			return false;
		}
		Variable port = expr.getSource().getVariable();
		return isPush(port) || exemptAvailable.contains(port);
	}

	@Override
	public Boolean caseExpressionVariable(ExpressionVariable expr) {
		if (isAvailableTestWithoutWait(expr)) {
			return false; // a test of valid: no wait, no handshake
		}
		Variable callee = expr.getSource() == null ? null : expr.getSource().getVariable();
		if (CgUtil.isFunctionNotConstant(callee) && isInlinable(callee) && !calling.contains(callee)) {
			// a call to a void function that only assigns state and branches is not a
			// schedule modifier of its own. ActorTransformer inlines it where the `if` is translated
			// whole, so the call stays in ONE action exactly like the assignments written inline.
			// Its arguments and its body are judged as the inline form would be.
			if (check(this, expr.getIndexes()) || check(this, expr.getParameters())) {
				return true;
			}
			calling.push(callee);
			try {
				return doSwitch(callee);
			} finally {
				calling.pop();
			}
		}
		return super.caseExpressionVariable(expr);
	}

	/**
	 * Whether {@code ActorTransformer} can inline a call to this function at the place an `if` is
	 * translated whole: a void function whose body is only assignments, `if`s and local
	 * declarations. A loop, a {@code return}, a port write, a fence, an assertion, a print or a
	 * label keeps the call a schedule modifier, as before.
	 */
	public static boolean isInlinable(Variable function) {
		if (function.getBody() == null || !CgUtil.isVoid(function)) {
			return false;
		}
		for (java.util.Iterator<org.eclipse.emf.ecore.EObject> it = function.getBody().eAllContents(); it.hasNext();) {
			org.eclipse.emf.ecore.EObject o = it.next();
			if (o instanceof Statement && !(o instanceof StatementAssign || o instanceof StatementIf
					|| o instanceof StatementVariable)) {
				return false;
			}
		}
		return true;
	}

	/** The functions whose body is being judged: a recursive call stays a schedule modifier. */
	private final Deque<Variable> calling = new ArrayDeque<>();

	@Override
	public Boolean caseStatementLoop(StatementLoop stmt) {
		return new ScheduleModifierSwitch().doSwitch(stmt);
	}

	@Override
	protected boolean counts(Variable port, boolean write) {
		if (port == null) {
			return true;
		}
		if (!write) {
			for (List<Variable> ports : guarded) {
				if (ports.contains(port)) {
					return false; // guarded by its own available(): never waits (option C)
				}
			}
		}
		InterfaceType type = CgUtil.getInterface(port);
		// a push WRITE has no handshake either: it raises its own valid where it runs (T45 step 2b
		// option B). A push READ still counts: it waits on valid.
		return !(type == InterfaceType.BARE || (write && type == InterfaceType.SYNC));
	}

}
