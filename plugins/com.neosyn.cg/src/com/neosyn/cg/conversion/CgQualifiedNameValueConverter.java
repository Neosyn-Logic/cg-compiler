/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.conversion;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.conversion.ValueConverterException;
import org.eclipse.xtext.conversion.impl.QualifiedNameValueConverter;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.util.Strings;

/**
 * Value converter for qualified names, copied from Xbase, whose own converter does not apply to this grammar.
 */
public class CgQualifiedNameValueConverter extends QualifiedNameValueConverter {

	@Override
	protected String getDelegateRuleName() {
		return "ValidID";
	}

	@Override
	public String toValue(String string, INode node) throws ValueConverterException {
		StringBuilder buffer = new StringBuilder();
		boolean isFirst = true;
		if (node != null) {
			// Parsed text: the name segments are the leaf nodes of the delegate rule calls.
			for (INode child : node.getAsTreeIterable()) {
				EObject grammarElement = child.getGrammarElement();
				if (isDelegateRuleCall(grammarElement) || isWildcardLiteral(grammarElement)) {
					if (!isFirst) {
						buffer.append(getValueNamespaceDelimiter());
					}
					isFirst = false;

					if (isDelegateRuleCall(grammarElement)) {
						appendVisibleLeaves(buffer, child);
					} else {
						buffer.append(getWildcardLiteral());
					}
				}
			}
		} else {
			// Plain text: the segments are split at the delimiter.
			for (String segment : Strings.split(string, getStringNamespaceDelimiter())) {
				if (!isFirst) {
					buffer.append(getValueNamespaceDelimiter());
				}
				isFirst = false;

				if (getWildcardLiteral().equals(segment)) {
					buffer.append(getWildcardLiteral());
				} else {
					buffer.append((String) valueConverterService.toValue(segment, getDelegateRuleName(), null));
				}
			}
		}
		return buffer.toString();
	}

	private void appendVisibleLeaves(StringBuilder buffer, INode node) {
		for (ILeafNode leafNode : node.getLeafNodes()) {
			if (!leafNode.isHidden()) {
				buffer.append(delegateToValue(leafNode));
			}
		}
	}
}
