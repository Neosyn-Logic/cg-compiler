/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog;

import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Var;
import org.eclipse.emf.ecore.EObject;

/**
 * An {@code InstAssign}, or an {@code InstStore} with no index into a variable that is not an array, prints as
 * {@code name = value;} (or {@code <=}): one scalar, written whole, no side effect.
 */
public final class ScalarWrite {

	private ScalarWrite() {
	}

	/** The variable written by {@code inst} when it is a plain scalar write, else null. */
	public static Var target(EObject inst) {
		if (inst instanceof InstAssign) {
			return ((InstAssign) inst).getTarget().getVariable();
		}
		if (inst instanceof InstStore) {
			InstStore store = (InstStore) inst;
			Var v = store.getTarget().getVariable();
			if (store.getIndexes().isEmpty() && v != null && !v.getType().isArray()) {
				return v;
			}
		}
		return null;
	}

	/** The value written by {@code inst}; call only when {@link #target} is not null. */
	public static Expression value(EObject inst) {
		return inst instanceof InstAssign ? ((InstAssign) inst).getValue() : ((InstStore) inst).getValue();
	}
}
