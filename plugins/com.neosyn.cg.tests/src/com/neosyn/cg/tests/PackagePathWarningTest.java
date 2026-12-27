/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_PACKAGE_PATH;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.CgValidator;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.junit4.validation.AssertableDiagnostics;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * A file under a {@code src/} folder whose path below
 * {@code src/} differs from its declared package gets a warning, because the generated HDL goes to
 * the package's folder. Flat files (kit drafts, test fixtures), files directly in {@code src/} and
 * files with no {@code package} line are not checked.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PackagePathWarningTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private ValidatorTester<CgValidator> validatorTester;

	/** Gives each test a fresh validator tester. */
	@Before
	public void setUp() {
		validatorTester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
	}

	private static final String BODY = "task FifoPipe {\n    in push u8 a; out push u8 b;\n"
			+ "    void loop() {\n        b.write(a.read());\n    }\n}\n";

	/** The message of every warning of {@code src} loaded from the file {@code path}. */
	private List<String> warnings(String path, String src) throws Exception {
		XtextResourceSet set = injector.getInstance(XtextResourceSet.class);
		Module m = parseHelper.parse(src, URI.createFileURI(path), set);
		assertNotNull(m);
		assertTrue("should parse: " + m.eResource().getErrors(), m.eResource().getErrors().isEmpty());
		AssertableDiagnostics diagnostics = validatorTester.validate(m);
		List<String> out = new ArrayList<>();
		for (Diagnostic d : diagnostics.getDiagnostic().getChildren()) {
			if (d instanceof AbstractValidationDiagnostic
					&& WARN_PACKAGE_PATH.equals(((AbstractValidationDiagnostic) d).getIssueCode())) {
				assertEquals("a warning, never blocking", Diagnostic.WARNING, d.getSeverity());
				out.add(d.getMessage());
			}
		}
		return out;
	}

	@Test
	public void aMismatchUnderSrcSaysWhereTheHdlGoes() throws Exception {
		List<String> w = warnings("/t22/UART/src/com/neosyn/uart/FifoPipe.cg",
				"package com.example;\n" + BODY);
		assertEquals(w.toString(), 1, w.size());
		assertTrue(w.get(0), w.get(0).contains("`com.example` does not match the folder `src/com/neosyn/uart`"));
		assertTrue(w.get(0), w.get(0).contains("goes to `com/example/`"));
		assertTrue(w.get(0), w.get(0).contains("Change the package to `com.neosyn.uart`"));
	}

	@Test
	public void aMatchingPackageIsSilent() throws Exception {
		assertEquals(0, warnings("/t22/UART/src/com/neosyn/uart/FifoPipe.cg",
				"package com.neosyn.uart;\n" + BODY).size());
	}

	@Test
	public void theNearestSrcCounts() throws Exception {
		// a checkout kept under ~/src/: the project's own src/ is the one that counts
		assertEquals(0, warnings("/home/u/src/UART/src/com/neosyn/uart/FifoPipe.cg",
				"package com.neosyn.uart;\n" + BODY).size());
	}

	@Test
	public void aFileDirectlyInSrcIsNotChecked() throws Exception {
		assertEquals(0, warnings("/t22/UART/src/FifoPipe.cg", "package com.example;\n" + BODY).size());
	}

	@Test
	public void aFlatFileIsNotChecked() throws Exception {
		// what the kit writes: model source flat in a temp folder, any package
		assertEquals(0, warnings("/tmp/cg-kit-1234/FifoPipe.cg", "package com.example;\n" + BODY).size());
	}

	@Test
	public void aFileWithoutPackageIsNotChecked() throws Exception {
		assertEquals(0, warnings("/t22/UART/src/com/neosyn/uart/FifoPipe.cg", BODY).size());
	}
}
