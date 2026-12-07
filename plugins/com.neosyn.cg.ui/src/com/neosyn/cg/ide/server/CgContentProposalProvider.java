/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.ide.editor.contentassist.ContentAssistContext;
import org.eclipse.xtext.ide.editor.contentassist.ContentAssistEntry;
import org.eclipse.xtext.ide.editor.contentassist.IIdeContentProposalAcceptor;
import org.eclipse.xtext.ide.editor.contentassist.IdeContentProposalProvider;
import org.eclipse.xtext.resource.IEObjectDescription;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.scoping.IScope;
import org.eclipse.xtext.service.OperationCanceledManager;

import com.google.inject.Inject;
import com.neosyn.cg.CgConstants;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgPackage;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.scoping.ComponentScope;

/**
 * C⏚ completion: what Xtext proposes, minus what a C⏚ user can never type, and real members after a dot.
 *
 * <ul>
 * <li>After {@code receiver.}: {@link CgMemberCompletion} only (ports, port methods, fields, literals).</li>
 * <li>Inside a comment or a string: nothing.</li>
 * <li>In the name of an {@code import}: the next segment -- packages, then the std and workspace entities,
 * then {@code *}.</li>
 * <li>Elsewhere, Xtext's proposals without: qualified duplicates ({@code p.Net.aa}, {@code Counter.count}
 * next to the bare names; kept on an {@code import} line, where a qualified name is what one types),
 * the synthetic names of inline tasks ({@code Net_sink}), {@code setup}/{@code loop}, and punctuation /
 * operator "keywords" ({@code .}, {@code (}, {@code !=}, ...). Duplicates are dropped.</li>
 * </ul>
 * A failure proposes nothing; it is never thrown into the LSP log (a cancellation still propagates).
 */
public class CgContentProposalProvider extends IdeContentProposalProvider {

	private static final Pattern WORD = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	@Inject
	private OperationCanceledManager cancelManager;

	@Override
	public void createProposals(Collection<ContentAssistContext> contexts, IIdeContentProposalAcceptor acceptor) {
		if (contexts == null || contexts.isEmpty()) {
			return;
		}
		try {
			ContentAssistContext first = contexts.iterator().next();
			XtextResource resource = first.getResource();
			String text = first.getRootNode() == null ? null : first.getRootNode().getText();
			int offset = first.getOffset();
			if (text == null || offset < 0 || offset > text.length()) {
				return;
			}
			if (inCommentOrString(text, offset)) {
				return;
			}
			String importPath = importPathBefore(text, offset);
			if (importPath != null) {
				importProposals(importPath, first, acceptor);
				return;
			}
			CgMemberCompletion.Result members = CgMemberCompletion.complete(resource, text, offset, getScopeProvider());
			if (members != null) {
				int priority = 1000;
				for (CgMemberCompletion.Member m : members.members) {
					ContentAssistEntry entry = new ContentAssistEntry();
					entry.setPrefix(members.prefix);
					entry.setProposal(m.insert);
					entry.setLabel(m.label);
					entry.setKind(m.kind);
					entry.setDescription(m.detail);
					entry.setDocumentation(m.documentation);
					acceptor.accept(entry, priority--);
				}
				return;
			}
			super.createProposals(contexts, new Filter(acceptor, resource));
		} catch (RuntimeException e) {
			cancelManager.propagateIfCancelException(e);
			// broken or half-typed code: propose nothing rather than log a stack trace
		}
	}

	private static final Pattern IMPORT = Pattern
			.compile("^\\s*import\\s+(?:[A-Za-z0-9_.*]+\\s*,\\s*)*([A-Za-z0-9_.]*)$");

	/**
	 * The dotted name typed so far when the cursor is in the name of an {@code import} ({@code std.me} in
	 * {@code import std.me|}), else null.
	 */
	static String importPathBefore(String text, int offset) {
		int lineStart = text.lastIndexOf('\n', offset - 1) + 1;
		Matcher m = IMPORT.matcher(text.substring(lineStart, offset));
		return m.matches() ? m.group(1) : null;
	}

	/**
	 * The next segment of an import: the std entities and the workspace's tasks, networks and bundles, as
	 * packages ({@code std}, {@code mem}) then entity names, and {@code *} after a package or a bundle.
	 */
	private void importProposals(String typed, ContentAssistContext context, IIdeContentProposalAcceptor acceptor) {
		int dot = typed.lastIndexOf('.');
		String parent = dot < 0 ? "" : typed.substring(0, dot);
		String prefix = typed.substring(dot + 1);

		Map<String, String> kinds = new TreeMap<>(); // qualified entity name -> what it is
		for (String n : ComponentScope.builtinNames()) {
			kinds.put(n, "task");
		}
		EObject root = context.getResource() == null || context.getResource().getContents().isEmpty() ? null
				: context.getResource().getContents().get(0);
		if (root != null) {
			IScope scope = getScopeProvider().getScope(root, CgPackage.Literals.IMPORTED__TYPE);
			for (IEObjectDescription d : scope.getAllElements()) {
				if (d.getName().getSegmentCount() >= 2 && CgPackage.Literals.CG_ENTITY.isSuperTypeOf(d.getEClass())
						&& !kinds.containsKey(d.getName().toString())) {
					kinds.put(d.getName().toString(), d.getEClass().getName().toLowerCase());
				}
			}
		}

		Map<String, String> next = new TreeMap<>(); // next segment -> "package" or the entity kind
		boolean star = false;
		for (Map.Entry<String, String> e : kinds.entrySet()) {
			String name = e.getKey();
			if (name.equals(parent) && "bundle".equals(e.getValue())) {
				star = true;
			}
			if (!parent.isEmpty() && !name.startsWith(parent + ".")) {
				continue;
			}
			String rest = parent.isEmpty() ? name : name.substring(parent.length() + 1);
			int cut = rest.indexOf('.');
			if (cut < 0) {
				next.put(rest, e.getValue());
				star |= !parent.isEmpty();
			} else if (!next.containsKey(rest.substring(0, cut))) {
				next.put(rest.substring(0, cut), "package");
			}
		}
		int priority = 1000;
		for (Map.Entry<String, String> e : next.entrySet()) {
			boolean pkg = "package".equals(e.getValue());
			acceptor.accept(entry(prefix, e.getKey(), pkg ? ContentAssistEntry.KIND_MODULE
					: ContentAssistEntry.KIND_CLASS, e.getValue()), priority--);
		}
		if (star && prefix.isEmpty()) {
			acceptor.accept(entry(prefix, "*", ContentAssistEntry.KIND_KEYWORD, "everything in " + parent),
					priority--);
		}
	}

	private static ContentAssistEntry entry(String prefix, String proposal, String kind, String description) {
		ContentAssistEntry entry = new ContentAssistEntry();
		entry.setPrefix(prefix);
		entry.setProposal(proposal);
		entry.setLabel(proposal);
		entry.setKind(kind);
		entry.setDescription(description);
		return entry;
	}

	/** Whether {@code offset} is inside a comment, a string or a char literal (scanned from the top). */
	static boolean inCommentOrString(String text, int offset) {
		int i = 0;
		while (i < offset) {
			char c = text.charAt(i);
			char n = i + 1 < text.length() ? text.charAt(i + 1) : 0;
			if (c == '/' && n == '/') {
				int end = text.indexOf('\n', i);
				if (end < 0 || end >= offset) {
					return true;
				}
				i = end + 1;
			} else if (c == '/' && n == '*') {
				int end = text.indexOf("*/", i + 2);
				if (end < 0 || end + 2 > offset) {
					return true;
				}
				i = end + 2;
			} else if (c == '"' || c == '\'') {
				int j = i + 1;
				while (j < text.length() && text.charAt(j) != c && text.charAt(j) != '\n') {
					j += text.charAt(j) == '\\' ? 2 : 1;
				}
				if (j >= offset) {
					return true; // unterminated, or the cursor is before the closing quote
				}
				i = j + 1;
			} else {
				i++;
			}
		}
		return false;
	}

	/** Drops the proposals a C⏚ user never wants; see the class comment. */
	private static final class Filter implements IIdeContentProposalAcceptor {
		private final IIdeContentProposalAcceptor delegate;
		private final XtextResource resource;
		private final Set<String> seen = new HashSet<>();

		Filter(IIdeContentProposalAcceptor delegate, XtextResource resource) {
			this.delegate = delegate;
			this.resource = resource;
		}

		@Override
		public void accept(ContentAssistEntry entry, int priority) {
			if (entry == null || !wanted(entry)) {
				return;
			}
			if (seen.add(entry.getLabel() + '\u0000' + entry.getProposal())) {
				delegate.accept(entry, priority);
			}
		}

		private boolean wanted(ContentAssistEntry entry) {
			Object source = entry.getSource();
			String proposal = entry.getProposal();
			if (proposal == null) {
				return false;
			}
			if (!(source instanceof IEObjectDescription)) {
				// keywords, words only; not Xtext's feature-name placeholders (`label` [ID], `spec` [TYPE_INT])
				return ContentAssistEntry.KIND_KEYWORD.equals(entry.getKind()) && WORD.matcher(proposal).matches();
			}
			IEObjectDescription d = (IEObjectDescription) source;
			if (d.getName().getSegmentCount() > 1) {
				return false;
			}
			if (d.getEClass() == CgPackage.Literals.TASK || d.getEClass() == CgPackage.Literals.VARIABLE) {
				EObject o = d.getEObjectOrProxy();
				if (o != null && o.eIsProxy() && d.getEClass() == CgPackage.Literals.TASK) {
					o = EcoreUtil.resolve(o, resource);
				}
				if (o instanceof Task && ((Task) o).getName() == null && o.eContainer() instanceof Inst) {
					return false; // an inline `new task {}`: its name is the compiler's, never typed
				}
				if (o instanceof Variable && CgUtil.isFunction((Variable) o)) {
					String name = ((Variable) o).getName();
					if (CgConstants.NAME_SETUP.equals(name) || CgConstants.NAME_LOOP.equals(name)) {
						return false;
					}
				}
			}
			return true;
		}

		@Override
		public boolean canAcceptMoreProposals() {
			return delegate.canAcceptMoreProposals();
		}
	}
}
