/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import static com.neosyn.models.util.SwitchUtil.DONE;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.neosyn.core.transformations.Transformation;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.ExprBinary;
import com.neosyn.models.ir.ExprBool;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.ExprResize;
import com.neosyn.models.ir.ExprTypeConv;
import com.neosyn.models.ir.ExprUnary;
import com.neosyn.models.ir.ExprVar;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpUnary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * The {@code ready} of a stream input read inside an arm guarded by the port's own
 * {@code available()}.
 *
 * <p>The scheduler keeps such a read inside its {@code if}, out of every input pattern
 * (GuardedStreamRead decides when; Schedule marks the port on the actor), so AddReadyAssignments,
 * which works from the patterns, never raises its ready. A held producer counts the value as taken
 * on {@code valid && ready}, so ready must be high exactly in the cycles the arm runs. This pass
 * stores, in the combinational procedure of each action that reads the port,
 * {@code ready = armCond ? 1 : !valid} -- the else is the default action's back-pressure, what the
 * split form did while another branch's action fired. {@code armCond} is the OR, over the action's
 * reads of the port, of each read's path condition, rebuilt over state variables and valids.
 *
 * <p>FIRST in the HDL pipelines, on the body as ActorTransformer built it: CodeCleaner folds a
 * read's load into its uses, and drops it when the value is discarded, after which the read cannot
 * be found. GuardedStreamRead admitted the {@code if} only when every condition on the way reads
 * literals, valids and state variables not stored before it; this proves that again here -- a
 * local is followed to the state variable or valid it was loaded from -- and stops with an internal
 * error when it cannot: the two rules must agree.
 *
 * <p>In a task WITH a stream output: its stream inputs have a 1-deep skid buffer
 * (AddBufferedInputs), which an action that takes the value clears at the end of its body. The
 * merged action runs on cycles the arm does not, so the clear goes HERE, right after the read,
 * inside the arm -- and AddBufferedInputs leaves the port out of its end-of-body clear. The
 * {@code 1} of the ready is then not the whole story: AddReadyAssignments replaces it with what the
 * split action would have stored (the slot of the outputs this action writes, {@code !stall}) and
 * the else with the default action's {@code !stall && !valid}. In the bytecode pipeline this pass
 * runs too, for the clear only ({@code hdl = false}): the simulator derives ready itself
 * (emitStreamReady).
 */
public class GuardedStreamReady extends Transformation {

	/**
	 * Actor property written by the scheduler ({@code Schedule.PROP_GUARDED_STREAM_READS}, in
	 * com.neosyn.cg, which this plugin does not see): the names of the stream inputs read under
	 * their own {@code available()}.
	 */
	static final String PROP_GUARDED_STREAM_READS = "cgGuardedStreamReads";

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/** False in the bytecode pipeline: only the skid-buffer clears, no ready store. */
	private final boolean hdl;

	/** Creates the transformation for the HDL pipelines (clears and ready stores). */
	public GuardedStreamReady() {
		this(true);
	}

	/** Creates the transformation; {@code hdl} is false in the bytecode pipeline (clears only). */
	public GuardedStreamReady(boolean hdl) {
		super(null);
		this.hdl = hdl;
	}

	@Override
	public Void caseActor(Actor actor) {
		Set<Port> guarded = guardedPorts(actor);
		if (guarded.isEmpty()) {
			return DONE;
		}

		// AddBufferedInputs gives every stream input a skid buffer exactly when there is a stream output.
		boolean buffered = !Iterables.isEmpty(DpnFactory.eINSTANCE.getReadyPorts(actor.getOutputs()));
		if (!hdl && !buffered) {
			// The simulator reads an unbuffered input directly, with nothing to clear.
			return DONE;
		}

		for (Action action : actor.getActions()) {
			if (action.getBody() != null && action.getCombinational() != null) {
				transformAction(actor, action, guarded, buffered);
			}
		}

		return DONE;
	}

	private void transformAction(Actor actor, Action action, Set<Port> guarded, boolean buffered) {
		// Ports the pattern already lists are handled by the ordinary ready logic.
		Set<Port> ports = new LinkedHashSet<>(guarded);
		ports.removeAll(action.getInputPattern().getPorts());
		if (ports.isEmpty()) {
			return;
		}

		ArmFinder finder = new ArmFinder(actor, ports, action);
		Map<Port, Expression> arms = finder.find();

		if (buffered) {
			for (Map.Entry<Instruction, Port> read : finder.reads.entrySet()) {
				clearAfter(actor, read.getKey(), read.getValue());
			}
		}

		if (hdl) {
			storeReady(action, arms);
		}
	}

	/** Stores {@code ready = armCond ? 1 : !valid} for each guarded port of the action. */
	private static void storeReady(Action action, Map<Port, Expression> arms) {
		BlockBasic block = action.getCombinational().getLast();
		for (Map.Entry<Port, Expression> arm : arms.entrySet()) {
			Port port = arm.getKey();
			Var ready = port.getAdditionalOutputs().get(0);
			Var valid = port.getAdditionalInputs().get(0);

			// NOT folded when the arm is `din.available()` alone (`valid ? 1 : !valid` is 1): a
			// constant store leaves `always @(*)` with nothing to wake on, so iverilog never ran it
			// and ready stayed X (the 8088 hung). The tautology keeps the valid in the sensitivity.
			block.add(ir.createInstStore(ready,
					ir.createExprTernary(arm.getValue(), ir.createExprBool(true), ir.not(valid))));
		}
	}

	/**
	 * Clears {@code port}'s skid buffer right after its read {@code read}: in the arm, so only a cycle
	 * that takes the value empties it. The skid-buffer valid is AddBufferedInputs' variable, created
	 * here under its name ({@code internal_<valid>}), which AddBufferedInputs then adopts.
	 */
	private static void clearAfter(Actor actor, Instruction read, Port port) {
		Var valid = port.getAdditionalInputs().get(0);
		String name = AddBufferedInputs.internalName(valid);
		Var internal = actor.getVariable(name);
		if (internal == null) {
			internal = ir.createVar(valid.getType(), name, true);
			actor.getVariables().add(internal);
		}
		BlockBasic block = (BlockBasic) read.eContainer();
		block.getInstructions().add(block.getInstructions().indexOf(read) + 1,
				ir.createInstStore(read.getLineNumber(), internal, ir.createExprBool(false)));
	}

	/** The stream inputs of {@code actor} the scheduler read inside their {@code if} (Schedule marks them). */
	public static Set<Port> guardedPorts(Actor actor) {
		Set<Port> guarded = new LinkedHashSet<>();
		if (actor.getProperties() == null || !actor.getProperties().has(PROP_GUARDED_STREAM_READS)) {
			return guarded;
		}
		JsonArray names = actor.getProperties().getAsJsonArray(PROP_GUARDED_STREAM_READS);
		for (JsonElement e : names) {
			for (Port port : actor.getInputs()) {
				if (e.getAsString().equals(port.getName()) && port.getInterface().isSyncReady()) {
					guarded.add(port);
				}
			}
		}
		return guarded;
	}

	/**
	 * Walks an action body in program order and returns, per guarded port, the OR of the path
	 * conditions of its loads, rebuilt over state variables and valids.
	 */
	private static final class ArmFinder {
		private final Set<Var> state;
		private final Set<Var> valids = new HashSet<>();
		private final Set<Port> guarded;
		private final Action action;
		/** Local to the state variable or valid it was loaded from, before any store to it. */
		private final Map<Var, Var> loadedFrom = new HashMap<>();
		/** Local to the (pure) expression it was assigned, checked where it was assigned. */
		private final Map<Var, Expression> assigned = new HashMap<>();
		private final Set<Var> stored = new HashSet<>();
		private final Set<Var> storedInLoop = new HashSet<>();
		/** The enclosing ifs, innermost on top: condition (null when not pure there), and the arm taken. */
		private final Deque<Object[]> path = new ArrayDeque<>();
		private final Map<Port, Expression> arms = new LinkedHashMap<>();
		/** Each read of a guarded port, in program order. */
		final Map<Instruction, Port> reads = new LinkedHashMap<>();

		ArmFinder(Actor actor, Set<Port> guarded, Action action) {
			this.state = new HashSet<>(actor.getVariables());
			for (Port port : actor.getInputs()) {
				if (port.getInterface() != null && port.getInterface().isSync()
						&& !port.getAdditionalInputs().isEmpty()) {
					valids.add(port.getAdditionalInputs().get(0));
				}
			}
			this.guarded = guarded;
			this.action = action;
		}

		Map<Port, Expression> find() {
			collectLoopStores(action.getBody().getBlocks(), false);
			walk(action.getBody().getBlocks(), false);
			return arms;
		}

		private IllegalStateException fail(String why) {
			return new IllegalStateException("internal error (TRAPS T45 step 3): in " + action.getName()
					+ ", a stream read kept inside its if " + why
					+ " -- GuardedStreamRead and GuardedStreamReady disagree");
		}

		private void walk(List<Block> blocks, boolean inLoop) {
			for (Block b : blocks) {
				if (b instanceof BlockBasic) {
					for (Instruction i : ((BlockBasic) b).getInstructions()) {
						visit(i, inLoop);
					}
				} else if (b instanceof BlockIf) {
					walkIf((BlockIf) b, inLoop);
				} else if (b instanceof BlockWhile) {
					walk(((BlockWhile) b).getBlocks(), true);
					if (((BlockWhile) b).getJoinBlock() != null) {
						walk(List.of(((BlockWhile) b).getJoinBlock()), inLoop);
					}
				}
			}
		}

		private void walkIf(BlockIf bi, boolean inLoop) {
			Expression cond = isPure(bi.getCondition()) ? bi.getCondition() : null;

			// Stores are path-sensitive: what the then arm stores does not happen on the else path,
			// whose conditions read the cycle-start values (`if (skip && v) skip = false; else if
			// (!skip && v)`).
			Set<Var> before = new HashSet<>(stored);
			walkArm(bi.getThenBlocks(), cond, true, inLoop);
			final Set<Var> afterThen = new HashSet<>(stored);

			stored.clear();
			stored.addAll(before);
			walkArm(bi.getElseBlocks(), cond, false, inLoop);
			stored.addAll(afterThen);

			if (bi.getJoinBlock() != null) {
				walk(List.of(bi.getJoinBlock()), inLoop);
			}
		}

		private void walkArm(List<Block> blocks, Expression cond, boolean thenArm, boolean inLoop) {
			path.push(new Object[] { cond, thenArm });
			walk(blocks, inLoop);
			path.pop();
		}

		/**
		 * The guarded port {@code i} reads, or null. ActorTransformer builds a read as {@code x = din}
		 * (an assignment whose value uses the port), or as a load from it.
		 */
		private Port readOf(Instruction i) {
			if (i instanceof InstLoad && guarded.contains(((InstLoad) i).getSource().getVariable())) {
				return (Port) ((InstLoad) i).getSource().getVariable();
			}
			for (ExprVar ev : EcoreHelper.getObjects(i, ExprVar.class)) {
				Var v = ev.getUse().getVariable();
				if (v instanceof Port && guarded.contains(v)) {
					return (Port) v;
				}
			}
			return null;
		}

		private void visit(Instruction i, boolean inLoop) {
			Port read = readOf(i);
			if (read != null) {
				arm(read, inLoop);
				reads.put(i, read);
			} else if (i instanceof InstLoad) {
				noteLoad((InstLoad) i);
			} else if (i instanceof InstAssign) {
				noteAssign((InstAssign) i);
			}
			storesOf(i, stored, new HashSet<>());
		}

		/** Remembers a local loaded from a valid or a not-yet-stored state variable. */
		private void noteLoad(InstLoad load) {
			Var source = load.getSource().getVariable();
			Var target = load.getTarget().getVariable();
			boolean singleDef = target != null && target.getDefs().size() == 1;
			boolean sourceIsStable = valids.contains(source) || state.contains(source) && clean(source);
			if (load.getIndexes().isEmpty() && singleDef && sourceIsStable) {
				loadedFrom.put(target, source);
			}
		}

		/** Remembers a local assigned a pure expression once. */
		private void noteAssign(InstAssign assign) {
			Var target = assign.getTarget().getVariable();
			if (target != null && target.isLocal() && target.getDefs().size() == 1 && isPure(assign.getValue())) {
				assigned.put(target, assign.getValue());
			}
		}

		/** Records the path condition of a read of {@code port} here. */
		private void arm(Port port, boolean inLoop) {
			if (inLoop) {
				throw fail("is in a loop");
			}
			Expression arm = ir.createExprBool(true);
			// outermost first, so the condition reads in source order
			for (Iterator<Object[]> it = path.descendingIterator(); it.hasNext();) {
				Object[] entry = it.next();
				if (entry[0] == null) {
					throw fail("is under a condition the combinational process cannot evaluate");
				}
				Expression c = rebuild((Expression) entry[0]);
				// `true` on the left: ir.and folds it away
				arm = ir.and(arm, Boolean.TRUE.equals(entry[1]) ? c : ir.createExprUnary(OpUnary.LOGIC_NOT, c));
			}
			arms.merge(port, arm, (a, b) -> ir.or(a, b));
		}

		private boolean clean(Var stateVar) {
			return !stored.contains(stateVar) && !storedInLoop.contains(stateVar);
		}

		/** Literals, operators, casts, valids, state variables not stored yet, locals that hold one of those. */
		private boolean isPure(Expression e) {
			if (e instanceof ExprBool || e instanceof ExprInt) {
				return true;
			}
			if (e instanceof ExprUnary) {
				return isPure(((ExprUnary) e).getExpr());
			}
			if (e instanceof ExprBinary) {
				return isPure(((ExprBinary) e).getE1()) && isPure(((ExprBinary) e).getE2());
			}
			if (e instanceof ExprResize) {
				return isPure(((ExprResize) e).getExpr());
			}
			if (e instanceof ExprTypeConv) {
				return isPure(((ExprTypeConv) e).getExpr());
			}
			if (e instanceof ExprVar) {
				Var v = ((ExprVar) e).getUse().getVariable();
				if (v == null) {
					return false;
				}
				if (v.isLocal()) {
					return loadedFrom.containsKey(v) || assigned.containsKey(v);
				}
				return valids.contains(v) || state.contains(v) && clean(v);
			}
			return false;
		}

		/** A fresh copy of the pure {@code e}, every local replaced by what it holds. */
		private Expression rebuild(Expression e) {
			Expression copy = IrUtil.copy(e);
			if (copy instanceof ExprVar) {
				return substitute((ExprVar) copy);
			}
			for (ExprVar ev : Lists.newArrayList(EcoreHelper.getObjects(copy, ExprVar.class))) {
				Var v = ev.getUse().getVariable();
				if (v != null && v.isLocal()) {
					EcoreUtil.replace(ev, substitute(ev));
				}
			}
			return copy;
		}

		private Expression substitute(ExprVar ev) {
			Var v = ev.getUse().getVariable();
			if (v == null || !v.isLocal()) {
				return ev;
			}
			Expression with;
			if (loadedFrom.containsKey(v)) {
				with = ir.createExprVar(loadedFrom.get(v));
			} else if (assigned.containsKey(v)) {
				with = rebuild(assigned.get(v));
			} else {
				throw fail("reads a local the combinational process cannot see: " + v.getName());
			}
			IrUtil.removeUses(ev);
			return with;
		}

		private void collectLoopStores(List<Block> blocks, boolean inLoop) {
			for (Block b : blocks) {
				if (b instanceof BlockBasic) {
					if (inLoop) {
						for (Instruction i : ((BlockBasic) b).getInstructions()) {
							storesOf(i, storedInLoop, new HashSet<>());
						}
					}
				} else if (b instanceof BlockIf) {
					collectLoopStores(((BlockIf) b).getThenBlocks(), inLoop);
					collectLoopStores(((BlockIf) b).getElseBlocks(), inLoop);
				} else if (b instanceof BlockWhile) {
					collectLoopStores(((BlockWhile) b).getBlocks(), true);
				}
			}
		}

		/** Adds to {@code out} every non-local variable {@code i} may store, calls included. */
		private static void storesOf(Instruction i, Set<Var> out, Set<Procedure> seen) {
			if (i instanceof InstStore) {
				Var v = ((InstStore) i).getTarget().getVariable();
				if (v != null) {
					out.add(v);
				}
			} else if (i instanceof InstCall) {
				Procedure callee = ((InstCall) i).getProcedure();
				if (callee != null && seen.add(callee)) {
					for (InstStore st : EcoreHelper.getObjects(callee, InstStore.class)) {
						if (st.getTarget().getVariable() != null) {
							out.add(st.getTarget().getVariable());
						}
					}
					for (InstCall c : EcoreHelper.getObjects(callee, InstCall.class)) {
						storesOf(c, out, seen);
					}
				}
			}
		}
	}

}
