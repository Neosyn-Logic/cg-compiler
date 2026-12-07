/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_ENUM_LITERAL_AMBIGUOUS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.google.inject.Provider;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.CgValidator;

/**
 * TRAPS T230: a bare enum literal that two enums of one task or bundle declare silently took the
 * first enum's value, so {@code v == X} on a {@code B v} compared against A.X. It is now a
 * blocking error that names both qualified forms.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class EnumLiteralAmbiguousTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	@Inject
	private Provider<ResourceSet> resourceSets;

	private List<Diagnostic> ambiguous(Module module) {
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& ERR_ENUM_LITERAL_AMBIGUOUS.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	private List<Diagnostic> ambiguous(String source) throws Exception {
		return ambiguous(parseHelper.parse(source));
	}

	private static String loc(String enums, String test) {
		return "package t;\n"
				+ "task Loc {\n"
				+ enums
				+ "    in push u2 m; out push bool hit;\n"
				+ "    void loop() {\n"
				+ "        B v = (B) m.read();\n"
				+ "        hit.write(" + test + ");\n"
				+ "    }\n"
				+ "}\n";
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_ENUM_LITERAL_AMBIGUOUS));
	}

	@Test
	public void aBareLiteralTwoEnumsDeclare_isAnError() throws Exception {
		List<Diagnostic> d = ambiguous(loc("    enum A { X, Y }\n    enum B { Z, X }\n", "v == X"));
		assertEquals(d.toString(), 1, d.size());
		String msg = d.get(0).getMessage();
		assertTrue(msg, msg.contains("'X' is ambiguous") && msg.contains("Write A.X or B.X."));
	}

	@Test
	public void theQualifiedNames_andAUniqueLiteral_areFine() throws Exception {
		String enums = "    enum A { X, Y }\n    enum B { Z, X }\n";
		assertEquals(List.of(), ambiguous(loc(enums, "v == B.X")));
		assertEquals(List.of(), ambiguous(loc(enums, "v == A.X")));
		assertEquals(List.of(), ambiguous(loc(enums, "v == Z")));
	}

	@Test
	public void twoEnumsOfAnImportedBundle_isAnError() throws Exception {
		ResourceSet rs = resourceSets.get();
		parseHelper.parse("package t;\nbundle Modes {\n    enum A { X, Y }\n    enum B { Z, X }\n}\n", rs);
		Module task = parseHelper.parse("package t;\nimport t.Modes.*;\n"
				+ "task Loc {\n    in push u2 m; out push bool hit;\n"
				+ "    void loop() { u2 v = m.read(); hit.write(v == X); }\n}\n", rs);
		List<Diagnostic> d = ambiguous(task);
		assertEquals(d.toString(), 1, d.size());
	}

	/** The task's own literal shadows an imported bundle's of the same name: inner scope, not ambiguous. */
	@Test
	public void ownEnumShadowingABundleEnum_isFine() throws Exception {
		ResourceSet rs = resourceSets.get();
		parseHelper.parse("package t;\nbundle Modes {\n    enum M { X, Y }\n}\n", rs);
		Module task = parseHelper.parse("package t;\nimport t.Modes.*;\n"
				+ "task Loc {\n    enum B { Z, X }\n    in push u2 m; out push bool hit;\n"
				+ "    void loop() { B v = (B) m.read(); hit.write(v == X); }\n}\n", rs);
		assertEquals(List.of(), ambiguous(task));
	}
}
