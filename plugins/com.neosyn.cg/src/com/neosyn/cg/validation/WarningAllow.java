/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/**
 * The {@code // cg-allow <name>: <reason>} pragma that silences ONE warning at one place.
 *
 * <p>A pragma silences the warnings of that name whose flagged text starts on the pragma's own
 * line (it ends the line) or on the line right below it when the pragma stands alone on its line;
 * standalone pragma lines stacked one above the other all cover the first line below the stack. The
 * name is the issue code without its {@code warn} prefix and with a lower-case first letter
 * ({@code warnWideMultiply} is {@code wideMultiply}); a code that has no such prefix keeps its
 * name. The reason is required.
 * Comments are hidden tokens, so the pragmas are read from the node model.
 */
public final class WarningAllow {

	/** One pragma found in a source file. */
	public static final class Pragma {
		public final int line; // 1-based
		public final int offset;
		public final int length;
		public final String name;
		public final String reason; // empty when missing
		/** True when nothing but blanks precedes it on its line (then it covers the next line too). */
		public final boolean standalone;

		Pragma(int line, int offset, int length, String name, String reason,
				boolean standalone) {
			this.line = line;
			this.offset = offset;
			this.length = length;
			this.name = name;
			this.reason = reason;
			this.standalone = standalone;
		}
	}

	public static final String KEYWORD = "cg-allow";

	private static final Pattern PRAGMA = Pattern
			.compile("^//\\s*" + KEYWORD + "\\b\\s*([A-Za-z0-9_]*)\\s*(?::\\s*(.*?))?\\s*$");

	private static final Map<String, String> KNOWN = known();

	private WarningAllow() {
	}

	/** The user-facing name of a warning code, or null for a code that cannot be allowed. */
	public static String nameOf(String code) {
		if (code == null || !KNOWN.containsValue(code)) {
			return null;
		}
		for (Map.Entry<String, String> e : KNOWN.entrySet()) {
			if (e.getValue().equals(code)) {
				return e.getKey();
			}
		}
		return null;
	}

	/** The allowable names, sorted, mapped to their issue codes. */
	public static Map<String, String> knownNames() {
		return KNOWN;
	}

	private static Map<String, String> known() {
		Map<String, String> names = new TreeMap<>();
		for (Field f : IssueCodes.class.getFields()) {
			if (!f.getName().startsWith("WARN_") || f.getType() != String.class
					|| f.getName().startsWith("WARN_ALLOW_")) {
				continue;
			}
			try {
				String code = (String) f.get(null);
				String name = code;
				if (code.length() > 4 && code.startsWith("warn") && Character.isUpperCase(code.charAt(4))) {
					name = Character.toLowerCase(code.charAt(4)) + code.substring(5);
				}
				names.put(name, code);
			} catch (IllegalAccessException e) {
				throw new IllegalStateException(e);
			}
		}
		return names;
	}

	/** All pragmas of the file {@code root} belongs to, in source order. */
	public static List<Pragma> pragmas(EObject root) {
		List<Pragma> result = new ArrayList<>();
		ICompositeNode rootNode = NodeModelUtils.getNode(root);
		if (rootNode == null) {
			return result;
		}
		rootNode = rootNode.getRootNode();
		String full = rootNode.getText();
		for (ILeafNode leaf : rootNode.getLeafNodes()) {
			if (!leaf.isHidden()) {
				continue;
			}
			String text = leaf.getText();
			if (!text.startsWith("//")) {
				continue;
			}
			Matcher m = PRAGMA.matcher(text.stripTrailing());
			if (m.matches()) {
				String reason = m.group(2) == null ? "" : m.group(2);
				result.add(new Pragma(leaf.getStartLine(), leaf.getOffset(), leaf.getLength(), m.group(1),
						reason, full.substring(full.lastIndexOf('\n', leaf.getOffset() - 1) + 1, leaf.getOffset())
								.isBlank()));
			}
		}
		return result;
	}

	/** First line (1-based) of the text a warning on {@code object}/{@code feature} flags. */
	static int flaggedLine(EObject object, EStructuralFeature feature, int index) {
		INode node = null;
		if (feature != null) {
			List<INode> nodes = NodeModelUtils.findNodesForFeature(object, feature);
			if (!nodes.isEmpty()) {
				node = index >= 0 && index < nodes.size() ? nodes.get(index) : nodes.get(0);
			}
		}
		if (node == null) {
			node = NodeModelUtils.getNode(object);
		}
		if (node == null) {
			return -1;
		}
		for (ILeafNode leaf : node.getLeafNodes()) {
			if (!leaf.isHidden()) {
				return leaf.getStartLine();
			}
		}
		return node.getStartLine();
	}

	/** Whether a pragma in {@code pragmas} allows this warning where it is flagged. */
	public static boolean isAllowed(List<Pragma> pragmas, String code, EObject object,
			EStructuralFeature feature, int index) {
		return !allowing(pragmas, code, object, feature, index).isEmpty();
	}

	/** Whether a pragma in {@code pragmas} allows a warning of {@code code} flagged on line {@code line}. */
	public static boolean isAllowedAt(List<Pragma> pragmas, String code, int line) {
		return !covering(pragmas, nameOf(code), line).isEmpty();
	}

	/** The pragmas of {@code pragmas} that allow this warning where it is flagged. */
	static List<Pragma> allowing(List<Pragma> pragmas, String code, EObject object, EStructuralFeature feature,
			int index) {
		String name = nameOf(code);
		if (name == null || object == null || pragmas.isEmpty()) {
			return new ArrayList<>();
		}
		return covering(pragmas, name, flaggedLine(object, feature, index));
	}

	private static List<Pragma> covering(List<Pragma> pragmas, String name, int line) {
		List<Pragma> result = new ArrayList<>();
		for (Pragma p : pragmas) {
			boolean covers = p.line == line || p.standalone && coveredLine(pragmas, p) == line;
			if (p.name.equals(name) && covers) {
				result.add(p);
			}
		}
		return result;
	}

	/**
	 * The line a standalone pragma covers: the first line below it that is not itself a standalone
	 * pragma line, so stacked pragma lines all apply to the code line under the stack.
	 */
	private static int coveredLine(List<Pragma> pragmas, Pragma pragma) {
		int line = pragma.line + 1;
		boolean moved = true;
		while (moved) {
			moved = false;
			for (Pragma other : pragmas) {
				if (other.standalone && other.line == line) {
					line++;
					moved = true;
				}
			}
		}
		return line;
	}
}
