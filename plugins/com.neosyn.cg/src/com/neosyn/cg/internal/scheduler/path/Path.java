/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.scheduler.path;

import com.google.common.base.Function;
import com.google.common.base.Joiner;
import com.google.common.collect.Iterables;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.services.CgPrinter;
import com.neosyn.models.node.Node;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/**
 * This class defines a code path as an iterable over StatementCond.
 * 
 */
public class Path {

	private Deque<Branch> conds;

	private Iterator<Branch> it;

	/**
	 * Creates an empty path.
	 */
	public Path() {
		conds = new ArrayDeque<>();
	}

	/**
	 * Adds {@code node} to the path; a branch node becomes one more condition of the path.
	 */
	public void add(Node node) {
		Object content = node.getContent();
		if (content instanceof Branch) {
			Branch cond = (Branch) content;
			conds.addFirst(cond);
		}
	}

	/**
	 * Appends a branch at the END of this path: the branches are taken in the order they are
	 * appended (unlike {@link #add(Node)}, which prepends).
	 *
	 * @param branch
	 *            the branch taken by the next non-simple 'if' on this path
	 */
	void append(Branch branch) {
		conds.addLast(branch);
	}

	/**
	 * Returns the next statement cond of this path.
	 * 
	 * @return a StatementCond
	 */
	public Branch getNext() {
		if (it == null) {
			it = conds.iterator();
		}
		if (!it.hasNext()) {
			return null;
		}
		return it.next();
	}

	@Override
	public String toString() {
		return Joiner.on(", ").join(Iterables.transform(conds, new Function<Branch, String>() {
			@Override
			public String apply(Branch cond) {
				CgExpression condition = cond.getCondition();
				if (condition == null) {
					return "(else)";
				} else {
					return new CgPrinter().toString(condition);
				}
			}
		}));
	}

}
