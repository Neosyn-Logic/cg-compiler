/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.services;

import static com.neosyn.cg.CgConstants.NAME_LOOP;
import static com.neosyn.cg.CgConstants.NAME_LOOP_DEPRECATED;
import static com.neosyn.cg.CgConstants.PROP_AVAILABLE;
import static com.neosyn.cg.CgConstants.PROP_READ;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Block;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionBoolean;
import com.neosyn.cg.cg.ExpressionCast;
import com.neosyn.cg.cg.ExpressionIf;
import com.neosyn.cg.cg.ExpressionInteger;
import com.neosyn.cg.cg.ExpressionUnary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.dpn.InterfaceType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;

/**
 * T45 option C step 3.1 + 3.2: when a STREAM read guarded by its own {@code available()} may stay inside
 * its {@code if} -- one action, the read out of the action's input pattern.
 *
 * <p>A stream read answers with {@code ready}, and a held producer counts the value as taken on
 * {@code valid && ready}: ready must be high EXACTLY in the cycle the arm takes the value. With the
 * read out of the pattern, AddReadyAssignments drives it from the arm's own condition, copied into
 * the combinational process. That is sound only when the condition means the same thing there as
 * in the body, so this rule accepts only the shapes where it does, and everything else keeps
 * splitting the {@code if} as before:
 * <ul>
 * <li>the port: a stream input, not framed, not an array, of a plain scalar type;</li>
 * <li>(step 3.2) a task with a stream output is accepted too: its inputs have a skid buffer,
 * which the backends clear inside the arm, and the ready waits for the slots of the outputs the
 * merged action writes;</li>
 * <li>the {@code if} is a top-level statement of {@code loop()};</li>
 * <li>the condition of every branch up to the read's own is PURE -- literals, operators, task state
 * scalars and {@code available()} of input ports -- and no statement of {@code loop()} before the
 * {@code if} assigns one of those state variables or calls a function with side effects (so the
 * comb process, which sees the registers, sees the values the condition reads);</li>
 * <li>every read of the port in the task is directly in such an arm -- not under a nested
 * {@code if}, loop, {@code ?:}, {@code &&} or {@code ||}, which would read it on fewer cycles than
 * ready says -- at most once per arm, and not as a bare statement ({@code din.read();}), which
 * leaves no code behind: a pattern was all that consumed it.</li>
 * </ul>
 * GuardedStreamReady proves the same thing again on the IR and stops with an internal error if it
 * cannot: the two must agree.
 */
public final class GuardedStreamRead {

	private GuardedStreamRead() {
	}

	/**
	 * Whether a read of {@code port} in {@code branch} (whose condition has {@code port.available()} as a
	 * conjunct) stays in the if.
	 */
	public static boolean accepts(Branch branch, Variable port) {
		if (!isScalarStreamInput(port) || !armQualifies(branch, port)) {
			return false;
		}
		Task task = EcoreUtil2.getContainerOfType(branch, Task.class);
		if (task == null) {
			return false;
		}
		return readsAllInQualifyingArms(task, (StatementIf) branch.eContainer(), port);
	}

	private static boolean isScalarStreamInput(Variable port) {
		return port != null && CgUtil.isPort(port) && CgUtil.isInput(port)
				&& CgUtil.getInterface(port) == InterfaceType.SYNC_READY && !CgUtil.isFramed(port)
				&& port.getDimensions().isEmpty() && CgUtil.getType(port) instanceof TypeDecl;
	}

	/** The structural part of the rule, for one arm: position, purity, nothing assigned before. */
	private static boolean armQualifies(Branch branch, Variable port) {
		if (!IfSimpleSwitch.availableConjuncts(branch.getCondition()).stream()
				.anyMatch(ref -> ref.getVariable() == port)) {
			return false;
		}
		if (!(branch.eContainer() instanceof StatementIf)) {
			return false;
		}
		StatementIf stmt = (StatementIf) branch.eContainer();
		if (!(stmt.eContainer() instanceof Block) || !(stmt.eContainer().eContainer() instanceof Variable)) {
			return false;
		}
		Block block = (Block) stmt.eContainer();
		Variable function = (Variable) block.eContainer();
		if (function.getBody() != block
				|| !(NAME_LOOP.equals(function.getName()) || NAME_LOOP_DEPRECATED.equals(function.getName()))) {
			return false;
		}

		List<Branch> branches = stmt.getBranches();
		int k = branches.indexOf(branch);
		Set<Variable> stateVars = new HashSet<>();
		for (int i = 0; i <= k; i++) {
			CgExpression c = branches.get(i).getCondition();
			if (c == null || !isPure(c, stateVars)) {
				return false;
			}
		}
		int at = block.getStmts().indexOf(stmt);
		for (int i = 0; i < at; i++) {
			if (touches(block.getStmts().get(i), stateVars)) {
				return false;
			}
		}
		return true;
	}

	/** Literals, operators, task state scalars ({@code stateVars} collects them), available() of inputs. */
	private static boolean isPure(CgExpression e, Set<Variable> stateVars) {
		if (e instanceof ExpressionBoolean || e instanceof ExpressionInteger) {
			return true;
		}
		if (e instanceof ExpressionUnary) {
			String op = ((ExpressionUnary) e).getOperator();
			return ("!".equals(op) || "~".equals(op) || "-".equals(op))
					&& isPure(((ExpressionUnary) e).getExpression(), stateVars);
		}
		if (e instanceof ExpressionCast) {
			return isPure(((ExpressionCast) e).getExpression(), stateVars);
		}
		if (e instanceof ExpressionBinary) {
			ExpressionBinary b = (ExpressionBinary) e;
			return b.getOperator() != null && isPure(b.getLeft(), stateVars) && isPure(b.getRight(), stateVars);
		}
		if (e instanceof ExpressionVariable) {
			ExpressionVariable v = (ExpressionVariable) e;
			if (v.getSource() == null || !v.getIndexes().isEmpty() || !v.getMembers().isEmpty()
					|| !v.getParameters().isEmpty() || v.getSliceHigh() != null || v.getReady() != null) {
				return false;
			}
			Variable var = v.getSource().getVariable();
			if (var == null || CgUtil.isFunction(var)) {
				return false;
			}
			String prop = v.getPropertyName();
			if (PROP_AVAILABLE.equals(prop)) {
				return CgUtil.isPort(var) && CgUtil.isInput(var) && CgUtil.getInterface(var) != InterfaceType.BARE;
			}
			if (prop != null || v.getSource().getObjects().size() != 1 || CgUtil.isPort(var) || CgUtil.isLocal(var)) {
				return false;
			}
			if (CgUtil.isConstant(var) || CgUtil.isEntityParam(var)) {
				return true;
			}
			if (CgUtil.isVarDecl(var) && var.getDimensions().isEmpty()) {
				stateVars.add(var);
				return true;
			}
			return false;
		}
		return false;
	}

	/**
	 * Whether {@code stmt} may change one of {@code stateVars}: it assigns one, or calls a function with side
	 * effects.
	 */
	private static boolean touches(EObject stmt, Set<Variable> stateVars) {
		for (Iterator<EObject> it = EcoreUtil2.eAll(stmt); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof StatementAssign) {
				ExpressionVariable target = ((StatementAssign) o).getTarget();
				if (target != null && target.getSource() != null
						&& stateVars.contains(target.getSource().getVariable())) {
					return true;
				}
			} else if (o instanceof ExpressionVariable) {
				ExpressionVariable v = (ExpressionVariable) o;
				if (v.getSource() != null && CgUtil.isFunctionNotConstant(v.getSource().getVariable())) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Every {@code port.read()} in the task is directly in an arm of {@code stmt} that qualifies on
	 * its own, and no arm reads the port twice.
	 */
	private static boolean readsAllInQualifyingArms(Task task, StatementIf stmt, Variable port) {
		Map<Branch, Integer> perArm = new HashMap<>();
		for (Iterator<EObject> it = EcoreUtil2.eAll(task); it.hasNext();) {
			EObject o = it.next();
			if (!(o instanceof ExpressionVariable)) {
				continue;
			}
			ExpressionVariable v = (ExpressionVariable) o;
			boolean readsThePort = PROP_READ.equals(v.getPropertyName()) && v.getSource() != null
					&& v.getSource().getVariable() == port;
			if (!readsThePort) {
				continue;
			}
			if (v.eContainer() instanceof StatementAssign && ((StatementAssign) v.eContainer()).getTarget() == v) {
				// `din.read();` -- the value thrown away -- leaves nothing in the action's code: only a
				// pattern consumed it. Kept in the if, neither backend would take the value.
				return false;
			}
			Branch arm = directArm(v);
			if (arm == null || arm.eContainer() != stmt || !armQualifies(arm, port)) {
				return false;
			}
			if (perArm.merge(arm, 1, Integer::sum) > 1) {
				return false;
			}
		}
		return true;
	}

	/** The branch whose body holds {@code read} directly (no nested if, loop, ?:, && or ||), or null. */
	private static Branch directArm(ExpressionVariable read) {
		EObject child = read;
		EObject o = read.eContainer();
		while (o != null) {
			if (o instanceof Branch) {
				return ((Branch) o).getBody() == child ? (Branch) o : null;
			}
			if (o instanceof Block && !(o.eContainer() instanceof Branch)) {
				return null; // a bare `{ }` or a function body: not directly in an arm
			}
			if (o instanceof StatementIf || o instanceof StatementLoop || o instanceof ExpressionIf
					|| o instanceof Variable && CgUtil.isFunction((Variable) o)) {
				return null; // a local declaration (`u8 x = din.read();`) is a Variable too: that one is fine
			}
			if (o instanceof ExpressionBinary) {
				String op = ((ExpressionBinary) o).getOperator();
				if ("&&".equals(op) || "||".equals(op)) {
					return null;
				}
			}
			child = o;
			o = o.eContainer();
		}
		return null;
	}

}
