/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import com.neosyn.cg.cg.CgPackage;
import com.neosyn.cg.cg.PortDef;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.cg.validation.WarningAllow;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.ide.server.codeActions.ICodeActionService2;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.XtextResource;

/**
 * Code-action provider for C⏚: the quick fixes of the editor.
 *
 * <p>It offers a refactor that migrates a deprecated inline interface keyword to its modern equivalent on a
 * port declaration ({@code sync} to {@code push}, {@code sync ready} to {@code stream}). That action is
 * deliberately <em>not</em> tied to a validation diagnostic (no validator flags the old keywords): it detects
 * the {@code syncOld} grammar flag directly and offers the rewrite for any deprecated port whose keyword
 * falls in the requested range. Only the inline {@code PortDef} form is handled; the rarer
 * {@code MultiPortDecl} block form is out of scope.
 *
 * <p>It also offers quick fixes for the diagnostics of the request: the cast named by a `~` warning, a
 * commented std.mem RAM template for an array kept in flip-flops, and "Allow this warning here". Bound in
 * {@code CgIdeModule} via {@code bindICodeActionService2}; Xtext then advertises {@code codeActionProvider}.
 */
public class CgCodeActionService implements ICodeActionService2 {

	/** "'name' (256 x 8 bits)" at the start of an arrayInFlipFlops message. */
	private static final Pattern ARRAY_SHAPE = Pattern.compile("^'([^']+)' \\((\\d+) x (\\d+) bits\\)");

	/** The cast the `~` warning names, at the end of its message: "cast first: `~(u8) y`". */
	private static final Pattern CAST_FIRST = Pattern.compile("cast first: `([^`]+)`$");

	@Override
	public List<Either<Command, CodeAction>> getCodeActions(Options options) {
		Resource resource = options.getResource();
		if (!(resource instanceof XtextResource xtext) || resource.getContents().isEmpty()) {
			return Collections.emptyList();
		}
		if (xtext.getParseResult() == null) {
			return Collections.emptyList();
		}

		String text = xtext.getParseResult().getRootNode().getText();
		CodeActionParams params = options.getCodeActionParams();
		Range requested = params != null ? params.getRange() : null;
		String uri = options.getURI();

		List<Either<Command, CodeAction>> actions = new ArrayList<>();
		EObject root = resource.getContents().get(0);
		for (PortDef port : EcoreUtil2.eAllOfType(root, PortDef.class)) {
			addIfPresent(actions, keywordMigration(port, text, requested, uri));
		}

		boolean hasDiagnostics = params != null && params.getContext() != null
				&& params.getContext().getDiagnostics() != null;
		if (hasDiagnostics) {
			for (Diagnostic diagnostic : params.getContext().getDiagnostics()) {
				addIfPresent(actions, castBeforeNot(diagnostic, uri));
				addIfPresent(actions, useMemRam(diagnostic, text, uri));
				addIfPresent(actions, allowHere(diagnostic, text, uri));
				addIfPresent(actions, removeUnusedAllow(diagnostic, text, uri));
			}
		}
		return actions;
	}

	private static void addIfPresent(List<Either<Command, CodeAction>> actions, CodeAction action) {
		if (action != null) {
			actions.add(Either.forRight(action));
		}
	}

	/** Whether the diagnostic has a message and a range and carries the given string code. */
	private static boolean hasCode(Diagnostic diagnostic, String code) {
		boolean located = diagnostic.getMessage() != null && diagnostic.getRange() != null;
		return located && diagnostic.getCode() != null && diagnostic.getCode().isLeft()
				&& code.equals(diagnostic.getCode().getLeft());
	}

	/** The indentation of line {@code line} of {@code text}: the blank prefix an inserted comment copies. */
	private static String indentationOf(String text, int line) {
		String[] lines = text.split("\n", -1);
		if (line >= lines.length) {
			return "";
		}
		String current = lines[line];
		return current.substring(0, current.length() - current.stripLeading().length());
	}

	/** A quick fix that makes the one edit {@code edit} in {@code uri}, for the diagnostic when there is one. */
	private static CodeAction quickFix(String title, String uri, TextEdit edit, Diagnostic diagnostic) {
		WorkspaceEdit wsEdit = new WorkspaceEdit();
		wsEdit.setChanges(Map.of(uri, List.of(edit)));
		CodeAction action = new CodeAction(title);
		action.setKind(CodeActionKind.QuickFix);
		if (diagnostic != null) {
			action.setDiagnostics(List.of(diagnostic));
		}
		action.setEdit(wsEdit);
		return action;
	}

	/** An edit that inserts {@code inserted} at the start of line {@code line}. */
	private static TextEdit insertAtLine(int line, String inserted) {
		return new TextEdit(new Range(new Position(line, 0), new Position(line, 0)), inserted);
	}

	/**
	 * Quick fix of the arrayInFlipFlops warning: inserts, above the flagged line, a commented template of the
	 * std.mem RAM that replaces the array. It is a template, not a rewrite, on purpose: a std.mem RAM is a
	 * separate task wired by name, and its read arrives two clocks after the address, so the reads and the
	 * writes of the array cannot be translated one for one without changing when each value is available
	 * (the algorithm decides). Nothing in the code changes, so nothing can break.
	 */
	private static CodeAction useMemRam(Diagnostic diagnostic, String text, String uri) {
		if (!hasCode(diagnostic, IssueCodes.WARN_ARRAY_IN_FLIP_FLOPS)) {
			return null;
		}
		Matcher shape = ARRAY_SHAPE.matcher(diagnostic.getMessage());
		if (!shape.find()) {
			return null;
		}

		String name = shape.group(1);
		int line = diagnostic.getRange().getStart().getLine();
		String indent = indentationOf(text, line);
		String template = indent + "// TODO std.mem RAM for '" + name
				+ "': data for an address written in cycle c is on q in cycle c+2\n"
				+ indent + "//   in a network: ram = new std.mem.PseudoDualPortRAM({ size: " + shape.group(2)
				+ ", width: " + shape.group(3) + " });\n"
				+ indent + "//   write: ram.wr_address.write(i); ram.data.write(v);\n"
				+ indent + "//   read:  ram.rd_address.write(j); idle(2); v = ram.q.read();"
				+ "   // straight-line code with idle(n): a for-loop iteration takes 2 clocks\n"
				+ indent + "//   read-during-write on the same address: avoid relying on it\n"
				+ indent + "//   see https://neosyn.io/docs (std.mem) and LineBuffer.cg in the Sobel example\n";
		return quickFix("Use a std.mem RAM for '" + name + "' (insert a template)", uri, insertAtLine(line, template),
				diagnostic);
	}

	/**
	 * "Allow this warning here": inserts {@code // cg-allow name: TODO: why} on the line above the
	 * flagged text, at its indentation. Offered on every warning that has an allow name.
	 */
	private static CodeAction allowHere(Diagnostic diagnostic, String text, String uri) {
		DiagnosticSeverity severity = diagnostic.getSeverity();
		boolean otherSeverity = severity != null && severity != DiagnosticSeverity.Warning;
		boolean hasStringCode = diagnostic.getCode() != null && diagnostic.getCode().isLeft();
		if (!hasStringCode || diagnostic.getRange() == null || otherSeverity) {
			return null;
		}

		String name = WarningAllow.nameOf(diagnostic.getCode().getLeft());
		if (name == null) {
			return null;
		}

		int line = diagnostic.getRange().getStart().getLine();
		String comment = indentationOf(text, line) + "// " + WarningAllow.KEYWORD + " " + name + ": TODO: why\n";
		return quickFix("Allow this warning here (" + name + ")", uri, insertAtLine(line, comment), diagnostic);
	}

	/**
	 * Quick fix of the warning on a `~` of a narrower operand ({@link IssueCodes#WARN_NOT_OF_NARROWER}):
	 * replaces the `~y` the diagnostic covers with the cast its message names, {@code ~(u8) y}. The
	 * validator built that text from the source, so the action needs neither the types nor the AST.
	 */
	private static CodeAction castBeforeNot(Diagnostic diagnostic, String uri) {
		if (!hasCode(diagnostic, IssueCodes.WARN_NOT_OF_NARROWER)) {
			return null;
		}
		Matcher cast = CAST_FIRST.matcher(diagnostic.getMessage());
		if (!cast.find()) {
			return null;
		}

		TextEdit edit = new TextEdit(diagnostic.getRange(), cast.group(1));
		return quickFix("Cast before `~`: " + cast.group(1), uri, edit, diagnostic);
	}

	/**
	 * Quick fix of an idle {@code cg-allow} ({@link IssueCodes#WARN_ALLOW_UNUSED}): removes the comment the
	 * diagnostic covers, with its whole line when nothing else is on it.
	 */
	private static CodeAction removeUnusedAllow(Diagnostic diagnostic, String text, String uri) {
		if (!hasCode(diagnostic, IssueCodes.WARN_ALLOW_UNUSED)) {
			return null;
		}
		Position start = diagnostic.getRange().getStart();
		String[] lines = text.split("\n", -1);
		if (start.getLine() >= lines.length || start.getCharacter() > lines[start.getLine()].length()) {
			return null;
		}
		String before = lines[start.getLine()].substring(0, start.getCharacter()).stripTrailing();
		Range removed = before.isEmpty()
				? new Range(new Position(start.getLine(), 0), new Position(start.getLine() + 1, 0))
				: new Range(new Position(start.getLine(), before.length()), diagnostic.getRange().getEnd());
		return quickFix("Remove this comment", uri, new TextEdit(removed, ""), diagnostic);
	}

	private CodeAction keywordMigration(PortDef port, String text, Range requested, String uri) {
		if (!port.isSyncOld()) {
			return null;
		}
		INode syncNode = firstNode(port, CgPackage.Literals.PORT_DEF__SYNC_OLD);
		if (syncNode == null) {
			return null;
		}

		// The modern equivalent, and the end of the span to replace.
		String oldText;
		String newKeyword;
		INode endNode;
		if (port.isReadyOld()) {
			oldText = "sync ready";
			newKeyword = "stream";
			endNode = firstNode(port, CgPackage.Literals.PORT_DEF__READY_OLD);
		} else if (port.isAckOld()) {
			// Its modern spelling, `confirm`, is refused: there is nothing to migrate to. The error on the
			// port says to choose `stream` or `push`, which changes behaviour.
			return null;
		} else {
			oldText = "sync";
			newKeyword = "push";
			endNode = syncNode;
		}
		if (endNode == null) {
			return null;
		}

		// getOffset() and getLength() exclude surrounding hidden tokens, so the edit replaces exactly the
		// keyword span, not the whitespace around it.
		Position start = CgInlayHintService.positionAt(text, syncNode.getOffset());
		Position end = CgInlayHintService.positionAt(text, endNode.getOffset() + endNode.getLength());

		// Only offer when the deprecated keyword's line is within the request.
		boolean outsideRequest = requested != null
				&& (start.getLine() < requested.getStart().getLine() || start.getLine() > requested.getEnd().getLine());
		if (outsideRequest) {
			return null;
		}

		TextEdit edit = new TextEdit(new Range(start, end), newKeyword);
		return quickFix("Replace deprecated '" + oldText + "' with '" + newKeyword + "'", uri, edit, null);
	}

	private static INode firstNode(EObject obj, EStructuralFeature feature) {
		List<INode> nodes = NodeModelUtils.findNodesForFeature(obj, feature);
		return nodes.isEmpty() ? null : nodes.get(0);
	}
}
