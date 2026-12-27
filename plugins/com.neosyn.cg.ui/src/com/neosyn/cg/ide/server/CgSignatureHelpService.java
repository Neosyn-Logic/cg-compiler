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
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgPackage;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.ParameterInformation;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.SignatureInformation;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Tuple;
import org.eclipse.xtext.ide.server.Document;
import org.eclipse.xtext.ide.server.signatureHelp.ISignatureHelpService;
import org.eclipse.xtext.naming.QualifiedName;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.parser.IParseResult;
import org.eclipse.xtext.resource.IEObjectDescription;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.scoping.IScope;
import org.eclipse.xtext.scoping.IScopeProvider;
import org.eclipse.xtext.util.CancelIndicator;

/**
 * Signature help for calls to C⏚ functions: a task's or bundle's own functions and the
 * functions it imports ({@code import com.neosyn.sha256.SHACommon.*;} then {@code ucSigma1(e)}).
 *
 * <p>The popup reads {@code name(type param, type param) -> returnType} with the parameter
 * under the cursor highlighted.
 *
 * <p>The answer is {@code null} -- no popup at all -- everywhere else. That is the point:
 * Xtext's default service answered every {@code (} and {@code ,} with an EMPTY signature help,
 * which VS Code draws as an empty popup, so E1.5 (dd779b42) switched the capability off. No
 * popup inside {@code if (}, {@code for (}, {@code while (}, a cast {@code (u8) (}, plain
 * parentheses, {@code print(}/{@code assert(}/{@code idle(}/{@code sizeof(}, the parameter list
 * of a function DECLARATION, and port methods ({@code o.write(}, {@code x.read(}) or network
 * {@code inst.reads(}: those are language syntax with fixed shapes, not functions the user
 * declared, so a popup would add noise, not information.
 *
 * <p>The call site is found on the TEXT, not the AST: the user is mid-typing, {@code emit(k,}
 * does not parse, and the recovered AST rarely holds the half-written call. Only the callee
 * NAME is then resolved on the AST, with the same scope the linker uses, so shadowing and
 * imports agree with the compiler. Every failure answers {@code null}; nothing is thrown into
 * the language-server log.
 */
public class CgSignatureHelpService implements ISignatureHelpService {

	/** Words that are followed by `(` but never name a function. */
	private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList("if", "for", "while",
			"switch", "print", "assert", "idle", "sizeof", "return", "new", "case", "else"));

	/**
	 * Words that may sit between a type and a function NAME being called, i.e. that do not make
	 * {@code word name(} a declaration: {@code return f(x)}, {@code else f(x);}, {@code case}.
	 */
	private static final Set<String> CALL_PREFIX_WORDS = new HashSet<>(
			Arrays.asList("return", "else", "case", "default"));

	@Override
	public SignatureHelp getSignatureHelp(Document document, XtextResource resource,
			SignatureHelpParams params, CancelIndicator cancelIndicator) {
		try {
			if (document == null || resource == null || params == null || params.getPosition() == null) {
				return null;
			}
			String text = document.getContents();
			int offset = document.getOffSet(params.getPosition());
			return getSignatureHelp(resource, text, offset);
		} catch (RuntimeException e) {
			// mid-typing, anything can be half-built: no popup is the right answer
			return null;
		}
	}

	/** The signature help at {@code offset} of {@code text}, the contents of {@code resource}. */
	public SignatureHelp getSignatureHelp(XtextResource resource, String text, int offset) {
		try {
			CallSite site = findCallSite(text, offset);
			if (site == null) {
				return null;
			}
			Variable function = resolveFunction(resource, site);
			if (function == null) {
				return null;
			}
			return toSignatureHelp(function, site.activeParameter);
		} catch (RuntimeException e) {
			return null;
		}
	}

	// ------------------------------------------------------------------ text

	/** The innermost open call around a cursor: callee name, offset of its `(`, argument index. */
	public static final class CallSite {
		public final String name;
		public final int nameOffset;
		public final int parenOffset;
		public final int activeParameter;

		CallSite(String name, int nameOffset, int parenOffset, int activeParameter) {
			this.name = name;
			this.nameOffset = nameOffset;
			this.parenOffset = parenOffset;
			this.activeParameter = activeParameter;
		}
	}

	private static final class Frame {
		final char open;
		final int offset;
		final String word; // identifier right before a `(`, null otherwise
		int commas;

		Frame(char open, int offset, String word) {
			this.open = open;
			this.offset = offset;
			this.word = word;
		}
	}

	/**
	 * Finds the call whose argument list contains {@code offset}, or null. Pure text: strings,
	 * chars and comments are skipped; a {@code ;} closes any open paren except a {@code for} header;
	 * a brace closes everything opened inside it. Parens that are not a call -- a cast or plain
	 * paren ({@code (u8) (}, {@code x = (}), a keyword ({@code if (}), a port method
	 * ({@code o.write(}) -- are looked through to the call around them; null when there is none
	 * before the enclosing brace, or when the paren opens a function declaration.
	 */
	public static CallSite findCallSite(String text, int offset) {
		if (text == null || offset < 0 || offset > text.length()) {
			return null;
		}
		Deque<Frame> stack = new ArrayDeque<>();
		int i = 0;
		while (i < offset) {
			// Comments and literals are skipped whole; a cursor inside one has no call around it.
			int afterNonCode = skipNonCode(text, i, offset);
			if (afterNonCode == CURSOR_INSIDE) {
				return null;
			}
			if (afterNonCode != i) {
				i = afterNonCode;
				continue;
			}
			trackBracket(stack, text, i);
			i++;
		}
		return innermostCall(text, stack);
	}

	/** Marks a cursor that sits inside a comment or a literal, where no signature help is offered. */
	private static final int CURSOR_INSIDE = -1;

	/**
	 * Returns the offset after the comment or literal that starts at {@code i}, {@code i} itself when
	 * the text there is code, or {@link #CURSOR_INSIDE} when {@code offset} falls inside it.
	 */
	private static int skipNonCode(String text, int i, int offset) {
		char c = text.charAt(i);
		char next = i + 1 < text.length() ? text.charAt(i + 1) : '\0';
		if (c == '/' && next == '/') {
			int eol = text.indexOf('\n', i);
			return eol < 0 || eol >= offset ? CURSOR_INSIDE : eol + 1;
		}
		if (c == '/' && next == '*') {
			int end = text.indexOf("*/", i + 2);
			return end < 0 || end + 2 > offset ? CURSOR_INSIDE : end + 2;
		}
		if (c == '"' || c == '\'') {
			int end = skipQuoted(text, i, c);
			return end < 0 || end > offset ? CURSOR_INSIDE : end;
		}
		return i;
	}

	/** Updates the stack of open brackets for the code character at {@code i}. */
	private static void trackBracket(Deque<Frame> stack, String text, int i) {
		char c = text.charAt(i);
		switch (c) {
			case '(':
				stack.push(new Frame('(', i, wordBefore(text, i)));
				break;
			case '[':
				stack.push(new Frame('[', i, null));
				break;
			case '{':
				stack.push(new Frame('{', i, null));
				break;
			case ')':
				closeUpTo(stack, '(');
				break;
			case ']':
				closeUpTo(stack, '[');
				break;
			case '}':
				// Everything opened inside the brace ends with it.
				while (!stack.isEmpty() && stack.pop().open != '{') {
					continue;
				}
				break;
			case ';':
				endStatement(stack);
				break;
			case ',':
				if (!stack.isEmpty()) {
					stack.peek().commas++;
				}
				break;
			default:
				break;
		}
	}

	/**
	 * A statement end: an unclosed call before it was abandoned (`emit(k;`), except the
	 * `for (init; cond; step)` header, whose `;` are its own.
	 */
	private static void endStatement(Deque<Frame> stack) {
		while (!stack.isEmpty() && stack.peek().open != '{'
				&& !(stack.peek().open == '(' && "for".equals(stack.peek().word))) {
			stack.pop();
		}
	}

	/**
	 * The innermost open CALL: an index `f(a[|`, a plain or cast paren `f(1, (u8) (|`, a port method
	 * `f(x.read(|` or `f(sizeof(|` still sits in f's argument; a brace ends the search.
	 */
	private static CallSite innermostCall(String text, Deque<Frame> stack) {
		for (Frame frame : stack) {
			if (frame.open == '{') {
				return null;
			}
			if (frame.open != '(' || frame.word == null || KEYWORDS.contains(frame.word)) {
				continue;
			}
			int nameOffset = skipWhitespaceBack(text, frame.offset) - frame.word.length();
			int before = skipWhitespaceBack(text, nameOffset);
			if (before > 0 && text.charAt(before - 1) == '.') {
				continue; // port method / member call: `o.write(`, `x.read(`, `inst.reads(`
			}
			if (isDeclaration(text, before)) {
				return null;
			}
			return new CallSite(frame.word, nameOffset, frame.offset, frame.commas);
		}
		return null;
	}

	/**
	 * Whether the word before the call name makes it a declaration (`u8 f(`, `void f(`), not a call.
	 * A type ending in `>` is caught on the AST.
	 */
	private static boolean isDeclaration(String text, int before) {
		if (before <= 0 || !isIdentPart(text.charAt(before - 1))) {
			return false;
		}
		int start = before;
		while (start > 0 && isIdentPart(text.charAt(start - 1))) {
			start--;
		}
		return !CALL_PREFIX_WORDS.contains(text.substring(start, before));
	}

	private static void closeUpTo(Deque<Frame> stack, char open) {
		// pop the matching opener; a stray closer never crosses a brace
		while (!stack.isEmpty() && stack.peek().open != '{') {
			Frame top = stack.pop();
			if (top.open == open) {
				return;
			}
		}
	}

	/** Offset just past the closing quote, or -1 when the literal is not closed on its line. */
	private static int skipQuoted(String text, int start, char quote) {
		int i = start + 1;
		while (i < text.length()) {
			char c = text.charAt(i);
			if (c == '\\') {
				i += 2;
				continue;
			}
			if (c == '\n') {
				return -1;
			}
			if (c == quote) {
				return i + 1;
			}
			i++;
		}
		return -1;
	}

	private static int skipWhitespaceBack(String text, int pos) {
		while (pos > 0 && Character.isWhitespace(text.charAt(pos - 1))) {
			pos--;
		}
		return pos;
	}

	/** The identifier right before {@code parenOffset} (whitespace allowed), or null. */
	private static String wordBefore(String text, int parenOffset) {
		int end = skipWhitespaceBack(text, parenOffset);
		int start = end;
		while (start > 0 && isIdentPart(text.charAt(start - 1))) {
			start--;
		}
		if (start == end || !Character.isJavaIdentifierStart(text.charAt(start))) {
			return null; // `(u8) (`, `x = (`, `2(`
		}
		return text.substring(start, end);
	}

	private static boolean isIdentPart(char c) {
		return Character.isLetterOrDigit(c) || c == '_';
	}

	// ------------------------------------------------------------------ AST

	/** Resolves the callee with the linker's own scope; null when it is not a function. */
	private static Variable resolveFunction(XtextResource resource, CallSite site) {
		EObject context = contextAt(resource, site.nameOffset);
		if (context == null) {
			return null;
		}
		Variable function = null;
		IScopeProvider scopeProvider = resource.getResourceServiceProvider() == null ? null
				: resource.getResourceServiceProvider().get(IScopeProvider.class);
		if (scopeProvider != null) {
			try {
				IScope scope = scopeProvider.getScope(context, CgPackage.Literals.VAR_REF__OBJECTS);
				IEObjectDescription desc = scope.getSingleElement(QualifiedName.create(site.name));
				if (desc != null) {
					EObject obj = desc.getEObjectOrProxy();
					if (obj != null && obj.eIsProxy()) {
						obj = EcoreUtil.resolve(obj, resource);
					}
					if (obj instanceof Variable && !obj.eIsProxy()) {
						// a local or port of that name shadows the function: no popup, as the
						// compiler would not call it either
						function = CgUtil.isFunction((Variable) obj) ? (Variable) obj : null;
						return isDeclarationHeader(function, site) ? null : function;
					}
					if (obj != null && !obj.eIsProxy()) {
						return null; // a task, bundle, enum literal...: not callable
					}
				}
			} catch (RuntimeException e) {
				// a scope over a half-built AST: fall back below
			}
		}
		// fallback: the functions of the enclosing entities, nearest first
		for (EObject c = context; c != null; c = c.eContainer()) {
			Iterable<Variable> variables = c instanceof Bundle ? CgUtil.getVariables((Bundle) c)
					: c instanceof Instantiable ? CgUtil.getVariables((Instantiable) c) : null;
			if (variables != null) {
				for (Variable v : variables) {
					if (site.name.equals(v.getName()) && CgUtil.isFunction(v)) {
						return isDeclarationHeader(v, site) ? null : v;
					}
				}
			}
		}
		return null;
	}

	/** The semantic element around {@code offset}, or the root when the leaf has none. */
	private static EObject contextAt(XtextResource resource, int offset) {
		IParseResult parseResult = resource.getParseResult();
		if (parseResult == null || parseResult.getRootNode() == null) {
			return null;
		}
		ICompositeNode root = parseResult.getRootNode();
		ILeafNode leaf = NodeModelUtils.findLeafNodeAtOffset(root, offset);
		for (INode node = leaf; node != null; node = node.getParent()) {
			EObject obj = NodeModelUtils.findActualSemanticObjectFor(node);
			if (obj != null) {
				return obj;
			}
		}
		return parseResult.getRootASTElement();
	}

	/** True when the `(` is the one of the function's own declaration `u8 f(...)`. */
	private static boolean isDeclarationHeader(Variable function, CallSite site) {
		if (function == null || function.eResource() == null) {
			return false;
		}
		ICompositeNode node = NodeModelUtils.findActualNodeFor(function);
		if (node == null) {
			return false;
		}
		int bodyStart = function.getBody() != null && NodeModelUtils.findActualNodeFor(function.getBody()) != null
				? NodeModelUtils.findActualNodeFor(function.getBody()).getOffset()
				: node.getEndOffset();
		return site.parenOffset >= node.getOffset() && site.parenOffset < bodyStart;
	}

	// ------------------------------------------------------------------ rendering

	/** {@code name(type param, type param) -> returnType}, parameters as label offsets. */
	static SignatureHelp toSignatureHelp(Variable function, int activeParameter) {
		StringBuilder label = new StringBuilder();
		label.append(function.getName()).append('(');
		List<ParameterInformation> parameters = new ArrayList<>();
		List<Variable> formals = function.getParameters();
		for (int k = 0; k < formals.size(); k++) {
			if (k > 0) {
				label.append(", ");
			}
			Variable p = formals.get(k);
			int start = label.length();
			label.append(CgHoverService.typeText(p.getType())).append(' ')
					.append(p.getName() == null ? "?" : p.getName());
			ParameterInformation info = new ParameterInformation();
			info.setLabel(Either.forRight(Tuple.two(start, label.length())));
			parameters.add(info);
		}
		label.append(") -> ").append(returnTypeText(function));

		SignatureInformation signature = new SignatureInformation(label.toString());
		signature.setParameters(parameters);
		String owner = ownerText(function);
		if (owner != null) {
			signature.setDocumentation(new MarkupContent(MarkupKind.MARKDOWN, "Function of " + owner + "."));
		}
		// past the last parameter (`f(a, b, |` on a 2-parameter f): highlight nothing
		int active = Math.min(Math.max(activeParameter, 0), formals.size());
		signature.setActiveParameter(active);

		SignatureHelp help = new SignatureHelp();
		help.setSignatures(Collections.singletonList(signature));
		help.setActiveSignature(0);
		help.setActiveParameter(active);
		return help;
	}

	private static String returnTypeText(Variable function) {
		EObject container = function.eContainer();
		if (container instanceof VarDecl) {
			VarDecl decl = (VarDecl) container;
			if (decl.isVoid() || decl.getType() == null) {
				return "void";
			}
			return CgHoverService.typeText(decl.getType());
		}
		return CgHoverService.typeText(CgUtil.getType(function));
	}

	private static String ownerText(Variable function) {
		for (EObject c = function.eContainer(); c != null; c = c.eContainer()) {
			if (c instanceof CgEntity) {
				String kind = c.eClass().getName().toLowerCase();
				String name = c instanceof Named ? ((Named) c).getName() : null;
				return name == null ? kind : kind + " `" + name + "`";
			}
		}
		return null;
	}
}
