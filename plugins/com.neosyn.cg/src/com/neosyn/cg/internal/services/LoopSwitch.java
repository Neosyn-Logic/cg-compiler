/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.services;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Statement;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;

/**
 * This class defines a switch that extends the statement switch to handle loops. It returns true if
 * a loop is complex (i.e. if it is not compile-time unrollable).
 */
public class LoopSwitch extends ScheduleModifierSwitch {

	private Entity entity;

	private IInstantiator instantiator;

	/**
	 * Creates a switch that judges loops of {@code entity}.
	 *
	 * @param instantiator evaluates the bounds
	 * @param entity the entity the loops belong to
	 */
	public LoopSwitch(IInstantiator instantiator, Entity entity) {
		this.instantiator = instantiator;
		this.entity = entity;
	}

	@Override
	public Boolean caseStatementLoop(StatementLoop stmt) {
		// A loop whose body holds cycle modifiers or other complex loops is complex.
		boolean bodyIsSimple = !super.caseStatementLoop(stmt);
		Statement init = stmt.getInit();
		boolean hasHeader = init != null && stmt.getAfter() != null;
		if (!bodyIsSimple || !hasHeader) {
			return true;
		}

		if (init instanceof StatementAssign) {
			return isComplexAfterAssign((StatementAssign) init, stmt);
		}
		if (init instanceof StatementVariable) {
			return isComplexAfterDeclaration((StatementVariable) init, stmt);
		}
		return true;
	}

	/** {@code for (i = 0; ...)}: the loop is simple when the local counter starts at a known value. */
	private boolean isComplexAfterAssign(StatementAssign assign, StatementLoop stmt) {
		Variable variable = assign.getTarget().getSource().getVariable();
		if (CgUtil.isLocal(variable)) {
			Object value = instantiator.evaluate(entity, assign.getValue());
			if (value != null) {
				return checkBounds(variable, stmt.getCondition());
			}
		}
		return true;
	}

	/** {@code for (int i = 0; ...)}: the loop is simple when every counter starts at a known value and is bounded. */
	private boolean isComplexAfterDeclaration(StatementVariable declaration, StatementLoop stmt) {
		for (Variable variable : declaration.getVariables()) {
			Object value = instantiator.evaluate(entity, variable.getValue());
			if (value == null || checkBounds(variable, stmt.getCondition())) {
				return true;
			}
		}
		return false;
	}

	private boolean checkBounds(Variable variable, CgExpression condition) {
		if (condition instanceof ExpressionBinary) {
			ExpressionBinary exprBin = (ExpressionBinary) condition;
			CgExpression left = exprBin.getLeft();
			CgExpression right = exprBin.getRight();

			if (left instanceof ExpressionVariable) {
				ExpressionVariable exprVar = (ExpressionVariable) left;
				boolean testsTheCounter = exprVar.getSource().getVariable() == variable
						&& exprVar.getIndexes().isEmpty();
				if (testsTheCounter && instantiator.evaluate(entity, right) != null) {
					// The counter is compared with a known bound: the loop is not complex.
					return false;
				}
			}
		}

		return true;
	}
}