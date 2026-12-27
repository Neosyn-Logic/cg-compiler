/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.debug;

import com.neosyn.cg.cg.Statement;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.debug.IStratumBreakpointSupport;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.parser.IParseResult;
import org.eclipse.xtext.resource.XtextResource;

/**
 * Breakpoint support for Cx, based on Xbase's breakpoint support class: a line can hold a breakpoint when a
 * statement starts or ends on it.
 *
 * <p>Initial contribution and API by Sven Efftinge.
 */
@SuppressWarnings("restriction")
public class CgStratumBreakpointSupport implements IStratumBreakpointSupport {

	@Override
	public boolean isValidLineForBreakPoint(XtextResource resource, int line) {
		IParseResult parseResult = resource.getParseResult();
		if (parseResult == null) {
			return false;
		}
		ICompositeNode node = parseResult.getRootNode();
		return isValidLineForBreakpoint(node, line);
	}

	/**
	 * Tells whether a statement lies on {@code line} below {@code node}.
	 *
	 * @param node a node of the parse tree
	 * @param line a line number
	 * @return true if a breakpoint can be set on the line
	 */
	protected boolean isValidLineForBreakpoint(ICompositeNode node, int line) {
		for (INode child : node.getChildren()) {
			if (child.getStartLine() <= line && child.getEndLine() >= line) {
				EObject object = child.getSemanticElement();
				if (object instanceof Statement) {
					return true;
				}
				if (child instanceof ICompositeNode && isValidLineForBreakpoint((ICompositeNode) child, line)) {
					return true;
				}
			}
			if (child.getStartLine() > line) {
				return false;
			}
		}
		return false;
	}
}
