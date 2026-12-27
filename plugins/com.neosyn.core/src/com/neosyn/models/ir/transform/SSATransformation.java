/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.transform;

import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.BlockWhile;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstPhi;
import com.neosyn.models.ir.InstReturn;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * This class converts the given actor to SSA form.
 * 
 */
public class SSATransformation extends AbstractIrVisitor {

	/**
	 * Branch, join block and loop of the enclosing statement, saved while a nested statement is visited.
	 */
	private record Enclosing(int branch, BlockBasic join, BlockWhile loop) {
	}

	/**
	 * Index of the branch being visited (0 outside a branch).
	 */
	private int branch;

	/**
	 * Maps a variable name to a local variable (used when creating new definitions).
	 */
	private Map<String, Var> definitions;

	/**
	 * Join block (if any).
	 */
	private BlockBasic join;

	/**
	 * Contains the current while block being treated (if any).
	 */
	private BlockWhile loop;

	/**
	 * Maps a variable name to a local variable (used when replacing uses).
	 */
	private Map<String, Var> uses;

	/**
	 * Creates a new SSA transformation.
	 */
	public SSATransformation() {
		definitions = new HashMap<String, Var>();
		uses = new HashMap<String, Var>();
	}

	/**
	 * Commits the phi assignments in the given join block.
	 * 
	 * @param innerJoin
	 *            a basic block that contains phi assignments
	 */
	private void commitPhi(BlockBasic innerJoin) {
		for (Instruction instruction : innerJoin.getInstructions()) {
			InstPhi phi = (InstPhi) instruction;
			Var oldVar = phi.getOldVariable();
			Var newVar = phi.getTarget().getVariable();

			// updates the current value of "var"
			uses.put(oldVar.getName(), newVar);

			if (join != null) {
				insertPhi(oldVar, newVar);
			}

			// remove reference to old variable in phi
			phi.setOldVariable(null);
		}
	}

	/**
	 * Inserts a phi in the (current) join block.
	 * 
	 * @param oldVar
	 *            old variable
	 * @param newVar
	 *            new variable
	 */
	private void insertPhi(Var oldVar, Var newVar) {
		// Reuse the phi that already merges this variable in the join block, else create one.
		InstPhi phi = findPhi(oldVar.getName());
		if (phi == null) {
			phi = createPhi(oldVar);
		}

		// The value coming from the current branch is the new definition.
		IrUtil.removeUses(phi.getValues().get(branch - 1));
		phi.getValues().set(branch - 1, IrFactory.eINSTANCE.createExprVar(newVar));
	}

	/**
	 * Returns the phi of the join block that merges the variable of the given name, or {@code null}.
	 */
	private InstPhi findPhi(String name) {
		for (Instruction instruction : join.getInstructions()) {
			if (instruction.isInstPhi()) {
				InstPhi candidate = (InstPhi) instruction;
				if (candidate.getTarget().getVariable().getName().equals(name)) {
					return candidate;
				}
			}
		}
		return null;
	}

	/**
	 * Creates the phi that merges the given variable in the join block; inside a loop the uses of the variable
	 * in the loop now read the phi.
	 */
	private InstPhi createPhi(Var oldVar) {
		Var target = newDefinition(oldVar);
		List<Expression> values = new ArrayList<Expression>(2);
		values.add(IrFactory.eINSTANCE.createExprVar(oldVar));
		values.add(IrFactory.eINSTANCE.createExprVar(oldVar));

		InstPhi phi = IrFactory.eINSTANCE.createInstPhi(target, values);
		phi.setOldVariable(oldVar);
		join.add(phi);

		if (loop != null) {
			redirectLoopUses(oldVar, target);
		}
		return phi;
	}

	/**
	 * Makes the uses of the old variable inside the current loop read the loop's phi instead.
	 */
	private void redirectLoopUses(Var oldVar, Var target) {
		for (Use use : new ArrayList<Use>(oldVar.getUses())) {
			Block block = EcoreHelper.getContainerOfType(use, Block.class);

			// Only the uses that are in the loop change.
			if (block != join && EcoreUtil.isAncestor(loop, block)) {
				use.setVariable(target);
			}
		}
	}

	/**
	 * Creates a new definition based on the given old variable.
	 * 
	 * @param oldVar
	 *            a variable
	 * @return a new definition based on the given old variable
	 */
	private Var newDefinition(Var oldVar) {
		String name = oldVar.getName();

		// get index
		int index;
		if (definitions.containsKey(name)) {
			index = definitions.get(name).getIndex() + 1;
		} else {
			index = 1;
		}

		// create new variable
		Var newVar = IrFactory.eINSTANCE.createVar(oldVar.getLineNumber(), oldVar.getType(), name,
				oldVar.isAssignable(), index);
		procedure.getLocals().add(newVar);
		definitions.put(name, newVar);

		return newVar;
	}

	/**
	 * Replaces the definition created.
	 * 
	 * @param def
	 *            a definition
	 */
	private void replaceDef(Def def) {
		if (def == null) { // def may be null in InstCall
			return;
		}

		Var target = def.getVariable();
		if (target.getType().isArray()) {
			// only replace definitions of scalars
			return;
		}

		// oldVar is the value of the variable before the assignment
		String name = target.getName();
		Var oldVar = uses.get(name);
		if (oldVar == null) {
			// may be null if the variable is used without having been assigned first
			// happens with function parameters for instance
			oldVar = target;
		}

		Var newTarget = newDefinition(target);
		uses.put(name, newTarget);

		if (branch != 0) {
			insertPhi(oldVar, newTarget);
		}

		def.setVariable(newTarget);
	}

	/**
	 * Replaces uses in the given object.
	 * 
	 * @param object
	 *            an object
	 */
	protected void replaceUses(EObject object) {
		for (Use use : EcoreHelper.getObjects(object, Use.class)) {
			Var oldVar = use.getVariable();
			if (oldVar.isLocal()) {
				Var newVar = uses.get(oldVar.getName());
				if (newVar != null) {
					// newVar may be null if oldVar is a function parameter
					// for instance
					use.setVariable(newVar);
				}
			}
		}
	}

	/**
	 * Replaces uses of oldVar by newVar in the given objects.
	 * 
	 * @param objects
	 *            a list of objects
	 */
	private void replaceUses(List<? extends EObject> objects) {
		for (EObject object : objects) {
			replaceUses(object);
		}
	}

	/**
	 * Restore variables that were concerned by phi assignments.
	 */
	private void restoreVariables() {
		for (Instruction instruction : join.getInstructions()) {
			InstPhi phi = (InstPhi) instruction;
			Var oldVar = phi.getOldVariable();
			uses.put(oldVar.getName(), oldVar);
		}
	}

	@Override
	public Void caseInstAssign(InstAssign assign) {
		replaceUses(assign.getValue());
		replaceDef(assign.getTarget());
		return null;
	}

	@Override
	public Void caseInstCall(InstCall call) {
		replaceUses(call.getArguments());
		replaceDef(call.getTarget());
		return null;
	}

	@Override
	public Void caseBlockIf(BlockIf blockIf) {
		// The enclosing statement's state comes back once this one is done.
		Enclosing enclosing = enter();

		replaceUses(blockIf.getCondition());

		join = blockIf.getJoinBlock();
		loop = null;

		// The then branch starts from the values defined before the statement.
		branch = 1;
		visit(blockIf.getThenBlocks());
		restoreVariables();

		branch = 2;
		visit(blockIf.getElseBlocks());

		leave(enclosing);
		return null;
	}

	/**
	 * Saves the state of the enclosing statement before a nested one changes it.
	 */
	private Enclosing enter() {
		return new Enclosing(branch, join, loop);
	}

	/**
	 * Restores the state of the enclosing statement and commits the phi assignments of the statement just left.
	 */
	private void leave(Enclosing enclosing) {
		BlockBasic innerJoin = join;
		branch = enclosing.branch();
		join = enclosing.join();
		loop = enclosing.loop();
		commitPhi(innerJoin);
	}

	@Override
	public Void caseInstLoad(InstLoad load) {
		replaceUses(load.getIndexes());
		replaceDef(load.getTarget());
		return null;
	}

	@Override
	public Void caseProcedure(Procedure procedure) {
		definitions.clear();
		uses.clear();
		branch = 0;
		return super.caseProcedure(procedure);
	}

	@Override
	public Void caseInstReturn(InstReturn returnInstr) {
		Expression value = returnInstr.getValue();
		if (value != null) {
			replaceUses(value);
		}
		return null;
	}

	@Override
	public Void caseInstStore(InstStore store) {
		replaceUses(store.getIndexes());
		replaceUses(store.getValue());
		return null;
	}

	@Override
	public Void caseBlockWhile(BlockWhile blockWhile) {
		// The enclosing statement's state comes back once this one is done.
		Enclosing enclosing = enter();

		replaceUses(blockWhile.getCondition());

		branch = 2;
		join = blockWhile.getJoinBlock();
		loop = blockWhile;

		visit(blockWhile.getBlocks());

		leave(enclosing);
		return null;
	}

}
