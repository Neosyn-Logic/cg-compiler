/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.ide.server.CgDiagnostician;
import com.neosyn.cg.validation.CgValidator;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.cg.validation.WarningAllow;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.eclipse.emf.common.util.BasicDiagnostic;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.eclipse.xtext.validation.EValidatorRegistrar;
import org.junit.Test;
import org.junit.runner.RunWith;

/** {@code // cg-allow} silences the warnings of the composed validators like any other, and never an error. */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ComposedAllowPragmaTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<AbstractValidationDiagnostic> validate(String path, String source) throws Exception {
		Module module = parseHelper.parse(source, URI.createFileURI(path),
				injector.getInstance(XtextResourceSet.class));
		assertEquals("should parse", List.of(), module.eResource().getErrors());
		Diagnostician diagnostician = CgDiagnostician.create(injector.getInstance(EValidatorRegistrar.class),
				injector.getInstance(CgValidator.class), "com.neosyn.cg.Cg");
		Map<Object, Object> context = diagnostician.createDefaultContext();
		BasicDiagnostic chain = new BasicDiagnostic();
		diagnostician.validate(module, chain, context);
		return chain.getChildren().stream().filter(AbstractValidationDiagnostic.class::isInstance)
				.map(AbstractValidationDiagnostic.class::cast).collect(Collectors.toList());
	}

	private long count(List<AbstractValidationDiagnostic> found, String code) {
		return found.stream().filter(d -> code.equals(d.getIssueCode())).count();
	}

	/**
	 * Checks {@code code} on {@code source}, whose {@code %s} ends the flagged line: shown bare, silenced by
	 * its pragma, and the pragma reported when nothing is there to silence ({@code clean}, same form).
	 */
	private void silenced(String path, String code, String source, String clean) throws Exception {
		String pragma = " // cg-allow " + WarningAllow.nameOf(code) + ": wanted";

		assertEquals(1, count(validate(path, String.format(source, "")), code));

		List<AbstractValidationDiagnostic> allowed = validate(path, String.format(source, pragma));
		assertEquals(0, count(allowed, code));
		assertEquals(0, count(allowed, IssueCodes.WARN_ALLOW_UNUSED));

		assertEquals(1, count(validate(path, String.format(clean, pragma)), IssueCodes.WARN_ALLOW_UNUSED));
	}

	private static final String FLAT = "/t/W.cg";

	private static String task(String ports, String body) {
		return "package t;\ntask T {\n    " + ports + "\n    u8 n;\n    void loop() {\n" + body + "    }\n}\n";
	}

	@Test
	public void fenceNoEffect() throws Exception {
		String ports = "out u8 y;";
		silenced(FLAT, IssueCodes.WARN_FENCE_NO_EFFECT, task(ports, "        fence;%s\n        y.write(n);\n"),
				task(ports, "        y.write(n);%s\n"));
	}

	@Test
	public void portHdlKeyword() throws Exception {
		String source = "package t;\ntask T {\n    in u8 a;\n    out u8 %s;%%s\n"
				+ "    void loop() { %s.write(a.read()); }\n}\n";
		silenced(FLAT, IssueCodes.WARN_PORT_HDL_KEYWORD, String.format(source, "signal", "signal"),
				String.format(source, "y", "y"));
	}

	@Test
	public void packagePathMismatch() throws Exception {
		String source = "package %s;%%s\ntask FifoPipe {\n    in push u8 a; out push u8 b;\n"
				+ "    void loop() { b.write(a.read()); }\n}\n";
		silenced("/t/UART/src/com/neosyn/uart/FifoPipe.cg", IssueCodes.WARN_PACKAGE_PATH,
				String.format(source, "com.example"), String.format(source, "com.neosyn.uart"));
	}

	@Test
	public void readNotShortCircuited() throws Exception {
		String ports = "in push u8 a; out u8 y;";
		silenced(FLAT, IssueCodes.WARN_READ_NOT_SHORT_CIRCUITED,
				task(ports, "        bool c = a.available() && a.read() == 1;%s\n        y.write(c ? 1 : 0);\n"),
				task(ports, "        bool c = a.available();%s\n        y.write(c ? 1 : 0);\n"));
	}

	/**
	 * No source raises this one: an instance's scope offers its ports only, so {@code c.count} is a link error.
	 * Only the idle pragma can be checked.
	 */
	@Test
	public void crossInstanceStateAccess_idlePragmaIsReported() throws Exception {
		String source = task("out u8 y;", "        y.write(n); // cg-allow crossInstanceStateAccess: idle\n");
		assertEquals(1, count(validate(FLAT, source), IssueCodes.WARN_ALLOW_UNUSED));
	}

	@Test
	public void errorsAreNeverSilenced() throws Exception {
		String source = task("in u8 a; out u8 y;",
				"        y.write(a.ready);%s\n");
		List<AbstractValidationDiagnostic> bare = validate(FLAT, String.format(source, ""));
		long errors = bare.stream().filter(d -> d.getSeverity() == Diagnostic.ERROR).count();
		assertEquals("one error expected: " + bare, true, errors > 0);
		StringBuilder pragmas = new StringBuilder();
		for (String name : WarningAllow.knownNames().keySet()) {
			pragmas.append("\n        // cg-allow ").append(name).append(": all");
		}
		List<AbstractValidationDiagnostic> allowed = validate(FLAT, task("in u8 a; out u8 y;",
				pragmas.substring(1) + "\n        y.write(a.ready);\n"));
		assertEquals(errors, allowed.stream().filter(d -> d.getSeverity() == Diagnostic.ERROR).count());
	}
}
