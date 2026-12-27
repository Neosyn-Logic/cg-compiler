/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.scheduler.path;

import com.neosyn.cg.cg.Branch;
import com.neosyn.models.node.Node;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * This class defines an iterable over the code paths of a tree built by IfAnalyzer: the root and
 * every Branch node hold, as children, the non-simple 'if' statements they contain IN ORDER; an
 * 'if' node holds its branches (an artificial 'else' included) as children.
 *
 * <p>A path is one branch per non-simple 'if' that runs, in the order IfDeveloper meets them: the
 * paths of a sequence of 'if's are the product of each 'if''s paths; the paths of an 'if' are, for
 * each of its branches, that branch followed by each path of the 'if's inside it. Enumerated
 * first 'if' outermost, branches in source order.
 * </p>
 *
 * <p>The paths are built whole rather than stepped through with a stateful odometer: an odometer that
 * moved to the next branch of a first 'if' stopped varying a nested 'if' in the branch it left. With
 * `if (b.available) {..}` then `if (a.available) { if (!l) { o.write(..); s = true; } }` then
 * `if (s) {..}`, no path took `!b, a, !l`, so `a` was consumed and nothing was written -- in the simulator
 * and in the generated Verilog/VHDL.
 * </p>
 */
public class PathIterable implements Iterable<Path> {

	private final Node node;

	/**
	 * Creates the iterable over the paths that start at {@code node}.
	 */
	public PathIterable(Node node) {
		this.node = node;
	}

	/** Paths of a sequence of 'if' nodes: the product of each one's paths, first one outermost. */
	private static List<List<Branch>> sequence(Iterable<Node> ifs) {
		List<List<Branch>> paths = new ArrayList<>();
		paths.add(new ArrayList<>());
		for (Node ifNode : ifs) {
			List<List<Branch>> alternatives = alternatives(ifNode);
			List<List<Branch>> next = new ArrayList<>();
			for (List<Branch> prefix : paths) {
				for (List<Branch> suffix : alternatives) {
					List<Branch> path = new ArrayList<>(prefix.size() + suffix.size());
					path.addAll(prefix);
					path.addAll(suffix);
					next.add(path);
				}
			}
			paths = next;
		}
		return paths;
	}

	/** Paths of one 'if' node: each branch, followed by each path of the 'if's inside it. */
	private static List<List<Branch>> alternatives(Node ifNode) {
		List<List<Branch>> paths = new ArrayList<>();
		for (Node branchNode : ifNode.getChildren()) {
			Branch branch = (Branch) branchNode.getContent();
			for (List<Branch> inner : sequence(branchNode.getChildren())) {
				List<Branch> path = new ArrayList<>(inner.size() + 1);
				path.add(branch);
				path.addAll(inner);
				paths.add(path);
			}
		}
		return paths;
	}

	@Override
	public Iterator<Path> iterator() {
		List<Path> paths = new ArrayList<>();
		for (List<Branch> branches : sequence(node.getChildren())) {
			Path path = new Path();
			for (Branch branch : branches) {
				path.append(branch);
			}
			paths.add(path);
		}
		return paths.iterator();
	}

}
