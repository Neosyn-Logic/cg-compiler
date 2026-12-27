/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.util.dom;

import com.google.common.collect.UnmodifiableIterator;
import java.util.Iterator;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * This class defines an iterable over DOM Nodes.
 * 
 */
public class NodeIterable implements Iterable<Node> {

	private class NodeIterator extends UnmodifiableIterator<Node> {

		private int index;

		public NodeIterator() {
			index = 0;
		}

		@Override
		public boolean hasNext() {
			return index < nodes.getLength();
		}

		@Override
		public Node next() {
			return nodes.item(index++);
		}

	}

	private NodeList nodes;

	/**
	 * Creates an iterable over a DOM node list.
	 *
	 * @param nodes the node list
	 */
	public NodeIterable(NodeList nodes) {
		this.nodes = nodes;
	}

	@Override
	public Iterator<Node> iterator() {
		return new NodeIterator();
	}

}
