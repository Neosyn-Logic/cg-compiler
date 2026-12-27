/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.CgValidator;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.emf.ecore.resource.Resource.Diagnostic;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins the text of diagnostics that no other test reads, so that restructuring the validators and the
 * syntax-error rules cannot change what customers' tools and LLMs see.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ValidationMessagesCharacterisationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	/** The text of every validation diagnostic of the source (the source must parse). */
	private List<String> validationMessages(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic).map(d -> d.getMessage())
				.collect(Collectors.toList());
	}

	/** The text of every syntax error of the source. */
	private String syntaxErrors(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		return module.eResource().getErrors().stream().map(Diagnostic::getMessage).collect(Collectors.joining("\n"));
	}

	private void assertSyntaxError(String source, String expected) throws Exception {
		String errors = syntaxErrors(source);
		assertTrue("Expected [" + expected + "] in: " + errors, errors.contains(expected));
	}

	private void assertValidation(String source, String expected) throws Exception {
		List<String> messages = validationMessages(source);
		assertTrue("Expected [" + expected + "] in: " + messages,
				messages.stream().anyMatch(m -> m.contains(expected)));
	}

	@Test
	public void unknownPortMethodSuggestsTheNearestOne() throws Exception {
		assertValidation("package p;\ntask T { in u8 x; out u8 y;\n  void loop() { y.write(x.reed()); }\n}\n",
				"Port error: 'x' has no 'reed' -- did you mean 'read()'?");
	}

	@Test
	public void readingAnOutputPortIsRefused() throws Exception {
		assertValidation("package p;\ntask T { in u8 x; out u8 y;\n  void loop() { y.write(y.read()); }\n}\n",
				"Port error: 'read' can only be used on input ports: 'y' is an output");
	}

	@Test
	public void writingAnInputPortIsRefused() throws Exception {
		assertValidation(
				"package p;\ntask T { in u8 x; out u8 y;\n  void loop() { x.write(1); y.write(x.read()); }\n}\n",
				"Port error: 'x' is an input port and cannot be written");
	}

	@Test
	public void bareUseOfPushInputIsRefused() throws Exception {
		assertValidation("package p;\ntask T { in sync u8 x; out u8 y;\n  void loop() { y.write(x + 1); }\n}\n",
				"is a push input: read it with 'x.read()'");
	}

	@Test
	public void readInTheRightOperandOfAndIsWarned() throws Exception {
		assertValidation(
				"package p;\ntask T { in sync bool x; out bool y;\n"
						+ "  void loop() { y.write(x.available() && x.read()); }\n}\n",
				"The read of `x` always happens (it is not short-circuited by `&&`)");
	}

	@Test
	public void positionalReadsInAnotherOrderAreWarned() throws Exception {
		String source = "package p;\n"
				+ "task S { out u8 a; out u8 b; void loop() { a.write(1); b.write(2); } }\n"
				+ "task Q { in u8 a; in u8 b; out u8 y; void loop() { y.write(a.read() + b.read()); } }\n"
				+ "network N { out u8 y;\n  s = new S();\n  q = new Q();\n  q.reads(s.b, s.a);\n"
				+ "  this.reads(q.y);\n}\n";
		assertValidation(source, "Connectivity: 'q.reads' wires by POSITION");
		assertValidation(source, "connect those ports by name (`q.a.reads(s.b);`)");
	}

	@Test
	public void statementDirectlyInTaskBodyIsExplained() throws Exception {
		assertSyntaxError("package p;\ntask T { in u8 x; out u8 y;\n  while (true) { y.write(x.read()); }\n}\n",
				"`while` starts a statement, and a statement cannot stand directly in a task body");
	}

	@Test
	public void assignmentDirectlyInTaskBodyGivesTheResetIdiom() throws Exception {
		assertSyntaxError("package p;\ntask T { in u8 x; out u8 y;\n  u8 s;\n  s = 5;\n"
				+ "  void loop() { y.write(x.read()); }\n}\n", "initialise it where it is declared (`u8 s = 5;`)");
	}

	@Test
	public void statementDirectlyInNetworkBodyIsExplained() throws Exception {
		assertSyntaxError("package p;\ntask A { in u8 x; out u8 y; void loop() { y.write(x.read()); } }\n"
				+ "network N { in u8 x; out u8 y;\n  while (true) { y.write(x.read()); }\n  a = new A();\n}\n",
				"a network body holds no code");
	}

	@Test
	public void foreignBlockKeywordIsExplained() throws Exception {
		assertSyntaxError("package p;\nmodule M { in u8 x; out u8 y; void loop() { y.write(x.read()); } }\n",
				"C⏚ has no `module`");
	}

	@Test
	public void placeholderIsExplained() throws Exception {
		assertSyntaxError("package p;\ntask T { in u8 x; out u8 y;\n  void loop() {\n    ...\n  }\n}\n",
				"`...` is a placeholder, not C⏚ code");
	}

	@Test
	public void extraClosingBraceSaysTheFileEnded() throws Exception {
		assertSyntaxError("package p;\ntask T { in u8 x; out u8 y;\n  void loop() { y.write(x.read()); }\n}\n}\n"
				+ "task U { in u8 x; out u8 y; void loop() { y.write(x.read()); } }\n",
				"the file already ended before this line for the parser");
	}

	@Test
	public void singleQuotedStringIsExplained() throws Exception {
		assertSyntaxError("package p;\ntask T { in u8 x; out u8 y;\n  void loop() { y.write('ab'); }\n}\n",
				"expected one character surrounded by single quotes");
	}
}
