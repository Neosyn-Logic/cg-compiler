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

import com.google.inject.Guice;
import com.google.inject.Injector;
import com.neosyn.cg.cg.CgPackage;
import com.neosyn.cg.ide.CgIdeModule;
import com.neosyn.cg.ide.server.CgContentAssistService;
import com.neosyn.cg.ide.server.CgContentProposalProvider;
import com.neosyn.cg.tests.CgInjectorProvider;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.xtext.ide.server.Document;
import org.eclipse.xtext.ide.server.contentassist.ContentAssistService;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.util.Modules2;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Completion ({@code textDocument/completion}) through the IDE injector, as the language server runs it:
 * {@link CgContentProposalProvider} + {@link CgContentAssistService}.
 *
 * <p>Before: {@code ram.|} answered every name in scope ({@code p.Net_sink.loop}, {@code Counter.count},
 * ...), each inserted after the dot, and never ram's own ports; Ctrl+Space listed qualified duplicates,
 * the synthetic names of inline tasks and operators.
 *
 * <p>Each source holds one {@code |}, the cursor, removed before parsing. Many are deliberately
 * unfinished (the user is mid-typing) and do not parse.
 */
public class CgCompletionTests {

	private static Injector injector;

	/** Builds the Xtext injector once; the completion provider is resolved from it. */
	@BeforeClass
	public static void setUp() {
		injector = new CgInjectorProvider() {
			Injector ide() {
				// as CustomCgInjectorProvider: an earlier test class may have restored the global registry
				if (!EPackage.Registry.INSTANCE.containsKey(CgPackage.eNS_URI)) {
					EPackage.Registry.INSTANCE.put(CgPackage.eNS_URI, CgPackage.eINSTANCE);
				}
				getInjector(); // the standalone setup: Xtext's own resource factories, the language's
				return Guice.createInjector(Modules2.mixin(createRuntimeModule(), new CgIdeModule()));
			}
		}.ide();
	}

	private static final String LIB = "package compl;\n"
			+ "task Adder {\n"
			+ "\tin push u8 a;\n"
			+ "\tin u8 b;\n"
			+ "\tout stream u8 sum;\n"
			+ "\tvoid loop() { sum.write(a.read() + b); }\n"
			+ "}\n";

	private static final String NET_HEAD = LIB
			+ "network Net {\n"
			+ "\tin u8 x;\n"
			+ "\tadder = new Adder();\n"
			+ "\tsink = new task {\n"
			+ "\t\tin push u8 data;\n"
			+ "\t\tin framed u8 frame;\n"
			+ "\t\tout u8 last_seen;\n"
			+ "\t\tout stream u8 echo;\n"
			+ "\t\tstruct Pair { u8 lo; u16 hi; }\n"
			+ "\t\tenum Mode { IDLE, RUN }\n"
			+ "\t\tvoid loop() {\n";

	private int counter;

	/** The proposals at the {@code |} in {@code body}, put inside the inline task's loop(). */
	private List<CompletionItem> inLoop(String body) throws Exception {
		return at(NET_HEAD + body + "\n\t\t}\n\t};\n}\n");
	}

	private List<CompletionItem> at(String source) throws Exception {
		int cursor = source.indexOf('|');
		assertTrue("fixture has no | cursor", cursor >= 0);
		XtextResourceSet rs = injector.getInstance(XtextResourceSet.class);
		rs.getPackageRegistry().put(CgPackage.eNS_URI, CgPackage.eINSTANCE);
		// resources of THIS injector: the content-assist parser maps the grammar elements of its own
		// grammar instance, and the global registry would hand out the runtime injector's resources
		rs.getResourceFactoryRegistry().getExtensionToFactoryMap().put("cg",
				injector.getInstance(IResourceFactory.class));
		String text = source.substring(0, cursor) + source.substring(cursor + 1);
		String fileName = "Net" + counter + ".cg";
		counter++;
		XtextResource resource = load(rs, fileName, text);
		Document doc = new Document(1, text);
		Position pos = doc.getPosition(cursor);
		CompletionParams params = new CompletionParams(
				new TextDocumentIdentifier(resource.getURI().toString()), pos);
		ContentAssistService service = injector.getInstance(ContentAssistService.class);
		assertTrue("ContentAssistService not bound to CgContentAssistService",
				service instanceof CgContentAssistService);
		CompletionList list = service.createCompletionList(doc, resource, params, CancelIndicator.NullImpl);
		return list.getItems();
	}

	private static XtextResource load(XtextResourceSet rs, String name, String text) throws Exception {
		XtextResource r = (XtextResource) rs.createResource(URI.createFileURI("/tmp/compl-tests/compl/" + name));
		r.load(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), null);
		return r;
	}

	private static List<String> labels(List<CompletionItem> items) {
		List<String> out = new ArrayList<>();
		for (CompletionItem i : items) {
			out.add(i.getLabel());
		}
		return out;
	}

	private static CompletionItem item(List<CompletionItem> items, String label) {
		for (CompletionItem i : items) {
			if (label.equals(i.getLabel())) {
				return i;
			}
		}
		throw new AssertionError("no '" + label + "' in " + labels(items));
	}

	// ------------------------------------------------------------ after a dot

	@Test
	public void instancePortsInATaskBody() throws Exception {
		// unfinished statement: the file does not parse
		List<CompletionItem> items = inLoop("\t\t\tadder.|");
		assertEquals(List.of("a", "b", "sum"), labels(items));
		assertEquals("in push u8", item(items, "a").getDetail());
		assertEquals("out stream u8", item(items, "sum").getDetail());
	}

	@Test
	public void anotherInstancesInputIsWrittenItsOutputRead() throws Exception {
		assertEquals(List.of("write(value)"), labels(inLoop("\t\t\tadder.a.|")));
		assertEquals(List.of("read()", "available()"), labels(inLoop("\t\t\tx = adder.sum.|")));
	}

	@Test
	public void ownPortMethodsFollowDirectionAndProtocol() throws Exception {
		assertEquals(List.of("read()", "available()"), labels(inLoop("\t\t\tu8 v = data.|")));
		assertEquals(List.of("read()", "available()", "last"), labels(inLoop("\t\t\tu8 v = frame.|")));
		assertEquals(List.of("write(value)"), labels(inLoop("\t\t\tlast_seen.|")));
		assertEquals(List.of("write(value)", "ready"), labels(inLoop("\t\t\techo.|")));
		// a bare input: read() only
		assertEquals(List.of("read()"), labels(at(LIB.replace("sum.write(a.read() + b);", "sum.write(b.|"))));
	}

	@Test
	public void writeIsASnippetWithTheCursorInside() throws Exception {
		CompletionItem write = item(inLoop("\t\t\tlast_seen.|"), "write(value)");
		assertEquals(InsertTextFormat.Snippet, write.getInsertTextFormat());
		assertEquals("write($0)", write.getTextEdit().getLeft().getNewText());
		CompletionItem read = item(inLoop("\t\t\tu8 v = data.|"), "read()");
		assertFalse(InsertTextFormat.Snippet.equals(read.getInsertTextFormat()));
	}

	@Test
	public void typedPrefixIsReplaced() throws Exception {
		List<CompletionItem> items = inLoop("\t\t\tlast_seen.wr|");
		TextEdit edit = item(items, "write(value)").getTextEdit().getLeft();
		assertEquals("the edit replaces the typed `wr`", 2,
				edit.getRange().getEnd().getCharacter() - edit.getRange().getStart().getCharacter());
	}

	@Test
	public void structFieldsOfALocalMidTyping() throws Exception {
		assertEquals(List.of("lo", "hi"), labels(inLoop("\t\t\tPair p;\n\t\t\tp.|")));
		assertEquals(List.of("lo", "hi"), labels(inLoop("\t\t\tPair p;\n\t\t\tu8 v = p.l|")));
		assertEquals("u16", item(inLoop("\t\t\tPair p;\n\t\t\tp.|"), "hi").getDetail());
	}

	@Test
	public void structFieldsOfAnArrayElement() throws Exception {
		assertEquals(List.of("lo", "hi"), labels(inLoop("\t\t\tPair ps[2];\n\t\t\tps[1].|")));
		assertEquals(List.of("lo", "hi"), labels(inLoop("\t\t\tPair ps[2];\n\t\t\tu8 v = ps[data.read()].|")));
	}

	@Test
	public void enumLiterals() throws Exception {
		assertEquals(List.of("IDLE", "RUN"), labels(inLoop("\t\t\tMode m = Mode.|")));
	}

	@Test
	public void networkBodyInstanceOffersPortsAndConnections() throws Exception {
		String net = LIB + "network N {\n\tadder = new Adder();\n\tsink = new task { in u8 d; void loop() { } };\n"
				+ "\t|\n}\n";
		assertEquals(List.of("a", "b", "sum", "reads(port)", "writes(port)"),
				labels(at(net.replace("|", "adder.|"))));
		assertEquals(List.of("reads(port)", "writes(port)"), labels(at(net.replace("|", "adder.sum.|"))));
		assertEquals(List.of("d", "reads(port)", "writes(port)"), labels(at(net.replace("|", "sink.|"))));
	}

	@Test
	public void noProposalWhenTheReceiverIsUnknownOrNotAName() throws Exception {
		assertEquals(List.of(), labels(inLoop("\t\t\tnosuch.|")));
		assertEquals(List.of(), labels(inLoop("\t\t\tadder.nosuch.|")));
		assertEquals(List.of(), labels(inLoop("\t\t\tu8 v = 1.|")));
		assertEquals(List.of(), labels(inLoop("\t\t\tu8 v = (x).|")));
	}

	@Test
	public void nothingInCommentsOrStrings() throws Exception {
		assertEquals(List.of(), labels(inLoop("\t\t\t// adder.|")));
		assertEquals(List.of(), labels(inLoop("\t\t\t/* adder.| */")));
		assertEquals(List.of(), labels(inLoop("\t\t\tprint(\"adder.|\");")));
	}

	// ---------------------------------------------------------------- imports

	@Test
	public void importOffersPackagesThenEntitiesThenStar() throws Exception {
		// workspace packages and entities come from the index: the jar test and the live check cover them
		List<String> top = labels(at("package compl;\nimport |\ntask T { }\n"));
		assertTrue(top.toString(), top.contains("std"));
		for (String l : top) {
			assertFalse("not a package: " + l + " in " + top, l.contains(".") || "Adder".equals(l));
		}
		assertEquals(List.of("fifo", "lib", "math", "mem"), labels(at("package compl;\nimport std.|\ntask T { }\n")));
		assertEquals(List.of("DualPortRAM", "PseudoDualPortRAM", "SinglePortRAM", "*"),
				labels(at("package compl;\nimport std.mem.|\ntask T { }\n")));
		// after a comma, and with a typed prefix (the editor filters on it)
		assertTrue(labels(at("package compl;\nimport std.mem.*, std.ma|\ntask T { }\n")).contains("math"));
	}

	// ------------------------------------------------------------- Ctrl+Space

	@Test
	public void ctrlSpaceHasNoQualifiedSyntheticOrPunctuationNoise() throws Exception {
		List<String> got = labels(inLoop("\t\t\t|"));
		assertTrue("own ports missing: " + got, got.containsAll(List.of("data", "frame", "echo", "adder", "x")));
		assertTrue("statement keywords missing: " + got, got.containsAll(List.of("if", "for")));
		for (String l : got) {
			assertFalse("qualified name proposed: " + l + " in " + got, l.contains("."));
			assertTrue("non-word proposed: " + l + " in " + got, l.matches("[A-Za-z_][A-Za-z0-9_]*"));
			assertFalse("synthetic inline-task name proposed: " + got, l.endsWith("_sink"));
		}
		assertFalse("loop() proposed: " + got, got.contains("loop"));
		assertEquals("duplicates: " + got, got.size(), new java.util.HashSet<>(got).size());
	}

	@Test
	public void afterNewOnlyEntitiesBareNames() throws Exception {
		List<String> got = labels(at(LIB + "network N {\n\tc = new Ad|\n}\n"));
		assertTrue(got.toString(), got.contains("Adder"));
		for (String l : got) {
			assertFalse("qualified name proposed: " + got, l.contains("."));
		}
	}

	@Test
	public void brokenCodeNeverThrows() throws Exception {
		for (String src : new String[] { "|", "package|", "task {{{ x.|", "network N { a = new .|", "]].|",
				"package p; task T { void loop() { a[.|", "package p; task T { void loop() { a[1]].|" }) {
			at(src); // must not throw
		}
	}
}
