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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.neosyn.cg.ide.server.CgSignatureHelpService;
import com.neosyn.cg.tests.AbstractCxTest;
import com.neosyn.cg.tests.CustomCgInjectorProvider;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.eclipse.emf.common.util.URI;
import org.eclipse.lsp4j.ParameterInformation;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SignatureInformation;
import org.eclipse.lsp4j.jsonrpc.messages.Tuple;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Service-level tests for {@link CgSignatureHelpService}: the popup inside a call to a C⏚ function, and
 * -- the E1.5 problem (dd779b42) -- NO popup (a null answer, not an empty one) everywhere else.
 *
 * <p>Each source holds one {@code |}, the cursor; it is removed before parsing. Many sources are
 * deliberately unfinished (the user is mid-typing), so they do not parse.
 */
@InjectWith(CustomCgInjectorProvider.class)
@RunWith(XtextRunner.class)
public class CgSignatureHelpTests extends AbstractCxTest {

	private final CgSignatureHelpService service = new CgSignatureHelpService();

	private static final String HEAD = "package sighelp;\n"
			+ "task T {\n"
			+ "\tin u8 k;\n"
			+ "\tout u8 o;\n"
			+ "\tu8 v;\n"
			+ "\tvoid emit(u8 base) { for (u8 i = base; i < (u8) (base + 2); i++) { o.write(i); } }\n"
			+ "\tu8 add(u8 a, u8 b) { return a + b; }\n"
			+ "\tu8 dbl(u8 x) { return x + x; }\n"
			+ "\tvoid tick() { v = 0; }\n"
			+ "\tvoid loop() {\n";

	private static final String TAIL = "\n\t}\n}\n";

	private int counter;

	private SignatureHelp at(String body) throws Exception {
		return atFile(HEAD + body + TAIL);
	}

	private SignatureHelp atFile(String source) throws Exception {
		int cursor = source.indexOf('|');
		assertTrue("fixture has no | cursor", cursor >= 0);
		String text = source.substring(0, cursor) + source.substring(cursor + 1);
		String fileName = "SigHelp" + counter + ".cg";
		counter++;
		XtextResource resource = parse(fileName, text);
		return service.getSignatureHelp(resource, text, cursor);
	}

	private XtextResource parse(String name, String text) throws Exception {
		XtextResource resource = (XtextResource) resourceSet
				.createResource(URI.createFileURI("/tmp/sighelp-tests/" + name));
		resource.load(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), null);
		return resource;
	}

	private static SignatureInformation only(SignatureHelp help) {
		assertNotNull("expected a signature popup, got none", help);
		assertEquals("one signature", 1, help.getSignatures().size());
		return help.getSignatures().get(0);
	}

	/** The text of the highlighted parameter, or null when none is. */
	private static String active(SignatureHelp help) {
		SignatureInformation sig = only(help);
		int idx = help.getActiveParameter();
		if (idx < 0 || idx >= sig.getParameters().size()) {
			return null;
		}
		ParameterInformation p = sig.getParameters().get(idx);
		Tuple.Two<Integer, Integer> range = p.getLabel().getRight();
		return sig.getLabel().substring(range.getFirst(), range.getSecond());
	}

	// ----------------------------------------------------------------- popups

	@Test
	public void localFunctionMidTyping() throws Exception {
		// unclosed call, unclosed function and task: the file does not parse
		SignatureHelp help = atFile(HEAD + "\t\temit(|");
		assertEquals("emit(u8 base) -> void", only(help).getLabel());
		assertEquals("u8 base", active(help));
	}

	@Test
	public void localFunctionCompleteCall() throws Exception {
		SignatureHelp help = at("\t\temit(k|);");
		assertEquals("emit(u8 base) -> void", only(help).getLabel());
		assertEquals(Integer.valueOf(0), help.getActiveParameter());
	}

	@Test
	public void twoParametersSecondIsActive() throws Exception {
		SignatureHelp help = at("\t\tv = add(k, |");
		assertEquals("add(u8 a, u8 b) -> u8", only(help).getLabel());
		assertEquals(Integer.valueOf(1), help.getActiveParameter());
		assertEquals("u8 b", active(help));
		assertEquals("first parameter first", "u8 a", active(at("\t\tv = add(|k, 1);")));
	}

	@Test
	public void nestedCallOuterArgument() throws Exception {
		SignatureHelp help = at("\t\tv = add(dbl(k), |);");
		assertEquals("add(u8 a, u8 b) -> u8", only(help).getLabel());
		assertEquals("u8 b", active(help));
	}

	@Test
	public void nestedCallInnerArgument() throws Exception {
		SignatureHelp help = at("\t\tv = add(dbl(k|), 1);");
		assertEquals("dbl(u8 x) -> u8", only(help).getLabel());
		assertEquals("u8 x", active(help));
	}

	@Test
	public void nonCallParensInsideAnArgumentKeepTheCall() throws Exception {
		assertEquals("plain paren", "u8 b", active(at("\t\tv = add(1, (k + 1|")));
		assertEquals("cast", "u8 b", active(at("\t\tv = add(1, (u8) (k|")));
		assertEquals("port read", "u8 a", active(at("\t\tv = add(k.read(|")));
		assertEquals("closed inner call", "u8 b", active(at("\t\tv = add(1, k + dbl(2) + |")));
	}

	@Test
	public void callInsideIfConditionAndForHeader() throws Exception {
		assertEquals("dbl(u8 x) -> u8", only(at("\t\tif (dbl(|")).getLabel());
		assertEquals("u8 b", active(at("\t\tfor (u8 j = 0; j < add(1, |")));
	}

	@Test
	public void zeroParameterFunctionShowsItsSignature() throws Exception {
		SignatureHelp help = at("\t\ttick(|);");
		assertEquals("tick() -> void", only(help).getLabel());
		assertNull("nothing to highlight", active(help));
	}

	@Test
	public void extraArgumentHighlightsNothing() throws Exception {
		assertNull(active(at("\t\tv = add(1, 2, |")));
	}

	@Test
	public void importedBundleFunction() throws Exception {
		parse("SHAish.cg", "package com.neosyn.shaish;\n"
				+ "bundle Common {\n"
				+ "\tu32 ucSigma1(u32 x) { return (x >> 6) ^ (x >> 11); }\n"
				+ "\tu32 Ch(u32 x, u32 y, u32 z) { return (x & y) ^ (~x & z); }\n"
				+ "}\n");
		SignatureHelp help = atFile("package com.neosyn.shaish.user;\n"
				+ "import com.neosyn.shaish.Common.*;\n"
				+ "task U {\n"
				+ "\tin u32 e;\n"
				+ "\tout u32 r;\n"
				+ "\tvoid loop() {\n"
				+ "\t\tu32 x = e.read();\n"
				+ "\t\tr.write(Ch(x, ucSigma1(x), |\n");
		assertEquals("Ch(u32 x, u32 y, u32 z) -> u32", only(help).getLabel());
		assertEquals("u32 z", active(help));
		assertTrue("documentation names the bundle: " + only(help).getDocumentation(),
				String.valueOf(only(help).getDocumentation()).contains("Common"));
	}

	// ----------------------------------------------------------------- no popup

	@Test
	public void noPopupInControlFlowParens() throws Exception {
		assertNull("if (", at("\t\tif (|"));
		assertNull("if (k", at("\t\tif (k|) { v = 1; }"));
		assertNull("for (", at("\t\tfor (|"));
		assertNull("for header after ;", at("\t\tfor (u8 j = 0; j < 3|"));
		assertNull("while (", at("\t\twhile (|"));
		assertNull("switch (", at("\t\tswitch (|"));
	}

	@Test
	public void noPopupInCastsAndPlainParens() throws Exception {
		assertNull("cast type", at("\t\tv = (u8|"));
		assertNull("cast operand", at("\t\tv = (u8) (|"));
		assertNull("cast operand typed", at("\t\tv = (u8) (k + 2|);"));
		assertNull("plain parens", at("\t\tv = (k + |"));
	}

	@Test
	public void noPopupForPortMethodsAndBuiltinStatements() throws Exception {
		assertNull("o.write(", at("\t\to.write(|"));
		assertNull("k.read(", at("\t\tv = k.read(|"));
		assertNull("print(", at("\t\tprint(|"));
		assertNull("assert(", at("\t\tassert(|"));
		assertNull("idle(", at("\t\tidle(|"));
		assertNull("sizeof(", at("\t\tv = sizeof(|"));
	}

	@Test
	public void noPopupInsideADeclarationHeader() throws Exception {
		assertNull("new declaration", atFile("package sighelp;\ntask D {\n\tvoid emit(u8 b|"));
		assertNull("existing declaration", atFile(HEAD.replace("void emit(u8 base)", "void emit(u8 base|)")
				+ "\t\temit(1);" + TAIL));
	}

	@Test
	public void noPopupForNonFunctions() throws Exception {
		assertNull("unknown name", at("\t\tnosuch(|"));
		assertNull("a state variable is not callable", at("\t\tv(|"));
		assertNull("a port is not callable", at("\t\tk(|"));
	}

	@Test
	public void noPopupOutsideTheArgumentList() throws Exception {
		assertNull("before the paren", at("\t\temit|(k);"));
		assertNull("after the call", at("\t\temit(k)|;"));
		assertNull("next statement", at("\t\temit(k);|"));
		assertNull("abandoned call, next line", at("\t\temit(k;\n\t\tv = |"));
		assertNull("in a comment", at("\t\t// emit(|"));
		assertNull("in a block comment", at("\t\t/* emit(| */"));
		assertNull("in a string", at("\t\tprint(\"emit(|\");"));
	}

	@Test
	public void brokenCodeNeverThrows() throws Exception {
		String[] garbage = { "emit((((|", ")))emit(|", "}}}emit(|", "emit(,,,|", "\"emit(|",
				"emit(k, add(|", "'(' emit(|" };
		for (String g : garbage) {
			// whatever the answer, no exception may escape
			at("\t\t" + g);
		}
		assertEquals("add(u8 a, u8 b) -> u8", only(at("\t\tv = add(k, add(|")).getLabel());
		XtextResource resource = parse("Empty.cg", "");
		assertNull(service.getSignatureHelp(resource, "", 0));
		assertNull("offset past the end", service.getSignatureHelp(resource, "emit(", 99));
		assertNull("negative offset", service.getSignatureHelp(resource, "emit(", -1));
	}
}
