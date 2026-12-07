/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.scheduler;

import static com.neosyn.cg.internal.AstUtil.and;
import static com.neosyn.cg.internal.AstUtil.expr;
import static com.neosyn.cg.internal.AstUtil.not;
import static com.neosyn.models.util.SwitchUtil.DONE;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.Enter;
import com.neosyn.cg.cg.Leave;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.scheduler.path.Path;
import com.neosyn.models.node.Node;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.util.Void;

/**
 * This class develops a single transition with 'if' statements into multiple transitions according
 * to a code path. This extends CycleScheduler with cases for statement if (obviously) but also for
 * Enter and Leave. Indeed, these are artificial objects (in the sense not generated directly from
 * the source) created by the CycleScheduler in the first pass. When the IfDeveloper develops a
 * transition, these objects must be associated with the current transition.
 * 
 */
public class IfDeveloper extends AbstractCycleScheduler {

	private Path path;

	/** While true, the branches of an undeveloped `if` are visited for their ports only. */
	private boolean collecting;

	public IfDeveloper(IInstantiator instantiator, Actor actor) {
		super(instantiator, actor);
	}

	@Override
	protected Void associate(EObject eObject) {
		if (collecting) {
			return DONE; // the whole `if` is associated once, after its ports are recorded
		}
		Transition transition = schedule.getTransition();
		transition.getBody().add(eObject);
		transition.getScheduler().add(eObject);
		return DONE;
	}

	@Override
	public Void caseEnter(Enter enter) {
		// simply associate this enter with the current transition
		associate(enter);
		return DONE;
	}

	@Override
	public Void caseLeave(Leave leave) {
		// simply associate this leave with the current transition
		associate(leave);
		return DONE;
	}

	@Override
	public Void caseStatementIf(StatementIf stmt) {
		if (CgUtil.isIfSimple(stmt)) {
			registerPorts(stmt);
			associate(stmt);
			return DONE;
		}

		Branch chosen = path.getNext();
		if (chosen == null) {
			// Path exhausted (more nested ifs than path entries) — treat as simple
			associate(stmt);
			return DONE;
		}
		List<Branch> branches = stmt.getBranches();
		CgExpression condition = expr(true);
		for (Branch branch : branches) {
			if (branch == chosen) {
				break;
			}

			schedule.visitCondition(this, branch.getCondition());
			condition = and(condition, not(branch.getCondition()));
		}

		Transition transition = schedule.getTransition();
		if (chosen.getCondition() != null) {
			condition = and(condition, chosen.getCondition());
		}

		// adds condition
		transition.getScheduler().add(condition);

		// visits branch -- with T45 option C, as CycleScheduler did when it scheduled this `if` as one
		// cycle (registerSimpleIfPatterns). TRAPS T301: visitBranch put the guarded read in the
		// pattern, so a later plain read of the same port started a cycle HERE that CycleScheduler
		// never made: that state had no incoming edge and the code after the `if` never ran.
		// Decision 11-25: a guarded read then a plain read of the same port = the same word, same
		// clock, whether the `if` is developed or not.
		schedule.visitSimpleBranch(this, chosen);

		return DONE;
	}

	/**
	 * TRAPS T45 step 2b. Records the ports read and written in the branches of an `if` that is not
	 * developed, on the transition being built. Until bare ports stopped making an `if` a schedule
	 * modifier such an `if` held no port activity at all, and associating it whole lost nothing; now
	 * it can write a bare output, and an action that does not list the port in its output pattern
	 * keeps the write in the clocked process (CombinationalVisitor): ReadFrame's combinational
	 * `address = addr` became `address <= addr`, a cycle late, and every Ethernet receive test
	 * failed. One branch at a time, as CycleScheduler does: a port read in two branches is not two
	 * reads in one cycle.
	 */
	private void registerPorts(StatementIf stmt) {
		boolean old = collecting;
		collecting = true;
		IfBehavior behavior = new IfBehaviorMono(schedule);
		Node fork = behavior.fork();
		for (Branch branch : stmt.getBranches()) {
			behavior.startBranch(fork);
			schedule.visitSimpleBranch(this, branch); // T45 option C
		}
		behavior.join(fork);
		collecting = old;
	}

	/**
	 * Visits the given transition with the given code path.
	 * 
	 * @param transition
	 *            a transition
	 * @param path
	 *            the path to take
	 * @return the new transition
	 */
	public Transition visit(Transition transition, Path path) {
		Transition newTrans = DpnFactory.eINSTANCE.createTransition(transition.getSource(),
				transition.getTarget());
		schedule.setTransition(newTrans);

		newTrans.getAction().getPeekPattern().add(transition.getAction().getPeekPattern());

		// set iterator, visit objects, recording what each top-level body object develops into
		// in the scheduler (its developed conditions and the statements of the chosen branches)
		this.path = path;
		List<EObject> scheduler = newTrans.getScheduler();
		Map<EObject, List<EObject>> developed = new IdentityHashMap<>();
		for (EObject eObject : transition.getBody()) {
			if (eObject != null) {
				int start = scheduler.size();
				doSwitch(eObject);
				developed.put(eObject, new ArrayList<>(scheduler.subList(start, scheduler.size())));
			}
		}
		schedule.promotePeeks(transition.getAction());

		// TRAPS T203. The original scheduler can already hold body statements: includePreamble
		// (CycleScheduler) puts the statements that precede a multi-cycle `if` in front of that
		// `if`'s condition, among them a whole single-cycle `if` that is developed HERE. Copying
		// that scheduler and appending the developed body after it ran the preamble twice, and
		// evaluated the developed conditions after the whole `if` had already run:
		// `if (flag) { run++; } else { if (flag) { v.write(run); } flag = true; }` followed by
		// `if (x == 5) { v.write(run); }` tested the outer `flag` AFTER the else had set it, so
		// the then-arm was taken every time, in every back end. Each body object's developed
		// form now replaces that object where the scheduler has it; the body objects the
		// scheduler does not hold follow, in body order, as before.
		List<EObject> newScheduler = new ArrayList<>();
		for (EObject eObject : transition.getScheduler()) {
			List<EObject> objects = developed.remove(eObject);
			if (objects == null) {
				newScheduler.add(eObject);
			} else {
				newScheduler.addAll(objects);
			}
		}
		for (EObject eObject : transition.getBody()) {
			List<EObject> objects = developed.remove(eObject);
			if (objects != null) {
				newScheduler.addAll(objects);
			}
		}
		scheduler.clear();
		scheduler.addAll(newScheduler);

		return newTrans;
	}

}
