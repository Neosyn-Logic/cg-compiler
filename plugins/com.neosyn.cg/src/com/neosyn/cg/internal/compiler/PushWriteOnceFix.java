/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import static com.neosyn.cg.CgConstants.NAME_LOOP;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Block;
import com.neosyn.cg.cg.CgType;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.cg.Variable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/**
 * The quick fix for {@link PushInputMissedCheck}: rewrite every write of one port in
 * {@code loop()} into "decide in a local, write once at the end", as sketched here.
 *
 * <pre>
 * bool b_send = false;       // first statements of loop()
 * u8 b_value = 0;
 * ...  b_send = true; b_value = e;   // in place of each `b.write(e);`
 * if (b_send) { b.write(b_value); }  // last statement of loop()
 * </pre>
 *
 * <p>The value is evaluated where the write was, so a `x.read()` in it stays in its branch. If two
 * writes run in one pass the rewrite keeps the LAST value (the original wrote both, over two
 * cycles) -- the fix's title says it assumes at most one write per pass.
 *
 * <p>Offered only when it is plainly right: every write of the port has ONE argument (not a
 * framed `write(v, last)`), no index, sits in loop() itself (not in a function) and not in a
 * `for`/`while` (a serializer), and the port's type is a primitive one (`bool`, `uN`, `iN`...), so
 * the value local starts from `false` or `0`. Otherwise {@link #compute} returns null.
 */
public final class PushWriteOnceFix {

	/** One text replacement, in 0-based LSP line/character positions. */
	public static final class Edit {
		public final int startLine;
		public final int startChar;
		public final int endLine;
		public final int endChar;
		public final String text;

		Edit(int startLine, int startChar, int endLine, int endChar, String text) {
			this.startLine = startLine;
			this.startChar = startChar;
			this.endLine = endLine;
			this.endChar = endChar;
			this.text = text;
		}

		@Override
		public String toString() {
			return startLine + ":" + startChar + "-" + endLine + ":" + endChar + " " + text;
		}
	}

	/** The edits, in source order, and the title the editor shows. */
	public static final class Fix {
		public final String title;
		public final List<Edit> edits;

		Fix(String title, List<Edit> edits) {
			this.title = title;
			this.edits = edits;
		}
	}

	private PushWriteOnceFix() {
	}

	/** The fix for the port {@code write} writes, or null when it is not offered (see class doc). */
	public static Fix compute(StatementWrite write) {
		Task task = EcoreUtil2.getContainerOfType(write, Task.class);
		Variable port = write.getPort() == null ? null : write.getPort().getVariable();
		Variable loop = task == null ? null : loopOf(task);
		if (port == null || loop == null || loop.getBody() == null || loop.getBody().getStmts().isEmpty()) {
			return null;
		}
		String type = primitiveType(port);
		if (type == null) {
			return null;
		}

		List<StatementWrite> writes = new ArrayList<>();
		for (StatementWrite w : EcoreUtil2.eAllOfType(task, StatementWrite.class)) {
			if (w.getPort() != null && w.getPort().getVariable() == port) {
				if (w.getLast() != null || !w.getIndexes().isEmpty() || w.getValue() == null
						|| EcoreUtil2.getContainerOfType(w, Variable.class) != loop
						|| inLoopStatement(w, loop) || inBracelessBody(w)) {
					return null;
				}
				writes.add(w);
			}
		}
		if (writes.size() < 2) {
			return null;
		}

		ICompositeNode root = NodeModelUtils.getNode(loop).getRootNode();
		String src = root.getText();
		Set<String> taken = namesIn(task);
		String send = unique(port.getName() + "_send", taken);
		String value = unique(port.getName() + "_value", taken);
		String init = "bool".equals(type) ? "false" : "0";

		Block body = loop.getBody();
		INode first = NodeModelUtils.findActualNodeFor(body.getStmts().get(0));
		INode last = NodeModelUtils.findActualNodeFor(body.getStmts().get(body.getStmts().size() - 1));
		String indent = indentAt(src, first.getOffset());

		List<Edit> edits = new ArrayList<>();
		edits.add(insert(src, first.getOffset(), "bool " + send + " = false;\n" + indent + type + " " + value
				+ " = " + init + ";\n" + indent));
		for (StatementWrite w : writes) {
			INode node = NodeModelUtils.findActualNodeFor(w);
			String expr = NodeModelUtils.getTokenText(NodeModelUtils.findActualNodeFor(w.getValue()));
			edits.add(replace(src, node.getOffset(), node.getEndOffset(),
					send + " = true; " + value + " = " + expr + ";"));
		}
		edits.add(insert(src, last.getEndOffset(), "\n" + indent + "if (" + send + ") { " + port.getName()
				+ ".write(" + value + "); }"));
		return new Fix("Write `" + port.getName() + "` once per pass (assumes at most one of its "
				+ writes.size() + " writes runs per pass)", edits);
	}

	/**
	 * A write that is the one statement of a brace-less body (`if (c) y.write(v);`, Redesign #4b):
	 * the fix replaces it with TWO statements, and without braces only the first would stay under
	 * the `if`. Offering no fix is better than offering a wrong one.
	 */
	private static boolean inBracelessBody(StatementWrite w) {
		if (!(w.eContainer() instanceof Block)) {
			return false;
		}
		INode node = NodeModelUtils.getNode(w.eContainer());
		if (node == null) {
			return false;
		}
		for (org.eclipse.xtext.nodemodel.ILeafNode leaf : node.getLeafNodes()) {
			if (!leaf.isHidden()) {
				return !"{".equals(leaf.getText()); // first real token: a braced Block opens with `{`
			}
		}
		return false;
	}

	private static Variable loopOf(Task task) {
		for (Variable function : CgUtil.getFunctions(task)) {
			if (NAME_LOOP.equals(function.getName())) {
				return function;
			}
		}
		return null;
	}

	/** The port's declared type as written, when it is a primitive (TypeDecl) type; else null. */
	private static String primitiveType(Variable port) {
		CgType type = CgUtil.getType(port);
		if (!(type instanceof TypeDecl)) {
			return null;
		}
		INode node = NodeModelUtils.findActualNodeFor(type);
		return node == null ? null : NodeModelUtils.getTokenText(node);
	}

	private static boolean inLoopStatement(EObject obj, Variable loop) {
		for (EObject c = obj.eContainer(); c != null && c != loop; c = c.eContainer()) {
			if (c instanceof StatementLoop) {
				return true;
			}
		}
		return false;
	}

	/** Every name declared in the task (ports, state, locals, functions, parameters). */
	private static Set<String> namesIn(Task task) {
		Set<String> names = new HashSet<>();
		for (Variable v : EcoreUtil2.eAllOfType(task, Variable.class)) {
			if (v.getName() != null) {
				names.add(v.getName());
			}
		}
		return names;
	}

	private static String unique(String base, Set<String> taken) {
		String name = base;
		for (int i = 2; taken.contains(name); i++) {
			name = base + i;
		}
		taken.add(name);
		return name;
	}

	/** The whitespace between the start of the line holding {@code offset} and {@code offset}. */
	private static String indentAt(String src, int offset) {
		int start = src.lastIndexOf('\n', offset - 1) + 1;
		String prefix = src.substring(start, offset);
		return prefix.isBlank() ? prefix : prefix.replaceAll("\\S.*", "");
	}

	private static Edit insert(String src, int offset, String text) {
		return replace(src, offset, offset, text);
	}

	private static Edit replace(String src, int from, int to, String text) {
		int[] a = position(src, from);
		int[] b = position(src, to);
		return new Edit(a[0], a[1], b[0], b[1], text);
	}

	/** 0-based {line, character} of {@code offset}. */
	private static int[] position(String src, int offset) {
		int line = 0;
		int lineStart = 0;
		for (int i = 0; i < offset && i < src.length(); i++) {
			if (src.charAt(i) == '\n') {
				line++;
				lineStart = i + 1;
			}
		}
		return new int[] { line, offset - lineStart };
	}
}
