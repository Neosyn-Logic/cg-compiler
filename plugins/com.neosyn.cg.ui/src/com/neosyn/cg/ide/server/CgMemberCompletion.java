/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Block;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.CgPackage;
import com.neosyn.cg.cg.CgType;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.dpn.InterfaceType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.ide.editor.contentassist.ContentAssistEntry;
import org.eclipse.xtext.naming.QualifiedName;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.IEObjectDescription;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.scoping.IScope;
import org.eclipse.xtext.scoping.IScopeProvider;
import org.eclipse.xtext.service.OperationCanceledManager;

/**
 * Completion after a dot: the members of what is left of it, and nothing else.
 *
 * <p>Xtext's default content assist answered {@code ram.|} and {@code last.|} with EVERY name in scope
 * (35 entries for a two-task network: {@code p.Net_sink.loop}, {@code Counter.count}, ...), each inserted
 * after the dot -- {@code ram.p.Net.aa} -- and never the instance's own ports. The grammar reads
 * {@code a.b.c} as one dotted cross-reference, and an unfinished {@code ram.} does not parse into one,
 * so the scope provider's member scope was never reached.
 *
 * <p>This works on the TEXT, so it answers mid-typing on a file that does not parse: the receiver chain
 * left of the dot ({@code ram}, {@code ram.address_a}, {@code ps[i].lo}) is read backwards, its first
 * name is resolved with the linker's own {@code VarRef.objects} scope at the cursor (so imports and
 * shadowing are the compiler's), with a fallback to the locals and parameters of the enclosing function,
 * and each further name is looked up among the members of the previous one:
 * <ul>
 * <li>an instance: its ports (in a network body also {@code reads(...)} / {@code writes(...)});</li>
 * <li>a port: its methods, by the direction it has FROM HERE -- an input of the task, or an output of
 * another instance, offers {@code read()}, {@code available()} (push/stream) and {@code last} (framed);
 * an output, or another instance's input, offers {@code write(...)} and {@code ready} (stream);</li>
 * <li>a struct-typed variable: its fields; an enum: its literals.</li>
 * </ul>
 * Anything unresolved answers an EMPTY list (the dot is a member access, so no list is better than a
 * wrong one). Nothing here throws: every failure is an empty list.
 */
public final class CgMemberCompletion {

	/** One member to propose. {@code insert} may hold a {@code $0} snippet tab stop. */
	public static final class Member {
		public final String label;
		public final String insert;
		public final String kind;
		public final String detail;
		public final String documentation;

		Member(String label, String insert, String kind, String detail, String documentation) {
			this.label = label;
			this.insert = insert;
			this.kind = kind;
			this.detail = detail;
			this.documentation = documentation;
		}

		@Override
		public String toString() {
			return label;
		}
	}

	/** The members at a member-access position, and the part of the member name already typed. */
	public static final class Result {
		public final String prefix;
		public final List<Member> members;

		Result(String prefix, List<Member> members) {
			this.prefix = prefix;
			this.members = members;
		}
	}

	private static final OperationCanceledManager CANCEL = new OperationCanceledManager();

	private CgMemberCompletion() {
	}

	/**
	 * The members to propose at {@code offset}, or {@code null} when the cursor is not right after
	 * {@code receiver.} (optionally followed by the start of a member name).
	 */
	public static Result complete(XtextResource resource, String text, int offset, IScopeProvider scopeProvider) {
		if (text == null || offset < 0 || offset > text.length()) {
			return null;
		}
		int start = offset;
		while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
			start--;
		}
		if (start == 0 || text.charAt(start - 1) != '.') {
			return null;
		}
		String prefix = text.substring(start, offset);
		Result empty = new Result(prefix, Collections.<Member>emptyList());
		int[] chainStart = new int[1];
		List<String> chain = receiverChain(text, start - 1, chainStart);
		if (chain == null) {
			return empty; // `f().`, `1.`, `).`: a dot, but no name to complete against
		}
		try {
			List<Member> members = resolve(resource, text, start - 1, chainStart[0], chain, scopeProvider);
			return members == null ? empty : new Result(prefix, members);
		} catch (RuntimeException e) {
			CANCEL.propagateIfCancelException(e);
			return empty;
		}
	}

	/**
	 * The names left of the dot at {@code dot}, first to last, an index ({@code [i]}) dropped; null when
	 * the receiver is not a plain dotted chain of names. {@code start[0]} receives the offset of its first
	 * character.
	 */
	static List<String> receiverChain(String text, int dot, int[] start) {
		List<String> chain = new ArrayList<>();
		int j = dot - 1;
		while (true) {
			while (j >= 0 && text.charAt(j) == ']') { // skip `[...]`, nested ones too
				int depth = 0;
				do {
					char c = text.charAt(j);
					if (c == ']') {
						depth++;
					} else if (c == '[') {
						depth--;
					} else if (c == ';' || c == '{' || c == '}') {
						return null;
					}
					j--;
				} while (j >= 0 && depth > 0);
				if (depth > 0) {
					return null;
				}
			}
			int end = j + 1;
			while (j >= 0 && Character.isJavaIdentifierPart(text.charAt(j))) {
				j--;
			}
			String name = text.substring(j + 1, end);
			if (name.isEmpty() || !Character.isJavaIdentifierStart(name.charAt(0))) {
				return null;
			}
			chain.add(0, name);
			if (j >= 0 && text.charAt(j) == '.') {
				j--;
			} else {
				start[0] = j + 1;
				return chain;
			}
		}
	}

	private static List<Member> resolve(XtextResource resource, String text, int dot, int chainStart,
			List<String> chain, IScopeProvider scopeProvider) {
		if (resource == null || resource.getParseResult() == null) {
			return null;
		}
		EObject context = contextAt(resource, chainStart);
		if (context == null) {
			return null;
		}
		boolean inBody = EcoreUtil2.getContainerOfType(context, Block.class) != null
				|| context instanceof Variable && ((Variable) context).getBody() != null;
		int k = chainStart - 1;
		while (k >= 0 && Character.isWhitespace(text.charAt(k))) {
			k--;
		}
		boolean inArguments = k >= 0 && (text.charAt(k) == '(' || text.charAt(k) == ',');

		EObject current = first(context, chain.get(0), scopeProvider, resource, chainStart);
		boolean viaInstance = false;
		for (int i = 1; current != null && i < chain.size(); i++) {
			if (current instanceof Inst) {
				viaInstance = true;
			}
			current = member(current, chain.get(i), resource);
		}
		if (current == null) {
			return null;
		}
		return membersOf(current, viaInstance || current instanceof Inst, inBody, inArguments, resource);
	}

	/** The innermost model object at {@code offset}, climbed out of expressions and references. */
	private static EObject contextAt(XtextResource resource, int offset) {
		ICompositeNode root = resource.getParseResult().getRootNode();
		ILeafNode leaf = NodeModelUtils.findLeafNodeAtOffset(root, offset);
		EObject context = leaf == null ? null : NodeModelUtils.findActualSemanticObjectFor(leaf);
		if (context == null) {
			context = resource.getParseResult().getRootASTElement();
		}
		// the VarRef / expression being typed may hold the receiver itself; its scope is the member scope.
		// Error recovery may also read an unfinished `counter.` as the TYPE of a declaration (`counter.x y;`)
		while (context != null && (context instanceof VarRef || context instanceof CgExpression
				|| context instanceof CgType || context instanceof VarDecl)) {
			context = context.eContainer();
		}
		return context;
	}

	private static EObject first(EObject context, String name, IScopeProvider scopeProvider,
			XtextResource resource, int before) {
		if ("this".equals(name)) {
			return null;
		}
		if (scopeProvider != null) {
			try {
				IScope scope = scopeProvider.getScope(context, CgPackage.Literals.VAR_REF__OBJECTS);
				Iterable<IEObjectDescription> found = scope == null ? Collections.<IEObjectDescription>emptyList()
						: scope.getElements(QualifiedName.create(name));
				for (IEObjectDescription d : found) {
					EObject o = d.getEObjectOrProxy();
					if (o != null && o.eIsProxy()) {
						o = EcoreUtil.resolve(o, resource);
					}
					// error recovery reads an unfinished `counter.` in a network body as a NEW instance
					// `counter` with no entity, which shadows the real one: skip it
					if (o != null && !o.eIsProxy() && !(o instanceof Inst && entityOf((Inst) o, resource) == null)) {
						return o;
					}
				}
			} catch (RuntimeException e) {
				CANCEL.propagateIfCancelException(e);
				// fall through to the enclosing function
			}
		}
		// an unfinished statement leaves the context at the Block, whose scope misses the locals
		Variable function = EcoreUtil2.getContainerOfType(context, Variable.class);
		while (function != null && function.getBody() == null) {
			function = EcoreUtil2.getContainerOfType(function.eContainer(), Variable.class);
		}
		if (function != null) {
			for (Variable p : function.getParameters()) {
				if (name.equals(p.getName())) {
					return p;
				}
			}
			Variable found = null;
			for (Variable v : EcoreUtil2.getAllContentsOfType(function.getBody(), Variable.class)) {
				ICompositeNode n = NodeModelUtils.getNode(v);
				if (name.equals(v.getName()) && (n == null || n.getOffset() < before)) {
					found = v; // the last declaration before the cursor wins
				}
			}
			return found;
		}
		// an unfinished `counter.` on its own line in a network body can throw the whole network out of
		// the parse (recovery reads it as a file-scope declaration): take the nearest instance of that
		// name declared before the cursor
		Inst nearest = null;
		for (Inst inst : EcoreUtil2.getAllContentsOfType(resource.getParseResult().getRootASTElement(), Inst.class)) {
			ICompositeNode n = NodeModelUtils.getNode(inst);
			if (name.equals(inst.getName()) && n != null && n.getOffset() < before
					&& entityOf(inst, resource) != null) {
				nearest = inst;
			}
		}
		return nearest;
	}

	/** The member {@code name} of {@code owner}, or null. */
	private static EObject member(EObject owner, String name, XtextResource resource) {
		for (EObject m : memberObjects(owner, resource)) {
			if (m instanceof Variable && name.equals(((Variable) m).getName())) {
				return m;
			}
		}
		return null;
	}

	private static List<? extends EObject> memberObjects(EObject owner, XtextResource resource) {
		if (owner instanceof Inst) {
			Instantiable entity = entityOf((Inst) owner, resource);
			if (entity == null) {
				return Collections.emptyList();
			}
			List<Variable> ports = new ArrayList<>();
			for (Variable p : CgUtil.getPorts(entity.getPortDecls())) {
				if (p.getName() != null) {
					ports.add(p);
				}
			}
			return ports;
		}
		if (owner instanceof com.neosyn.cg.cg.Enum) {
			return ((com.neosyn.cg.cg.Enum) owner).getLiterals();
		}
		if (owner instanceof Variable && !CgUtil.isPort((Variable) owner)) {
			Struct struct = CgUtil.asStruct(CgUtil.getType((Variable) owner));
			if (struct != null) {
				return struct.getFields();
			}
		}
		return Collections.emptyList();
	}

	private static Instantiable entityOf(Inst inst, XtextResource resource) {
		if (inst.getTask() != null) {
			return inst.getTask();
		}
		EObject entity = inst.getEntity();
		if (entity != null && entity.eIsProxy()) {
			entity = EcoreUtil.resolve(entity, resource);
		}
		return entity instanceof Instantiable && !entity.eIsProxy() ? (Instantiable) entity : null;
	}

	private static List<Member> membersOf(EObject owner, boolean viaInstance, boolean inBody,
			boolean inArguments, XtextResource resource) {
		List<Member> out = new ArrayList<>();
		if (owner instanceof Inst) {
			for (EObject p : memberObjects(owner, resource)) {
				Variable port = (Variable) p;
				out.add(new Member(port.getName(), port.getName(), ContentAssistEntry.KIND_PROPERTY,
						portDetail(port), "Port of instance `" + ((Inst) owner).getName() + "`."));
			}
			if (!inBody && !inArguments && owner.eContainer() instanceof Network) {
				addConnects(out); // `inst.reads(...)`; not inside `x.reads(inst.|)`
			}
			return out;
		}
		if (owner instanceof Variable && CgUtil.isPort((Variable) owner)) {
			Variable port = (Variable) owner;
			if (!inBody) {
				if (viaInstance && !inArguments) {
					addConnects(out); // `inst.port.reads(...)` in a network body
				}
				return out;
			}
			boolean input = CgUtil.isInput(port) != viaInstance;
			InterfaceType iface = interfaceOf(port);
			if (input) {
				out.add(method("read()", "read()", "Reads the port"
						+ (iface != null && iface.isSync() ? "; waits for a value." : "'s current value.")));
				if (iface != null && iface.isSync()) {
					out.add(method("available()", "available()",
							"True when a value is waiting (does not consume it)."));
				}
				if (CgUtil.isFramed(port)) {
					out.add(new Member("last", "last", ContentAssistEntry.KIND_PROPERTY, "bool",
							"True on the last value of a frame (a `framed` input)."));
				}
			} else {
				out.add(method("write(value)", "write($0)", "Writes a value to the port."
						+ (CgUtil.isFramed(port) ? " A framed output takes `write(value, last)`." : "")));
				if (iface != null && iface.isSyncReady()) {
					out.add(new Member("ready", "ready", ContentAssistEntry.KIND_PROPERTY, "bool",
							"True when the stream reader can take a value."));
				}
			}
			return out;
		}
		for (EObject m : memberObjects(owner, resource)) {
			Variable v = (Variable) m;
			if (v.getName() == null) {
				continue;
			}
			if (owner instanceof com.neosyn.cg.cg.Enum) {
				out.add(new Member(v.getName(), v.getName(), ContentAssistEntry.KIND_ENUM,
						((com.neosyn.cg.cg.Enum) owner).getName(), null));
			} else {
				out.add(new Member(v.getName(), v.getName(), ContentAssistEntry.KIND_FIELD,
						typeText(CgUtil.getType(v)), null));
			}
		}
		return out;
	}

	private static void addConnects(List<Member> out) {
		out.add(method("reads(port)", "reads($0)", "Connects: this reads the given port."));
		out.add(method("writes(port)", "writes($0)", "Connects: this writes the given port."));
	}

	private static Member method(String label, String insert, String doc) {
		return new Member(label, insert, ContentAssistEntry.KIND_METHOD, null, doc);
	}

	private static InterfaceType interfaceOf(Variable port) {
		try {
			return CgUtil.getInterface(port);
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** {@code in push u8}, {@code out u16}: how the hover writes a port. */
	static String portDetail(Variable port) {
		StringBuilder sb = new StringBuilder();
		String dir = CgUtil.getDirection(port);
		sb.append(dir == null ? "" : dir + " ");
		InterfaceType iface = interfaceOf(port);
		if (iface != null && iface.isSync()) {
			sb.append(iface.isSyncAck() ? "confirm " : iface.isSyncReady() ? "stream " : "push ");
		}
		if (CgUtil.isFramed(port)) {
			sb.append("framed ");
		}
		sb.append(typeText(CgUtil.getType(port)));
		return sb.toString().trim();
	}

	private static String typeText(CgType type) {
		if (type == null) {
			return "";
		}
		ICompositeNode node = NodeModelUtils.findActualNodeFor(type);
		String text = node == null ? "" : NodeModelUtils.getTokenText(node).trim();
		return text.isEmpty() ? type.eClass().getName() : text;
	}
}
