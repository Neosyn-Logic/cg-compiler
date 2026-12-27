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
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.ide.server.CgDiagnostician;
import com.neosyn.cg.ide.server.ValidationHelper;
import com.neosyn.cg.validation.CgValidator;
import com.neosyn.cg.validation.IssueCodes;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.eclipse.emf.common.util.BasicDiagnostic;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.EValidatorRegistrar;
import org.junit.Test;
import org.junit.runner.RunWith;

/** A {@code // cg-allow} that silences nothing warns, and only when the whole file was checked. */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class UnusedAllowPragmaTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	/**
	 * Parses under this class's own URI: the shared instantiator keys entities by URI, so the default one would
	 * leave this class's networks in the way of later tests.
	 */
	private Module parse(String source) throws Exception {
		return parseHelper.parse(source, URI.createURI("unusedAllow.cg"),
				injector.getInstance(XtextResourceSet.class));
	}

	private List<AbstractValidationDiagnostic> validate(String source, CheckMode mode) throws Exception {
		Module module = parse(source);
		Diagnostician diagnostician = CgDiagnostician.create(injector.getInstance(EValidatorRegistrar.class),
				injector.getInstance(CgValidator.class), "com.neosyn.cg.Cg");
		Map<Object, Object> context = diagnostician.createDefaultContext();
		context.put(CheckMode.KEY, mode);
		BasicDiagnostic chain = new BasicDiagnostic();
		diagnostician.validate(module, chain, context);
		return chain.getChildren().stream().filter(AbstractValidationDiagnostic.class::isInstance)
				.map(AbstractValidationDiagnostic.class::cast).collect(Collectors.toList());
	}

	private long count(String source, String code) throws Exception {
		return validate(source, CheckMode.ALL).stream().filter(d -> code.equals(d.getIssueCode())).count();
	}

	private long unused(String source) throws Exception {
		return count(source, IssueCodes.WARN_ALLOW_UNUSED);
	}

	/** A task whose line 6 sum wraps, with room above that line, at its end and below it. */
	private static String task(String above, String eol, String below) {
		return "package t;\n"
				+ "task T {\n"
				+ "    in u8 a; in u8 b; out u8 y;\n"
				+ "    void loop() {\n"
				+ above
				+ "        u8 s = a.read() + b.read();" + eol + "\n"
				+ below
				+ "        y.write(s);\n"
				+ "    }\n"
				+ "}\n";
	}

	private static final String ALLOW = "// cg-allow sumWraps: wanted";

	@Test
	public void usedPragma_isQuiet() throws Exception {
		assertEquals(0, unused(task("        " + ALLOW + "\n", "", "")));
		assertEquals(0, unused(task("", " " + ALLOW, "")));
		assertEquals(0, count(task("", " " + ALLOW, ""), IssueCodes.WARN_SUM_WRAPS));
	}

	@Test
	public void unusedPragma_warnsOnItsOwnRange() throws Exception {
		String source = task("", "", "        // cg-allow wideMultiply: nothing wide\n");
		List<AbstractValidationDiagnostic> found = validate(source, CheckMode.ALL).stream()
				.filter(d -> IssueCodes.WARN_ALLOW_UNUSED.equals(d.getIssueCode())).collect(Collectors.toList());
		assertEquals(1, found.size());
		assertEquals("this cg-allow silences nothing (wideMultiply): remove it, or move it to the end of the"
				+ " flagged line or the line above it", found.get(0).getMessage());
		assertEquals(Diagnostic.WARNING, found.get(0).getSeverity());
		assertEquals(1, unused(task("", " // cg-allow wideMultiply: nothing wide", "")));
	}

	@Test
	public void pragmaOnTheWrongLine_warnsNextToTheWarningItMissed() throws Exception {
		String source = task("", "", "        " + ALLOW + "\n");
		assertEquals(1, count(source, IssueCodes.WARN_SUM_WRAPS));
		assertEquals(1, unused(source));
	}

	@Test
	public void stackedPragmas_onlyTheIdleOneWarns() throws Exception {
		assertEquals(1, unused(task("        // cg-allow wideMultiply: idle\n        " + ALLOW + "\n", "", "")));
	}

	@Test
	public void twoPragmasForOneWarning_areBothUsed() throws Exception {
		assertEquals(0, unused(task("        " + ALLOW + "\n", " " + ALLOW, "")));
	}

	@Test
	public void unknownNameOrNoReason_keepsItsOwnWarningOnly() throws Exception {
		String unknown = task("        // cg-allow noSuchThing: x\n", "", "");
		assertEquals(1, count(unknown, IssueCodes.WARN_ALLOW_UNKNOWN_NAME));
		assertEquals(0, unused(unknown));
		String bare = task("", "", "        // cg-allow sumWraps\n");
		assertEquals(1, count(bare, IssueCodes.WARN_ALLOW_NO_REASON));
		assertEquals(0, unused(bare));
	}

	@Test
	public void namesRaisedElsewhere_areNotJudged() throws Exception {
		assertEquals(0, unused(task("        // cg-allow tooManyWrites: simulator\n", "", "")));
		assertEquals(0, unused(task("        // cg-allow pushInputNotReadEveryCycle: generate\n", "", "")));
		assertEquals(1, unused(task("        // cg-allow fenceNoEffect: idle\n", "", "")));
	}

	@Test
	public void unusedReportCannotBeAllowed() throws Exception {
		String source = task("        // cg-allow allowUnused: x\n", " // cg-allow wideMultiply: idle", "");
		assertEquals(1, unused(source));
		assertEquals(1, count(source, IssueCodes.WARN_ALLOW_UNKNOWN_NAME));
	}

	@Test
	public void fileWithErrors_isNotJudged() throws Exception {
		String idle = "        // cg-allow wideMultiply: idle\n";
		assertEquals(0, unused(task(idle, "", "        u8 t = nothing;\n")));
		assertEquals(0, unused(task(idle, "", "        y.write(\n")));
	}

	@Test
	public void partialCheckModes_doNotJudge() throws Exception {
		String source = task("        // cg-allow wideMultiply: idle\n", "", "");
		for (CheckMode mode : new CheckMode[] {CheckMode.FAST_ONLY, CheckMode.NORMAL_ONLY, CheckMode.EXPENSIVE_ONLY}) {
			assertEquals(mode.toString(), 0, validate(source, mode).stream()
					.filter(d -> IssueCodes.WARN_ALLOW_UNUSED.equals(d.getIssueCode())).count());
		}
	}

	/** A generic task instantiated twice: its sum wraps for width 8 only. */
	private static String generic(String pragma) {
		return "package t;\n"
				+ "task AllowGeneric<int W = 8> {\n"
				+ "    in u8 a; in u8 b; out uint<16> y;\n"
				+ "    void loop() {\n"
				+ "        " + pragma + "\n"
				+ "        uint<W> s = a.read() + b.read();\n"
				+ "        y.write(s);\n"
				+ "    }\n"
				+ "}\n"
				+ "network AllowGenericNet {\n"
				+ "    in u8 a; in u8 b; out uint<16> y; out uint<16> z;\n"
				+ "    g = new AllowGeneric<8>(); h = new AllowGeneric<16>();\n"
				+ "    g.reads(a, b); h.reads(a, b);\n"
				+ "    g.writes(y); h.writes(z);\n"
				+ "}\n";
	}

	@Test
	public void genericTask_isNotJudged() throws Exception {
		assertEquals(List.of(), parse(generic(ALLOW)).eResource().getErrors());
		assertEquals(0, validate(generic(ALLOW), CheckMode.ALL).stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR).count());
		assertEquals(1, count(generic(""), IssueCodes.WARN_SUM_WRAPS));
		assertEquals(0, count(generic(ALLOW), IssueCodes.WARN_SUM_WRAPS));
		assertEquals(0, unused(generic(ALLOW)));
		assertEquals(0, unused(generic("// cg-allow wideMultiply: idle")));
	}

	/** The command line names the pragma's own line, not the file's first one. */
	@Test
	public void commandLine_namesThePragmaLine() throws Exception {
		Module module = parse(task("", " // cg-allow wideMultiply: idle", ""));
		ValidationHelper helper = new ValidationHelper();
		helper.setDiagnostician(CgDiagnostician.create(injector.getInstance(EValidatorRegistrar.class),
				injector.getInstance(CgValidator.class), "com.neosyn.cg.Cg"));
		List<String> found = helper.validate((XtextResource) module.eResource()).getWarnings().stream()
				.filter(w -> w.contains("silences nothing")).collect(Collectors.toList());
		assertEquals(found.toString(), 1, found.size());
		assertTrue(found.get(0), found.get(0).contains(":5: this cg-allow"));
	}
}
