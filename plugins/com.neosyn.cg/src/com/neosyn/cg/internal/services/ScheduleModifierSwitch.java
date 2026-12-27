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
import static com.neosyn.cg.CgConstants.PROP_READ;
import static com.neosyn.cg.CgConstants.PROP_READY;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.StatementFence;
import com.neosyn.cg.cg.StatementIdle;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Variable;

/**
 * This class defines a switch that visits a statement and returns true if it (or any expression or
 * statement it contains) may be a schedule modifier like fence and idle, and any action on a port
 * (available, read, write).
 */
public class ScheduleModifierSwitch extends BoolCxSwitch {

	@Override
	public Boolean caseExpressionVariable(ExpressionVariable expr) {
		String prop = expr.getPropertyName();
		if (PROP_AVAILABLE.equals(prop) || PROP_READY.equals(prop)) {
			return true;
		}
		if (PROP_READ.equals(prop) && counts(expr.getSource().getVariable(), false)) {
			return true;
		}

		Variable variable = expr.getSource().getVariable();
		if (CgUtil.isFunctionNotConstant(variable)) {
			// A call to a function with side effects is always a schedule modifier. Only
			// the scheduler inlines a call (Enter / body / Leave); an `if` or loop that is translated
			// whole drops the callee's body: `if (g) { bump(); }` with `bump() { n += 3; }` never
			// updated `n`, in the simulator and in the HDL, with no message. Visiting the callee
			// was not enough: a callee that only assigns state touches no port.
			// Exception: IfSimpleSwitch lets an `if` keep a call to a void function of
			// assignments and `if`s, because ActorTransformer inlines that call where the `if` is
			// translated whole.
			return true;
		}

		return super.caseExpressionVariable(expr);
	}

	@Override
	public Boolean caseStatementFence(StatementFence stmt) {
		return true;
	}

	@Override
	public Boolean caseStatementIdle(StatementIdle stmt) {
		return true;
	}

	@Override
	public Boolean caseStatementWrite(StatementWrite stmt) {
		if (stmt.getPort() != null && !counts(stmt.getPort().getVariable(), true)) {
			return super.caseStatementWrite(stmt); // the value may still read a port
		}
		return true;
	}

	/**
	 * Whether a read of ({@code write} false) or a write to this port is a schedule modifier. Always
	 * here; {@link IfSimpleSwitch} exempts some, for the {@code if} decision only.
	 */
	protected boolean counts(Variable port, boolean write) {
		return true;
	}

}