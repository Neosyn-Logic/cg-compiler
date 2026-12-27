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
import com.neosyn.core.transformations.Transformation;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;
import com.neosyn.neosynide.internal.generators.verilog.transformations.EarlyReturnEliminator;
import com.neosyn.neosynide.internal.generators.verilog.transformations.LoopReturnEliminator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;

/**
 * Inlines {@code const} function calls that would see a stale state register.
 *
 * <p>A {@code const} function that reads a state variable sees, in the language and in
 * the simulator, the value the variable has AT THE CALL: {@code x = a.read(); r.write(getx());}
 * writes the new {@code x}. Both HDL backends print the function as a Verilog {@code function} /
 * VHDL {@code function} that reads the state REGISTER, while the action's own reads of {@code x}
 * after the assignment use the in-pass value (StoreOnce). So the call saw the start-of-clock
 * value: r = 0 on the first vector, in iverilog and in GHDL.
 *
 * <p>This pass inlines a call into the action's body when, and only when, the callee reads
 * (directly or through the functions it calls) a state variable that the action may have
 * stored BEFORE the call. The inlined body is then an ordinary part of the action: StoreOnce,
 * SSA and the cleaner give its reads the in-pass value, as for any read in loop(). Every other
 * call stays a function, so the HDL of a design without the shape does not change.
 *
 * <p>The callee's returns are first brought to the end of their paths: a return inside a loop
 * (a {@code while}, or a {@code for} with a variable bound) with {@link LoopReturnEliminator},
 * then the early returns with {@link EarlyReturnEliminator}. A callee whose returns are still
 * not all at the end of their path is left as a call. Runs FIRST in both HDL pipelines, on the
 * body as built.
 */
public class StaleStateCallInliner extends Transformation {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/** Creates the transformation. */
	public StaleStateCallInliner() {
		super(null);
	}

	@Override
	public Void caseActor(Actor actor) {
		if (actor.getProcedures().isEmpty()) {
			return DONE;
		}
		for (Action action : actor.getActions()) {
			inlineStaleCalls(actor, action.getBody());
			inlineStaleCalls(actor, action.getCombinational());
		}
		return DONE;
	}

	private void inlineStaleCalls(Actor actor, Procedure caller) {
		if (caller == null) {
			return;
		}
		// one call at a time, then look again: an inlined body may itself hold a call that now
		// follows a store. Bounded: a callee never contains a call to itself.
		for (int round = 0; round < 1000; round++) {
			InstCall call = findStaleCall(actor, caller);
			if (call == null) {
				return;
			}
			inline(caller, call);
		}
	}

	/** The first call in {@code caller} whose callee reads state the caller stored before it. */
	private InstCall findStaleCall(Actor actor, Procedure caller) {
		Set<Var> stored = new HashSet<>();
		for (TreeIterator<EObject> it = caller.eAllContents(); it.hasNext();) {
			EObject object = it.next();
			if (object instanceof InstStore) {
				Var target = ((InstStore) object).getTarget().getVariable();
				if (isState(actor, target)) {
					stored.add(target);
				}
			} else if (object instanceof InstCall call && readsStoredState(actor, caller, call, stored)) {
				return call;
			}
		}
		return null;
	}

	/** Whether {@code call} can be inlined and its callee reads a state variable stored before it. */
	private boolean readsStoredState(Actor actor, Procedure caller, InstCall call, Set<Var> stored) {
		Set<Var> mayBeStored = new HashSet<>(stored);
		mayBeStored.addAll(stateStoredInEnclosingLoops(actor, caller, call));
		if (mayBeStored.isEmpty() || call.getProcedure() == null) {
			return false;
		}

		Set<Var> read = stateReads(actor, call.getProcedure(), new HashSet<>());
		read.retainAll(mayBeStored);
		return !read.isEmpty() && inlinable(call);
	}

	/** The state variables stored in a loop around {@code call}: a later store precedes it on the next pass. */
	private static Set<Var> stateStoredInEnclosingLoops(Actor actor, Procedure caller, InstCall call) {
		Set<Var> stored = new HashSet<>();
		for (EObject c = call.eContainer(); c != null && c != caller; c = c.eContainer()) {
			if (c instanceof BlockWhile) {
				for (InstStore store : EcoreHelper.getObjects(c, InstStore.class)) {
					if (isState(actor, store.getTarget().getVariable())) {
						stored.add(store.getTarget().getVariable());
					}
				}
			}
		}
		return stored;
	}

	/** The state variables {@code procedure} reads, directly or through the functions it calls. */
	private static Set<Var> stateReads(Actor actor, Procedure procedure, Set<Procedure> seen) {
		Set<Var> read = new HashSet<>();
		if (!seen.add(procedure)) {
			return read;
		}
		for (TreeIterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
			EObject object = it.next();
			if (object instanceof InstLoad) {
				Var source = ((InstLoad) object).getSource().getVariable();
				if (isState(actor, source)) {
					read.add(source);
				}
			} else if (object instanceof InstCall && ((InstCall) object).getProcedure() != null) {
				read.addAll(stateReads(actor, ((InstCall) object).getProcedure(), seen));
			}
		}
		return read;
	}

	private static boolean isState(Actor actor, Var var) {
		return var != null && var.eContainer() == actor && actor.getVariables().contains(var);
	}

	/** Whether the call sits in a block list and its callee's returns all end their paths, so it can be spliced. */
	private static boolean inlinable(InstCall call) {
		EObject block = call.eContainer();
		boolean inBlockList = block instanceof BlockBasic && block.eContainingFeature() != null
				&& block.eContainingFeature().isMany();
		if (!inBlockList) {
			return false;
		}
		if (call.getArguments().size() != call.getProcedure().getParameters().size()) {
			return false;
		}
		Procedure copy = prepare(call.getProcedure());
		boolean ok = returnsAtEnd(copy.getBlocks(), true);
		// the copy is thrown away: its uses of state variables must not stay on their use lists
		IrUtil.removeUses(copy);
		IrUtil.removeDefs(copy);
		return ok;
	}

	/** A copy of the callee with no statement after a return on any path, and no return in a loop. */
	private static Procedure prepare(Procedure callee) {
		Procedure copy = IrUtil.copy(callee);
		new LoopReturnEliminator().doSwitch(copy);
		new EarlyReturnEliminator().doSwitch(copy);
		return copy;
	}

	/**
	 * True when every return in {@code blocks} is the last thing on its path: the last
	 * instruction of a basic block that is last in its list, nested only in ifs that are
	 * themselves last (or followed by nothing but the end of the function), never in a loop.
	 */
	private static boolean returnsAtEnd(List<Block> blocks, boolean tail) {
		for (int i = 0; i < blocks.size(); i++) {
			Block block = blocks.get(i);
			boolean last = tail && i == blocks.size() - 1;
			boolean ok;
			if (block instanceof BlockBasic basic) {
				ok = basicReturnsAtEnd(basic, last);
			} else if (block instanceof BlockIf blockIf) {
				ok = ifReturnsAtEnd(blockIf, last);
			} else if (block instanceof BlockWhile) {
				// A return inside a loop never ends its path.
				ok = Iterables.isEmpty(EcoreHelper.getObjects(block, InstReturn.class));
			} else {
				ok = true;
			}
			if (!ok) {
				return false;
			}
		}
		return true;
	}

	/** A return in a basic block must be its last instruction, in the last block of the path. */
	private static boolean basicReturnsAtEnd(BlockBasic block, boolean last) {
		EList<Instruction> instructions = block.getInstructions();
		for (int j = 0; j < instructions.size(); j++) {
			boolean isLastInstruction = j == instructions.size() - 1;
			if (instructions.get(j) instanceof InstReturn && (!last || !isLastInstruction)) {
				return false;
			}
		}
		return true;
	}

	/** Both arms of an if end their paths, which the if does only when nothing follows it. */
	private static boolean ifReturnsAtEnd(BlockIf blockIf, boolean last) {
		boolean joinEmpty = blockIf.getJoinBlock() == null || blockIf.getJoinBlock().getInstructions().isEmpty();
		boolean armsAreTail = last && joinEmpty;
		return returnsAtEnd(blockIf.getThenBlocks(), armsAreTail) && returnsAtEnd(blockIf.getElseBlocks(), armsAreTail);
	}

	/** Replaces {@code call} by a copy of its callee's blocks, spliced into the caller's block list. */
	private static void inline(Procedure caller, InstCall call) {
		Procedure body = prepare(call.getProcedure());
		String prefix = call.getProcedure().getName() + "_";

		// The callee's parameters and locals become locals of the caller.
		List<Instruction> bindings = bindParameters(caller, call, body, prefix);
		for (Var local : new ArrayList<>(body.getLocals())) {
			adopt(caller, local, prefix);
		}

		// `return v` becomes `target = v`; nothing follows it on its path (see prepare).
		Var target = call.getTarget() == null ? null : call.getTarget().getVariable();
		replaceReturns(body, target);

		spliceBlocks(call, body, bindings);
	}

	/** Moves the callee's parameters into the caller and returns the assignments of the arguments to them. */
	private static List<Instruction> bindParameters(Procedure caller, InstCall call, Procedure body, String prefix) {
		List<Instruction> bindings = new ArrayList<>();
		List<Var> parameters = new ArrayList<>(body.getParameters());
		List<Expression> arguments = new ArrayList<>(call.getArguments());
		for (int i = 0; i < parameters.size(); i++) {
			Var parameter = parameters.get(i);
			parameter.setAssignable(true);
			adopt(caller, parameter, prefix);
			bindings.add(ir.createInstAssign(parameter, arguments.get(i)));
		}
		return bindings;
	}

	/** Turns each return of {@code body} into an assignment to {@code target}, or removes it. */
	private static void replaceReturns(Procedure body, Var target) {
		List<InstReturn> returns = new ArrayList<>();
		for (TreeIterator<EObject> it = body.eAllContents(); it.hasNext();) {
			EObject object = it.next();
			if (object instanceof InstReturn) {
				returns.add((InstReturn) object);
			}
		}

		for (InstReturn ret : returns) {
			Expression value = ret.getValue();
			if (target != null && value != null) {
				InstAssign assign = ir.createInstAssign(target, value);
				assign.setLineNumber(ret.getLineNumber());
				EList<Instruction> list = ((BlockBasic) ret.eContainer()).getInstructions();
				list.set(list.indexOf(ret), assign);
			} else {
				IrUtil.delete(ret);
			}
		}
	}

	/** Splits the caller's block at the call: [before + bindings] [callee blocks] [after]. */
	private static void spliceBlocks(InstCall call, Procedure body, List<Instruction> bindings) {
		BlockBasic block = (BlockBasic) call.eContainer();
		EList<Instruction> instructions = block.getInstructions();
		int at = instructions.indexOf(call);
		BlockBasic after = ir.createBlockBasic();
		while (instructions.size() > at + 1) {
			after.getInstructions().add(instructions.remove(at + 1));
		}
		IrUtil.delete(call);
		instructions.addAll(bindings);

		@SuppressWarnings("unchecked")
		EList<Block> list = (EList<Block>) block.eContainer().eGet(block.eContainingFeature());
		int position = list.indexOf(block) + 1;
		List<Block> inlined = new ArrayList<>(body.getBlocks());
		list.addAll(position, inlined);
		list.add(position + inlined.size(), after);
	}

	/** Moves {@code var} into the caller's locals under a name no other local has. */
	private static void adopt(Procedure caller, Var var, String prefix) {
		String hint = prefix + var.getName();
		String name = hint;
		for (int i = 0; caller.getLocal(name) != null; i++) {
			name = hint + "_" + i;
		}
		var.setName(name);
		caller.getLocals().add(var);
	}
}
