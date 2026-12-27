/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.WARN_LONG_ARITHMETIC_CHAIN;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;

/**
 * Design-quality hint (Plane #326, WARN_LONG_ARITHMETIC_CHAIN): a variable that an unrolled
 * constant-bound {@code for} loop accumulates into ({@code sum = sum + a[i] * b[i]}) becomes one
 * adder per iteration, all dependent, in a single clock cycle. The chain length is the number of
 * dependent additions, subtractions and multiplications on the path through the variable after
 * unrolling: trips of the unrolled loops around the statement times the operators between the
 * statement's root and the variable on its right-hand side ({@code s += x} counts one).
 * Independent writes (no self reference) are not a chain, so an adder tree written as separate
 * statements stays silent; a loop with a fence is not unrolled and stays silent.
 */
public class ChainDepthChecker extends Checker {

	/** Shortest chain that is reported. See .claude/surveys/2026-12-20-long-chain.md. */
	public static final int MIN_DEPTH = 8;

	private final ArrayStorageChecker loops;

	public ChainDepthChecker(ValidationMessageAcceptor acceptor, IInstantiator instantiator, Entity entity) {
		super(acceptor);
		this.loops = new ArrayStorageChecker(acceptor, instantiator, entity);
	}

	public void check(Object cxEntity) {
		if (!(cxEntity instanceof Task)) {
			return;
		}
		// one warning per unrolled loop, naming every variable that chains through it
		Map<StatementLoop, Group> groups = new LinkedHashMap<>();
		for (StatementAssign assign : EcoreUtil2.eAllOfType((Task) cxEntity, StatementAssign.class)) {
			checkAssign(assign, groups);
		}
		for (Group g : groups.values()) {
			report(g);
		}
	}

	/** The chains found in one (outermost unrolled) loop. */
	private static final class Group {
		final Map<Variable, Long> depths = new LinkedHashMap<>();
		StatementAssign first;
		long trips;
		boolean multiply;
		boolean accumulation = true;
	}

	private void report(Group g) {
		List<String> names = new ArrayList<>();
		long depth = 0;
		for (Map.Entry<Variable, Long> e : g.depths.entrySet()) {
			names.add("'" + e.getKey().getName() + "'");
			depth = Math.max(depth, e.getValue());
		}
		StringBuilder msg = new StringBuilder();
		msg.append(String.join(", ", names)).append(names.size() == 1 ? " is" : " are")
				.append(" updated by a chain of ").append(depth).append(" dependent ")
				.append(g.multiply ? "additions and multiplications" : "additions or subtractions")
				.append(" in one cycle (an unrolled loop of ").append(g.trips)
				.append(" iterations with no fence), so this long combinational path limits the clock frequency. ");
		if (g.accumulation) {
			msg.append("Put a fence in the loop (one step per cycle), sum pairwise as an adder tree (")
					.append(log2(g.trips)).append(" levels instead of ").append(g.trips).append("), or pipeline it.");
		} else {
			msg.append("Add a `fence` in the loop to compute one iteration per cycle, or pipeline it.");
		}
		if (g.multiply) {
			msg.append(" A multiplier in the chain adds to the delay: see also the wide multiply hint.");
		}
		warning(msg.toString(), g.first.getTarget(), null, ValidationMessageAcceptor.INSIGNIFICANT_INDEX,
				WARN_LONG_ARITHMETIC_CHAIN);
	}

	/** The only write of v in the loop, not under an if: every iteration adds an independent term. */
	private static boolean independentTerms(StatementAssign assign, Variable v, StatementLoop outer) {
		for (EObject o = assign.eContainer(); o != null && o != outer; o = o.eContainer()) {
			if (o instanceof StatementIf) {
				return false;
			}
		}
		Set<Variable> written = new HashSet<>();
		for (StatementAssign a : EcoreUtil2.eAllOfType(outer.getBody(), StatementAssign.class)) {
			if (a.eContainer() instanceof StatementLoop || a.getTarget() == null
					|| a.getTarget().getSource() == null) {
				continue; // a loop's own step (i++) is an index, not data
			}
			Variable w = a.getTarget().getSource().getVariable();
			if (a != assign && w == v) {
				return false;
			}
			written.add(w);
		}
		// a term that reads another variable of the loop makes iterations depend on each other
		written.remove(v);
		for (ExpressionVariable ref : EcoreUtil2.eAllOfType(assign.getValue(), ExpressionVariable.class)) {
			if (ref.getSource() != null && written.contains(ref.getSource().getVariable())) {
				return false;
			}
		}
		return true;
	}

	/** {@code s += e}, {@code s -= e} or {@code s = s + e} where e does not read s: independent terms. */
	private static boolean isPureAccumulation(StatementAssign assign, Variable v) {
		String op = assign.getOp();
		CgExpression value = assign.getValue();
		if ("+=".equals(op) || "-=".equals(op)) {
			return pathOps(value, v) < 0;
		}
		if ("=".equals(op) && value instanceof ExpressionBinary) {
			ExpressionBinary b = (ExpressionBinary) value;
			if (!"+".equals(b.getOperator()) && !"-".equals(b.getOperator())) {
				return false;
			}
			int l = pathOps(b.getLeft(), v);
			int r = pathOps(b.getRight(), v);
			return (l == 0 && r < 0) || ("+".equals(b.getOperator()) && r == 0 && l < 0);
		}
		return false;
	}

	private void checkAssign(StatementAssign assign, Map<StatementLoop, Group> groups) {
		if (assign.getTarget() == null || assign.getTarget().getSource() == null
				|| !assign.getTarget().getIndexes().isEmpty() || assign.getValue() == null
				|| assign.getOp() == null) {
			return;
		}
		Variable v = assign.getTarget().getSource().getVariable();
		if (v == null) {
			return;
		}
		String op = assign.getOp();
		int perIteration;
		if ("+=".equals(op) || "-=".equals(op) || "*=".equals(op)) {
			int inner = pathOps(assign.getValue(), v);
			perIteration = 1 + Math.max(inner, 0);
		} else if ("=".equals(op)) {
			perIteration = pathOps(assign.getValue(), v);
			if (perIteration < 1) {
				return; // no self reference: not a chain
			}
		} else {
			return;
		}

		// loops around the statement that the unroller flattens, innermost first
		List<StatementLoop> chain = new ArrayList<>();
		for (EObject o = assign.eContainer(); o != null && !(o.eContainer() instanceof VarDecl); o = o.eContainer()) {
			if (!(o instanceof StatementLoop)) {
				continue;
			}
			StatementLoop loop = (StatementLoop) o;
			long trips = loops.unrolledTrips(loop);
			if (trips < 0) {
				return; // cannot count: stay silent
			}
			if (trips == 0) {
				continue; // one iteration per cycle
			}
			if (!chain.isEmpty() && resetsIn(loop, v, assign)) {
				break; // the variable starts afresh in each iteration of this outer loop
			}
			chain.add(loop);
		}
		if (chain.isEmpty()) {
			return;
		}
		long depth = perIteration;
		long trips = 1;
		for (StatementLoop loop : chain) {
			long t = loops.unrolledTrips(loop);
			trips *= t;
			depth *= t;
		}
		if (depth < MIN_DEPTH) {
			return;
		}
		boolean multiply = "*=".equals(op) || isMul(assign.getValue())
				|| EcoreUtil2.eAllOfType(assign.getValue(), ExpressionBinary.class).stream()
						.anyMatch(b -> "*".equals(b.getOperator()));
		Group g = groups.computeIfAbsent(chain.get(chain.size() - 1), k -> new Group());
		if (g.first == null) {
			g.first = assign;
		}
		g.trips = Math.max(g.trips, trips);
		g.multiply |= multiply;
		g.accumulation &= isPureAccumulation(assign, v) && independentTerms(assign, v, chain.get(chain.size() - 1));
		g.depths.merge(v, depth, Math::max);
	}

	private static boolean isMul(CgExpression e) {
		return e instanceof ExpressionBinary && "*".equals(((ExpressionBinary) e).getOperator());
	}

	private static int log2(long n) {
		return 64 - Long.numberOfLeadingZeros(Math.max(1, n - 1));
	}

	/** True when {@code loop} holds a plain {@code v = <no v>} write other than {@code except}. */
	private static boolean resetsIn(StatementLoop loop, Variable v, StatementAssign except) {
		for (StatementAssign a : EcoreUtil2.eAllOfType(loop, StatementAssign.class)) {
			if (a != except && "=".equals(a.getOp()) && a.getTarget() != null && a.getTarget().getSource() != null
					&& a.getTarget().getSource().getVariable() == v && pathOps(a.getValue(), v) < 0) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Most additions, subtractions and multiplications between the root of {@code e} and a plain
	 * reference to {@code v}; -1 when {@code e} does not read {@code v}.
	 */
	static int pathOps(CgExpression e, Variable v) {
		if (e == null) {
			return -1;
		}
		if (e instanceof ExpressionVariable) {
			ExpressionVariable ref = (ExpressionVariable) e;
			if (ref.getSource() != null && ref.getSource().getVariable() == v && ref.getIndexes().isEmpty()) {
				return 0;
			}
			return -1;
		}
		int best = -1;
		for (EObject child : e.eContents()) {
			if (child instanceof CgExpression) {
				best = Math.max(best, pathOps((CgExpression) child, v));
			}
		}
		if (best < 0) {
			return -1;
		}
		if (e instanceof ExpressionBinary) {
			String op = ((ExpressionBinary) e).getOperator();
			if ("+".equals(op) || "-".equals(op) || "*".equals(op)) {
				return best + 1;
			}
		}
		return best;
	}
}
