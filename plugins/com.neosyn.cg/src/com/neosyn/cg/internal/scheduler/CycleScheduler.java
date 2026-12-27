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

import com.google.common.collect.ImmutableList;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Block;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgFactory;
import com.neosyn.cg.cg.Enter;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Leave;
import com.neosyn.cg.cg.Statement;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementGoto;
import com.neosyn.cg.cg.StatementIdle;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.AstUtil;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.graph.Edge;
import com.neosyn.models.node.Node;
import com.neosyn.models.util.SwitchUtil;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;

/**
 * This class defines a cycle scheduler.
 * 
 */
public class CycleScheduler extends AbstractCycleScheduler {

	private boolean associate = true;

	/**
	 * Creates a new cycle scheduler that will schedule cycles in the given actor.
	 * 
	 * @param instantiator
	 *            instantiator
	 * @param actor
	 *            an actor
	 */
	public CycleScheduler(IInstantiator instantiator, Actor actor) {
		super(instantiator, actor);
	}

	@Override
	protected Void associate(EObject object) {
		if (associate) {
			super.associate(object);
		}
		return DONE;
	}

	/**
	 * Returns <code>true</code> if the given transition can be safely removed. This means: no
	 * input/peek pattern, empty body, empty scheduler.
	 * 
	 * @param transition
	 *            a transition
	 * @return a boolean indicating whether the transition can be deleted
	 */
	private boolean canDelete(Transition transition) {
		return transition.getAction().getInputPattern().isEmpty()
				&& transition.getAction().getPeekPattern().isEmpty()
				&& Schedule.isEmpty(transition.getBody())
				&& Schedule.isEmpty(transition.getScheduler());
	}

	@Override
	public Void caseStatementIdle(StatementIdle idle) {
		new IdleScheduler(schedule).scheduleIdle(idle);
		return DONE;
	}

	@Override
	public Void caseStatementIf(StatementIf stmtIf) {
		// Check if this if-statement spans multiple cycles
		boolean hasCycleBreaks = new CycleDetector(schedule).hasCycleBreaks(stmtIf);
		if (!hasCycleBreaks) {
			translateSimpleIf(stmtIf);
		} else {
			translateMultiCycleIf(stmtIf);
		}

		return DONE;
	}

	/**
	 * Returns an iterable of branches based on the given 'if' statement, including an explicit
	 * 'else' branch if the statement does not have one.
	 * 
	 * @param stmtIf
	 *            an 'if' statement
	 * @return its branches
	 */
	protected Iterable<Branch> getBranches(StatementIf stmtIf) {
		List<Branch> branches = stmtIf.getBranches();
		Branch lastBranch = branches.get(branches.size() - 1);
		if (lastBranch.getCondition() == null) {
			return branches;
		} else {
			Branch branch = CgFactory.eINSTANCE.createBranch();
			return ImmutableList.<Branch>builder().addAll(branches).add(branch).build();
		}
	}

	/**
	 * Includes the before transition in the given transition.
	 * 
	 * @param before
	 *            transition before a multi-cycle if
	 * @param transition
	 *            first transition of the current branch
	 */
	private void includePreamble(Transition before, Transition transition) {
		// we visit before to register any reads/writes
		// also incidentally this copies any statement to transition's body
		List<EObject> body = before.getBody();
		SwitchUtil.visit(this, body);

		// TBefore also carries peeks that no statement of its body made -- a `while`
		// header's condition is visited on it before the body starts. Re-visiting the body does not
		// register them, and before is removed below, so the branches tested `din.read() != 0` in
		// their guard without waiting on `din` or consuming it (wrong loop count). Carry them over;
		// the branch's visit promotes them to reads, as the loop without the `if` does.
		transition.getAction().getPeekPattern().add(before.getAction().getPeekPattern());

		// we also add before's scheduler and body to transition's scheduler and body
		// (but this time we just copy it the simple way)
		//
		// ORDER MATTERS. before's scheduler already holds the statements that
		// precede its own conditions (an outer includePreamble put them there), and before's
		// body holds copies of those same statements followed by the branch's statements, which
		// come AFTER the conditions in the source. Prepending the whole body in front of the
		// scheduler made the outer guard read the variables after the branch had updated them:
		// `if (a.available() && frames < 3) { ... if (last) { frames++; } if (n == 8) {
		// idle(4); } }` tested `frames < 3` with the frame just counted, no action could fire
		// and both back ends hung. Simply swapping the two (scheduler, then the whole body) was
		// tried and is wrong too: the duplicated preceding statements ran a second time after
		// the guard, and the Intel-8088 InstrDecode guard read another action's stale local.
		// Source order is: before's scheduler as it is, then only the body statements it does
		// not already contain, then (added by the caller) this branch's condition.
		List<EObject> rest = new ArrayList<>();
		// A statement may occur twice (a function called twice): match occurrences
		List<EObject> held = new ArrayList<>(before.getScheduler());
		for (EObject object : body) {
			if (!held.remove(object)) {
				rest.add(object);
			}
		}
		transition.getScheduler().addAll(0, rest);
		transition.getScheduler().addAll(0, before.getScheduler());
	}

	/**
	 * Returns <code>true</code> if a cycle break is required before the 'if', which happens only
	 * when a *condition* causes a cycle break. We don't care about the branch's body because this
	 * does not cause trouble.
	 * 
	 * @param stmtIf
	 *            'if' statement
	 * @return whether the 'if' needs a cycle break before its branches
	 */
	protected boolean isBreakRequired(StatementIf stmtIf) {
		if (schedule.hasMultipleTransitions()) {
			return true;
		}

		// An `if` carrying a break/continue must break the cycle BEFORE its
		// branches: otherwise includePreamble folds the loop body that precedes
		// the `if` (e.g. the `i = i + 1` of a `continue` loop) into each branch,
		// and the inherited loop condition is then re-evaluated against the
		// updated loop variable — making the header guard and the exit guard
		// disagree and deadlocking the loop. Fencing first keeps the loop
		// condition bound to the pre-body loop variable at the header state.
		if (ifBodyHasLoopControl(stmtIf)) {
			return true;
		}

		List<Branch> branches = stmtIf.getBranches();
		for (Branch branch : branches) {
			CgExpression condition = branch.getCondition();
			if (condition != null) {
				if (new CycleDetector(schedule).hasCycleBreaks(condition)) {
					return true;
				}
			}
		}
		return false;
	}

	private void removeEmptyTransitions(FSM fsm, State loopInitial) {
		for (Transition transition : new ArrayList<>(fsm.getTransitions())) {
			if (canDelete(transition)) {
				State source = transition.getSource();
				State target = transition.getTarget();
				if (source == target && source == loopInitial) {
					fsm.remove(transition);
					continue;
				}

				// re-attach source's incoming transitions to target
				for (Edge edge : new ArrayList<>(source.getIncoming())) {
					edge.setTarget(target);
				}

				// remove source and its outgoing transitions
				fsm.remove(source);

				if (source == fsm.getInitialState()) {
					fsm.setInitialState(target);
				}
			}
		}
	}

	/** Actor property: the index of the FSM state where loop() starts, set when the task has a setup(). */
	public static final String PROP_LOOP_STATE = "setup_loop_state";

	/**
	 * Schedules the 'setup' and then the 'loop' function for synchronous actors, ending each cycle where a
	 * read or write needs a new clock. Combinational actors use CombinationalScheduler instead. A null
	 * {@code setup} means the task has none.
	 */
	public void schedule(Variable setup, Variable loop) {
		// visit setup
		if (setup != null) {
			doSwitch(setup);
			schedule.startNewCycle();
		}

		// capture loop's initial state BEFORE scheduling the body
		// (scheduling may create new states via fence/reads, moving the current state forward)
		State loopInitial = schedule.getTransition().getSource();
		if (setup != null) {
			// Where loop() starts, so a test harness can wait out the setup cycles
			((Actor) schedule.getFsm().eContainer()).getProperties().addProperty(PROP_LOOP_STATE,
					schedule.getFsm().getStates().indexOf(loopInitial));
		}

		// visit loop
		if (loop != null) {
			doSwitch(loop);
		}

		// make FSM loop back to loop's initial state
		schedule.mergeTransitions(loopInitial);

		// remove empty transitions
		FSM fsm = schedule.getFsm();
		removeEmptyTransitions(fsm, loopInitial);

		foldLoopEntries(fsm);

		addMissingGotos(fsm);
	}

	/**
	 * A loop whose header follows a cycle boundary is entered through a cycle that does
	 * nothing but its init (`i = 0`), because the header's test cannot read a register written in
	 * the same cycle. `loop() { for (i = 0; i < 4; i++) o.write(i); }` was
	 *
	 * <pre>
	 * S: i = 0; goto F                      -- one clock, every pass
	 * F: if (i &lt; 4) { o = i; i++; goto F } else goto S
	 * </pre>
	 *
	 * <p>The init is moved onto the edges that ENTER S instead (here F's exit edge becomes `else { i =
	 * 0; goto F }`), so the header is reached with `i` already set: same values, same writes, one
	 * clock less per loop entry. S is removed when nothing else reaches it; the FSM's initial state
	 * keeps its init cycle for the entry out of reset.
	 *
	 * <p>Only when the entry transition is ALL init: no guard, no port read/peek/write, and a body made
	 * only of scalar assignments and declarations (and the Enter/Leave of a parameterless call)
	 * that read no port, array, struct member or function (see {@link #isPureScalar}). Appending such
	 * statements at the end of a predecessor's body is sequential composition inside one cycle, which
	 * the back ends already implement for any straight-line code. Anything else keeps its own cycle.
	 */
	private void foldLoopEntries(FSM fsm) {
		for (Transition entry : loopEntries) {
			State source = entry.getSource();
			State header = entry.getTarget();
			if (source == null || header == null || source == header
					|| !fsm.getTransitions().contains(entry)
					|| source.getOutgoing().size() != 1
					|| !Schedule.isEmpty(entry.getScheduler())) {
				continue;
			}

			Action action = entry.getAction();
			if (!action.getInputPattern().isEmpty() || !action.getPeekPattern().isEmpty()
					|| !action.getOutputPattern().isEmpty()) {
				continue;
			}

			List<EObject> init = entry.getBody();
			if (init.isEmpty() || !isPureScalar(init)) {
				continue;
			}

			boolean keep = source == fsm.getInitialState();
			for (Edge edge : new ArrayList<>(source.getIncoming())) {
				Transition incoming = (Transition) edge;
				if (incoming == entry || getIfWithGotos(incoming.getBody()) != null) {
					// a body already ending in gotos (ExperimentalScheduler) cannot take statements
					// after it
					keep = true;
					continue;
				}
				incoming.getBody().addAll(init);
				incoming.setTarget(header);
			}

			if (!keep && source.getIncoming().isEmpty()) {
				fsm.remove(source);
			}
		}
	}

	/**
	 * Returns <code>true</code> if every object is an assignment to a scalar variable, a scalar
	 * declaration or the Enter/Leave of a call without parameters, reading only scalar variables,
	 * constants and literals (no port, array, struct member, function call or cross-instance
	 * reference).
	 */
	private static boolean isPureScalar(List<EObject> objects) {
		for (EObject object : objects) {
			if (object instanceof StatementAssign) {
				if (!isScalarRef(((StatementAssign) object).getTarget())) {
					return false;
				}
			} else if (object instanceof Variable) {
				Variable variable = (Variable) object;
				if (!variable.getDimensions().isEmpty() || CgUtil.isFunction(variable)
						|| CgUtil.isPort(variable)) {
					return false;
				}
			} else if (object instanceof Enter) {
				// the loop is in a called function. A call WITHOUT parameters only marks lines, so it
				// composes like two calls in one cycle do. Not one with parameters: Enter creates
				// the parameters' IR locals itself, without the declaration grouping
				// VariablePromoter needs when the same Enter lands in two actions, and the second
				// copy lost its store (`emit(k)` with `for (i = base; ...)`: the re-entry edge set
				// `i` but never `base`, wrong values on every back end)
				Enter enter = (Enter) object;
				Variable function = enter.getFunction() == null ? null : enter.getFunction().getVariable();
				if (function == null || !function.getParameters().isEmpty()
						|| !enter.getParameters().isEmpty()) {
					return false;
				}
				continue;
			} else if (object instanceof Leave) {
				continue;
			} else {
				return false;
			}

			for (Iterator<EObject> it = object.eAllContents(); it.hasNext();) {
				EObject child = it.next();
				if (child instanceof ExpressionVariable && !isScalarRef((ExpressionVariable) child)) {
					return false;
				}
			}
		}
		return true;
	}

	private static boolean isScalarRef(ExpressionVariable expr) {
		if (expr == null || expr.getSource() == null || expr.getSource().getObjects().size() != 1) {
			return false;
		}
		Variable variable = expr.getSource().getVariable();
		return variable != null && !CgUtil.isPort(variable) && !CgUtil.isFunction(variable)
				&& variable.getDimensions().isEmpty() && expr.getIndexes().isEmpty()
				&& expr.getSliceHigh() == null && expr.getMembers().isEmpty()
				&& expr.getReady() == null && expr.getParameters().isEmpty()
				&& expr.getPropertyName() == null;
	}

	/**
	 * Returns the last statement of {@code body} when it is an 'if' whose last branch is exactly one goto, or null.
	 */
	protected final StatementIf getIfWithGotos(EList<EObject> body) {
		if (!body.isEmpty()) {
			EObject last = body.get(body.size() - 1);
			if (last instanceof StatementIf) {
				StatementIf ifStmt = (StatementIf) last;
				boolean hasGoto = false;
				for (Branch branch : ifStmt.getBranches()) {
					Block branchBody = branch.getBody();
					if (branchBody == null) {
						// A parse error can leave a branch with NO body at all (a reserved word used
						// as a variable is enough: `int<32> out = ...; if (out < 0) out = 0;`).
						// Throwing here would print a scheduler error ABOVE the real diagnostic,
						// naming the wrong layer for one bad token in the source.
						// A bodyless branch is not "a branch that is exactly one goto": the
						// answer is no.
						hasGoto = false;
						break;
					}

					List<Statement> stmts = branchBody.getStmts();
					hasGoto = stmts.size() == 1 && stmts.get(0) instanceof StatementGoto;
				}

				if (hasGoto) {
					return ifStmt;
				}
			}
		}

		return null;
	}

	private void addMissingGotos(FSM fsm) {
		for (Transition transition : fsm.getTransitions()) {
			StatementGoto stGoto = AstUtil.gotoState(transition.getTarget());
			StatementIf stIf = getIfWithGotos(transition.getBody());
			if (stIf == null) {
				// no if, add unconditional goto
				transition.getBody().add(stGoto);
			} else {
				// otherwise, add a "else" branch
				Branch newBranch = CgFactory.eINSTANCE.createBranch();
				stIf.getBranches().add(newBranch);
				Block block = CgFactory.eINSTANCE.createBlock();
				newBranch.setBody(block);
				block.getStmts().add(stGoto);
			}
		}
	}

	/**
	 * Translates a multi-cycle if statement.
	 * 
	 * @param stmtIf
	 *            an 'if' statement that spans several cycles
	 */
	protected void translateMultiCycleIf(StatementIf stmtIf) {
		// must compute before any modification of the schedule
		// if no break is required, we will include the 'before' transition
		boolean breakRequired = isBreakRequired(stmtIf);

		Transition before = null;
		State fork;

		// updates fork
		if (breakRequired) {
			fork = schedule.fence();
		} else {
			before = schedule.getTransition();
			fork = before.getSource();
		}

		IfBehavior behavior = new IfBehaviorMulti(schedule, fork);
		Node forkNode = behavior.fork();

		// visits all branches
		List<CgExpression> previousConditions = new ArrayList<>();
		for (Branch branch : getBranches(stmtIf)) {
			behavior.startBranch(forkNode);
			Transition transition = schedule.getTransition();

			if (!breakRequired) {
				includePreamble(before, transition);
			}

			// reverse previous conditions
			CgExpression condition = expr(true);
			for (CgExpression previous : previousConditions) {
				// visit each previous condition as if it were reversed
				// to properly update peek patterns
				schedule.visitCondition(this, previous);
				condition = and(condition, not(previous));
			}

			// visit this branch's condition
			if (branch.getCondition() != null) {
				condition = and(condition, branch.getCondition());
				previousConditions.add(branch.getCondition());
			}

			// adds the condition to this scheduler
			transition.getScheduler().add(condition);

			// visits the branch
			schedule.visitBranch(this, branch);
		}

		// when no break is required, we must remove the 'before' transition and action
		if (!breakRequired) {
			schedule.getFsm().remove(before);
		}

		behavior.join(forkNode);
	}

	/**
	 * Translates a simple if statement (that does not span over multiple cycles).
	 * 
	 * @param stmtIf
	 *            an 'if' statement that fits in one cycle
	 */
	protected void translateSimpleIf(StatementIf stmtIf) {
		// don't actually associate any object when visiting branches
		// keep in mind that only the stmtIf will be associated (see below)
		// and it is developed later by the IfDeveloper
		boolean oldAssociate = associate;
		this.associate = false;

		if (schedule.hasMultipleTransitions()) {
			// After an `if` in which only some branches broke the cycle
			// (`if (c) { idle(3); }`, `if (c) { fence; }`), several transitions are open, and they
			// ARE the current node's children. The join below clears the fork's children, so run
			// on that node it wiped every open path: this `if`, everything after it and the
			// post-break path's way back to the loop start vanished from the design, on every back
			// end, silently. Register the branches' patterns on each open path instead -- a leaf,
			// whose children are only the ones this `if` itself adds.
			Node parent = schedule.getNode();
			for (Node leaf : openLeaves(parent)) {
				schedule.setNode(leaf);
				registerSimpleIfPatterns(stmtIf);
			}
			schedule.setNode(parent);
		} else {
			registerSimpleIfPatterns(stmtIf);
		}

		// set associate flag to true again, and associate this statement
		this.associate = oldAssociate;
		associate(stmtIf);
	}

	/**
	 * Visits the branches of a single-cycle `if` on the current node, so the reads and writes of
	 * every branch reach the current transition's action.
	 */
	private void registerSimpleIfPatterns(StatementIf stmtIf) {
		IfBehavior behavior = new IfBehaviorMono(schedule);
		Node fork = behavior.fork();
		for (Branch branch : stmtIf.getBranches()) {
			behavior.startBranch(fork);
			schedule.visitSimpleBranch(this, branch);
		}
		behavior.join(fork);
	}

	/**
	 * The open paths under {@code node}: leaves whose transition has no target yet. A target set
	 * by break/continue ends that path (see associate), so nothing more is scheduled on it.
	 */
	private static List<Node> openLeaves(Node node) {
		List<Node> leaves = new ArrayList<>();
		collectOpenLeaves(node, leaves);
		return leaves;
	}

	private static void collectOpenLeaves(Node node, List<Node> leaves) {
		if (!node.hasChildren()) {
			if (ScheduleFsm.getTransition(node).getTarget() == null) {
				leaves.add(node);
			}
			return;
		}
		for (Node child : node.getChildren()) {
			collectOpenLeaves(child, leaves);
		}
	}

}
