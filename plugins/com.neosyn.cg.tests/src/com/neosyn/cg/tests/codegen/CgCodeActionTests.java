/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.ide.CgIdeSetup;
import com.neosyn.cg.ide.server.CgCodeActionService;
import com.neosyn.cg.tests.AbstractCxTest;
import com.neosyn.cg.tests.CustomCgInjectorProvider;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionContext;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.xtext.ide.server.codeActions.ICodeActionService2;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.util.CancelIndicator;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Service-level tests for {@link CgCodeActionService} (editor polish step 1.3):
 * deprecated interface-keyword migration on port declarations.
 */
@InjectWith(CustomCgInjectorProvider.class)
@RunWith(XtextRunner.class)
public class CgCodeActionTests extends AbstractCxTest {

	private final CgCodeActionService service = new CgCodeActionService();

	private List<CodeAction> actionsOverWholeFile() throws Exception {
		Module module = getModule("codeaction/DeprecatedKeywords.cg");
		XtextResource resource = (XtextResource) module.eResource();
		assertTrue("fixture must parse: " + resource.getErrors(),
				resource.getErrors().isEmpty());
		String uri = resource.getURI().toString();

		CodeActionParams params = new CodeActionParams();
		params.setTextDocument(new TextDocumentIdentifier(uri));
		params.setRange(new Range(new Position(0, 0), new Position(100, 0)));
		params.setContext(new CodeActionContext(java.util.Collections.emptyList()));

		ICodeActionService2.Options options = new ICodeActionService2.Options();
		options.setResource(resource);
		options.setURI(uri);
		options.setCodeActionParams(params);
		options.setCancelIndicator(CancelIndicator.NullImpl);

		return service.getCodeActions(options).stream()
			.filter(Either::isRight).map(Either::getRight).collect(Collectors.toList());
	}

	@Test
	public void offersMigrationForEachDeprecatedKeyword() throws Exception {
		List<CodeAction> actions = actionsOverWholeFile();
		List<String> titles = actions.stream().map(CodeAction::getTitle).collect(Collectors.toList());
		// `sync ack` gets none: its modern spelling `confirm` is refused (TRAPS T11).
		assertEquals("expected one action per migratable deprecated port, got: " + titles, 2, actions.size());
		assertTrue(titles.toString().contains("'sync' with 'push'"));
		assertTrue(titles.toString().contains("'sync ready' with 'stream'"));
		assertFalse(titles.toString().contains("confirm"));
	}

	@Test
	public void editsReplaceWithModernKeyword() throws Exception {
		List<CodeAction> actions = actionsOverWholeFile();
		for (CodeAction a : actions) {
			List<TextEdit> edits = a.getEdit().getChanges().values().iterator().next();
			assertEquals("one edit per action", 1, edits.size());
			String nt = edits.get(0).getNewText();
			assertTrue("replacement should be a modern keyword, got: " + nt,
					"push".equals(nt) || "stream".equals(nt));
		}
	}

	@Test
	public void respectsRequestedRange() throws Exception {
		// A range on line 0 (the package line) covers no deprecated port → no actions.
		Module module = getModule("codeaction/DeprecatedKeywords.cg");
		XtextResource resource = (XtextResource) module.eResource();
		String uri = resource.getURI().toString();
		CodeActionParams params = new CodeActionParams();
		params.setTextDocument(new TextDocumentIdentifier(uri));
		params.setRange(new Range(new Position(0, 0), new Position(0, 0)));
		params.setContext(new CodeActionContext(java.util.Collections.emptyList()));
		ICodeActionService2.Options options = new ICodeActionService2.Options();
		options.setResource(resource);
		options.setURI(uri);
		options.setCodeActionParams(params);

		assertTrue("no deprecated ports on the package line",
				service.getCodeActions(options).isEmpty());
	}

	/**
	 * The warning on a `~` of a narrower operand carries a quick fix that replaces the
	 * `~y` it covers with the cast its message names.
	 */
	@Test
	public void castBeforeNotQuickFix() throws Exception {
		Module module = getModule("codeaction/DeprecatedKeywords.cg");
		XtextResource resource = (XtextResource) module.eResource();
		String uri = resource.getURI().toString();
		Range range = new Range(new Position(3, 14), new Position(3, 16));
		Diagnostic warning = new Diagnostic(range, "`~y` is computed at the width of `y` (u5), not of the other"
				+ " operand (u8) as in C: this `&` is typed u5, so a compare or a store can drop its high bits."
				+ " To flip all 8 bits, cast first: `~(u8) y`", DiagnosticSeverity.Warning, "cg",
				com.neosyn.cg.validation.IssueCodes.WARN_NOT_OF_NARROWER);
		Diagnostic other = new Diagnostic(range, "cast first: `~(u8) y`", DiagnosticSeverity.Warning, "cg",
				"someOtherCode");
		CodeActionParams params = new CodeActionParams();
		params.setTextDocument(new TextDocumentIdentifier(uri));
		params.setRange(new Range(new Position(0, 0), new Position(0, 0)));
		params.setContext(new CodeActionContext(List.of(warning, other)));
		ICodeActionService2.Options options = new ICodeActionService2.Options();
		options.setResource(resource);
		options.setURI(uri);
		options.setCodeActionParams(params);
		List<CodeAction> actions = service.getCodeActions(options).stream()
				.filter(Either::isRight).map(Either::getRight).collect(Collectors.toList());
		// the cast fix and "Allow this warning here", both for the `~` warning only (not "someOtherCode")
		assertEquals("two quick fixes, for the `~` warning only: " + actions, 2, actions.size());
		CodeAction fix = actions.stream().filter(a -> a.getTitle().startsWith("Cast")).findFirst().get();
		assertEquals("Cast before `~`: ~(u8) y", fix.getTitle());
		List<TextEdit> edits = fix.getEdit().getChanges().get(uri);
		assertEquals(1, edits.size());
		assertEquals(range, edits.get(0).getRange());
		assertEquals("~(u8) y", edits.get(0).getNewText());
	}

	/** "Allow this warning here" inserts the cg-allow pragma line above the flagged line, indented. */
	@Test
	public void allowThisWarningHereQuickFix() throws Exception {
		Module module = getModule("codeaction/DeprecatedKeywords.cg");
		XtextResource resource = (XtextResource) module.eResource();
		String uri = resource.getURI().toString();
		Range range = new Range(new Position(3, 14), new Position(3, 16));
		Diagnostic warning = new Diagnostic(range, "too wide", DiagnosticSeverity.Warning, "cg",
				com.neosyn.cg.validation.IssueCodes.WARN_WIDE_MULTIPLY);
		Diagnostic uncoded = new Diagnostic(range, "x", DiagnosticSeverity.Warning, "cg");
		CodeActionParams params = new CodeActionParams();
		params.setTextDocument(new TextDocumentIdentifier(uri));
		params.setRange(new Range(new Position(0, 0), new Position(0, 0)));
		params.setContext(new CodeActionContext(List.of(warning, uncoded)));
		ICodeActionService2.Options options = new ICodeActionService2.Options();
		options.setResource(resource);
		options.setURI(uri);
		options.setCodeActionParams(params);
		List<CodeAction> actions = service.getCodeActions(options).stream()
				.filter(Either::isRight).map(Either::getRight)
				.filter(a -> a.getTitle().startsWith("Allow")).collect(Collectors.toList());
		assertEquals(actions.toString(), 1, actions.size());
		TextEdit edit = actions.get(0).getEdit().getChanges().get(uri).get(0);
		assertEquals(new Range(new Position(3, 0), new Position(3, 0)), edit.getRange());
		assertTrue(edit.getNewText(), "// cg-allow wideMultiply: TODO: why".equals(edit.getNewText().trim()));
		assertTrue(edit.getNewText().endsWith("\n"));
	}

	/** The arrayInFlipFlops quick fix inserts a commented std.mem template above the flagged line, nothing else. */
	@Test
	public void useMemRamQuickFix() throws Exception {
		Module module = getModule("codeaction/DeprecatedKeywords.cg");
		XtextResource resource = (XtextResource) module.eResource();
		String uri = resource.getURI().toString();
		Range range = new Range(new Position(3, 14), new Position(3, 16));
		Diagnostic warning = new Diagnostic(range,
				"'xr' (64 x 16 bits) has 2 writes in one cycle, so it cannot be a RAM", DiagnosticSeverity.Warning,
				"cg", com.neosyn.cg.validation.IssueCodes.WARN_ARRAY_IN_FLIP_FLOPS);
		Diagnostic other = new Diagnostic(range, "'xr' (64 x 16 bits) x", DiagnosticSeverity.Warning, "cg",
				com.neosyn.cg.validation.IssueCodes.WARN_WIDE_MULTIPLY);
		CodeActionParams params = new CodeActionParams();
		params.setTextDocument(new TextDocumentIdentifier(uri));
		params.setRange(new Range(new Position(0, 0), new Position(0, 0)));
		params.setContext(new CodeActionContext(List.of(warning, other)));
		ICodeActionService2.Options options = new ICodeActionService2.Options();
		options.setResource(resource);
		options.setURI(uri);
		options.setCodeActionParams(params);
		List<CodeAction> actions = service.getCodeActions(options).stream()
				.filter(Either::isRight).map(Either::getRight)
				.filter(a -> a.getTitle().startsWith("Use a std.mem RAM")).collect(Collectors.toList());
		assertEquals(actions.toString(), 1, actions.size());
		TextEdit edit = actions.get(0).getEdit().getChanges().get(uri).get(0);
		assertEquals(new Range(new Position(3, 0), new Position(3, 0)), edit.getRange());
		String text = edit.getNewText();
		assertTrue(text, text.contains("size: 64, width: 16"));
		for (String l : text.split("\n")) {
			assertTrue("every inserted line is a comment: " + l, l.trim().startsWith("//"));
		}
	}

	@Test
	public void lspInjectorBindsCgCodeActionService() {
		Injector ide = new CgIdeSetup().createInjector();
		ICodeActionService2 bound = ide.getInstance(ICodeActionService2.class);
		assertTrue("LSP injector should bind CgCodeActionService, got "
				+ bound.getClass().getName(), bound instanceof CgCodeActionService);
	}

	/** An idle cg-allow goes with its line when it stands alone, else only the comment goes. */
	@Test
	public void removeUnusedAllowQuickFix() throws Exception {
		Module module = getModule("codeaction/DeprecatedKeywords.cg");
		XtextResource resource = (XtextResource) module.eResource();
		String uri = resource.getURI().toString();
		String[] lines = resource.getParseResult().getRootNode().getText().split("\n", -1);
		int line = 0;
		while (!lines[line].startsWith("package")) {
			line++;
		}

		assertEquals(new Range(new Position(line, 0), new Position(line + 1, 0)),
				removal(resource, uri, new Range(new Position(line, 0), new Position(line, 5))));
		Range endOfLine = new Range(new Position(line, 8), new Position(line, lines[line].length()));
		assertEquals(new Range(new Position(line, 7), endOfLine.getEnd()), removal(resource, uri, endOfLine));
	}

	/** The range the "Remove this comment" action deletes for an idle pragma flagged at {@code range}. */
	private Range removal(XtextResource resource, String uri, Range range) {
		CodeActionParams params = new CodeActionParams();
		params.setTextDocument(new TextDocumentIdentifier(uri));
		params.setRange(range);
		params.setContext(new CodeActionContext(List.of(new Diagnostic(range,
				"this cg-allow silences nothing", DiagnosticSeverity.Warning, "cg",
				com.neosyn.cg.validation.IssueCodes.WARN_ALLOW_UNUSED))));
		ICodeActionService2.Options options = new ICodeActionService2.Options();
		options.setResource(resource);
		options.setURI(uri);
		options.setCodeActionParams(params);
		options.setCancelIndicator(CancelIndicator.NullImpl);
		CodeAction action = service.getCodeActions(options).stream().filter(Either::isRight).map(Either::getRight)
				.filter(a -> "Remove this comment".equals(a.getTitle())).findFirst().orElseThrow();
		TextEdit edit = action.getEdit().getChanges().values().iterator().next().get(0);
		assertEquals("", edit.getNewText());
		return edit.getRange();
	}
}
