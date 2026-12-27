/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_STRUCT_WHOLE_VALUE_USE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.CgValidator;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * {@code Packet p = batch[i];} and {@code Header h = pk.hdr;} were reported by an
 * ERR_STRUCT_WHOLE_VALUE_USE error that was not blocking, so the CLI demoted it to a warning,
 * generate said Success, and both the simulator and the Verilog used 0 for every field.
 * StructSentinelValidationTest covers which shapes raise the code; this pins that it stops the build.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class StructWholeValueBlockingTest {

	private static final String TYPES = "    struct Header { u8 src; u8 dst; }\n"
			+ "    struct Packet { Header hdr; u16 payload; }\n";

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<Diagnostic> wholeValue(String body) throws Exception {
		Module module = parseHelper.parse("package t;\ntask S {\n" + TYPES + "    out u8 q;\n    u8 n;\n"
				+ "    void loop() {\n" + body + "\n    }\n}\n");
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& ERR_STRUCT_WHOLE_VALUE_USE.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
	}

	@Test
	public void isBlocking() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_STRUCT_WHOLE_VALUE_USE));
	}

	@Test
	public void wholeArrayElement_isAnError() throws Exception {
		List<Diagnostic> d = wholeValue("Packet batch[2]; batch[1].hdr.src = 9; Packet p = batch[n]; "
				+ "q.write(p.hdr.src);");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("Whole struct-array elements"));
	}

	@Test
	public void wholeSubStruct_isAnError() throws Exception {
		List<Diagnostic> d = wholeValue("Packet pk; pk.hdr.src = 4; Header h = pk.hdr; q.write(h.src);");
		assertEquals(d.toString(), 1, d.size());
		assertTrue(d.get(0).getMessage(), d.get(0).getMessage().contains("Whole sub-struct values"));
	}

	@Test
	public void sameTypeCopyAndLeafFields_areFine() throws Exception {
		assertEquals(List.of(), wholeValue("Packet batch[2]; batch[n].hdr.src = 9; Packet a; a.hdr.src = "
				+ "batch[n].hdr.src;"
				+ " Packet b = a; q.write(b.hdr.src);"));
	}
}
