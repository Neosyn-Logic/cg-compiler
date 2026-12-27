/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_INIT_VALUE_OUT_OF_RANGE;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_INIT_CONST;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_INIT_KIND;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_INIT_ON_NETWORK;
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
 * An initial value on a bare `out` port is its reset value. Accepted on a scalar bare `out`
 * (`out bool txd = true;`); refused, with a code and the fix, on an input, a push/stream port, a
 * combinational output, an array port, a value that does not fit the type or is not a constant.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class PortInitialValueTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private List<String> errors(String port) throws Exception {
		Module module = parseHelper.parse("package t;\ntask W { " + port + " void loop() { } }\n");
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic)
				.map(d -> ((AbstractValidationDiagnostic) d).getIssueCode() + ": " + d.getMessage())
				.collect(Collectors.toList());
	}

	private void assertRefused(String port, String code, String message) throws Exception {
		List<String> e = errors(port);
		assertEquals(port + " -> " + e, 1, e.size());
		assertTrue(e.get(0), e.get(0).startsWith(code + ": "));
		assertTrue(e.get(0), e.get(0).contains(message));
	}

	private List<String> netErrors(String netBody) throws Exception {
		Module module = parseHelper.parse("package t;\nnetwork N { " + netBody + " }\n");
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(), module.eResource().getErrors().isEmpty());
		ValidatorTester<CgValidator> tester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
		return tester.validate(module).getDiagnostic().getChildren().stream()
				.filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.filter(d -> d instanceof AbstractValidationDiagnostic)
				.map(d -> ((AbstractValidationDiagnostic) d).getIssueCode() + ": " + d.getMessage())
				.collect(Collectors.toList());
	}

	private static final String TASK = "txTask = new task { out bool tx%s; void loop() { tx = false; } }; ";

	@Test
	public void aNetworkPort_isRefused_andNamesTheDriver() throws Exception {
		List<String> e = netErrors("out bool tx = true; " + String.format(TASK, "") + "this.reads(txTask.tx);");
		List<String> mine = e.stream().filter(m -> m.startsWith(ERR_PORT_INIT_ON_NETWORK + ": "))
				.collect(Collectors.toList());
		assertEquals(e.toString(), 1, mine.size());
		assertTrue(mine.get(0), mine.get(0).contains("Port 'tx' of network 'N' is driven by 'txTask.tx'"));
		assertTrue(mine.get(0), mine.get(0).contains("a reset value here has no effect"));
		assertTrue(mine.get(0), mine.get(0).contains("`tx` of task 'txTask'"));
	}

	@Test
	public void aNetworkPortWithoutFoundDriver_stillRefused() throws Exception {
		List<String> e = netErrors("out bool tx = true;");
		assertTrue(e.toString(), e.stream().anyMatch(m -> m.startsWith(ERR_PORT_INIT_ON_NETWORK + ": ")
				&& m.contains("the task port that drives it")));
	}

	@Test
	public void aTaskPortInsideANetwork_keepsItsOwnResetValue() throws Exception {
		List<String> e = netErrors("out bool tx; " + String.format(TASK, " = true") + "this.reads(txTask.tx);");
		assertTrue(e.toString(), e.stream().noneMatch(m -> m.startsWith(ERR_PORT_INIT_ON_NETWORK)
				|| m.startsWith(ERR_PORT_INIT_KIND)));
		// the task port is not connected to anything: still its own register, still accepted
		List<String> e2 = netErrors("txTask = new task { out bool tx = true; void loop() { tx = false; } };");
		assertTrue(e2.toString(), e2.stream().noneMatch(m -> m.startsWith(ERR_PORT_INIT_ON_NETWORK)
				|| m.startsWith(ERR_PORT_INIT_KIND)));
	}

	@Test
	public void theCodesBlock() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_PORT_INIT_ON_NETWORK));
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_PORT_INIT_KIND));
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_PORT_INIT_CONST));
	}

	@Test
	public void aBareOutWithAConstant_isAccepted() throws Exception {
		assertEquals(List.of(), errors("out bool txd = true;"));
		assertEquals(List.of(), errors("out u8 x = 0x5A;"));
		assertEquals(List.of(), errors("out u8 x = 255, y = 0;"));
	}

	@Test
	public void anInput_isRefused() throws Exception {
		assertRefused("in u8 x = 1;", ERR_PORT_INIT_KIND, "allowed only on a plain bare `out` port");
	}

	@Test
	public void aPushOrStreamOutput_isRefused() throws Exception {
		assertRefused("out push u8 x = 1;", ERR_PORT_INIT_KIND, "allowed only on a plain bare `out` port");
		assertRefused("out stream u8 x = 1;", ERR_PORT_INIT_KIND, "allowed only on a plain bare `out` port");
	}

	@Test
	public void anArrayPort_isRefused() throws Exception {
		assertRefused("out u8 x[2] = 1;", ERR_PORT_INIT_KIND, "allowed only on a plain bare `out` port");
	}

	@Test
	public void aValueThatDoesNotFit_isRefused() throws Exception {
		assertRefused("out u8 x = 300;", ERR_INIT_VALUE_OUT_OF_RANGE, "does not fit u8");
		assertRefused("out bool b = 5;", ERR_INIT_VALUE_OUT_OF_RANGE, "does not fit bool");
	}

	@Test
	public void aValueThatIsNotConstant_isRefused() throws Exception {
		assertRefused("u8 s = 1; out u8 x = s;", ERR_PORT_INIT_CONST, "not a compile-time constant");
	}
}
