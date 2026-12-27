/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.WARN_ARRAY_IN_FLIP_FLOPS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.CgValidator;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Guards the array-in-flip-flops hint (WARN_ARRAY_IN_FLIP_FLOPS): a state array of at least 1024
 * bits that an unrolled constant-bound loop writes in one cycle AND that is read at a runtime index
 * becomes flip-flops and a wide mux. The hint must stay silent on a loop spread over cycles (fence),
 * on a while loop, on a small array, on an array nothing reads at a runtime index (shift register),
 * and it is a warning, never an error. Hardware numbers behind it: see ArrayStorageChecker.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ArrayInFlipFlopsHintTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private ValidatorTester<CgValidator> validatorTester;

	/** Creates the validator tester that checks sources against the compiler's validator. */
	@Before
	public void setUp() {
		validatorTester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
	}

	/** The hint diagnostics of a module made of one task: {@code stateAndBody} goes inside it. */
	private List<Diagnostic> hints(String stateAndBody) throws Exception {
		Module result = parseHelper.parse("package t;\n"
				+ "task T {\n"
				+ "    in u8 addr; in u8 din; in bool we; out push u8 dout;\n"
				+ stateAndBody
				+ "}\n");
		assertNotNull("parse result", result);
		assertTrue("no parse errors", result.eResource().getErrors().isEmpty());
		List<Diagnostic> found = validatorTester.validate(result).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& WARN_ARRAY_IN_FLIP_FLOPS.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.collect(Collectors.toList());
		for (Diagnostic d : found) {
			assertEquals("the hint is a warning, never an error", Diagnostic.WARNING, d.getSeverity());
		}
		return found;
	}

	/** Builds a loop() that writes at a runtime index, reads at a runtime index, then runs {@code extra}. */
	private static String loopWith(String decl, String extra) {
		return "    " + decl + "\n"
				+ "    void loop() {\n"
				+ "        u8 a = addr.read; u8 d = din.read; bool w = we.read;\n"
				+ "        if (w) { mem[a] = d; }\n"
				+ "        dout.write(mem[a]);\n"
				+ extra
				+ "    }\n";
	}

	private static final String CLEAR_LOOP = "        if (a == 255) { for (u9 i = 0; i < 256; i++) { mem[i] = 0; } }\n";

	@Test
	public void clearLoopInOneCycle_warnsWithTheHardwareAndTheFix() throws Exception {
		List<Diagnostic> found = hints(loopWith("u8 mem[256];", CLEAR_LOOP));
		assertEquals(1, found.size());
		String message = found.get(0).getMessage();
		assertTrue(message, message.contains("'mem' (256 x 8 bits) is written 256 times in one cycle"));
		assertTrue(message, message.contains("2048 flip-flops and a 256-way multiplexer, not a RAM"));
		assertTrue(message, message.contains("fence"));
	}

	@Test
	public void clearLoopInSetup_warns() throws Exception {
		assertEquals(1, hints("    u8 mem[256];\n"
				+ "    void setup() { for (u9 i = 0; i < 256; i++) { mem[i] = 0; } }\n"
				+ loopWith("", "")).size());
	}

	@Test
	public void descendingAndSteppedLoops_countTheirTrips() throws Exception {
		List<Diagnostic> down = hints(loopWith("u8 mem[256];",
				"        for (u9 i = 255; i > 0; i--) { mem[i] = 0; }\n"));
		assertTrue(down.get(0).getMessage(), down.get(0).getMessage().contains("written 255 times"));
		List<Diagnostic> step = hints(loopWith("u8 mem[256];",
				"        for (u9 i = 0; i < 256; i += 2) { mem[i] = 0; }\n"));
		assertTrue(step.get(0).getMessage(), step.get(0).getMessage().contains("written 128 times"));
	}

	@Test
	public void nestedLoops_multiplyTheirTrips() throws Exception {
		List<Diagnostic> found = hints(loopWith("u8 mem[256];",
				"        for (u5 i = 0; i < 16; i++) { for (u5 j = 0; j < 16; j++) { mem[(u8) (i * 16 + j)] = 0; } "
						+ "}\n"));
		assertEquals(1, found.size());
		assertTrue(found.get(0).getMessage(), found.get(0).getMessage().contains("written 256 times"));
	}

	@Test
	public void loopWithAFence_oneElementPerCycle_isSilent() throws Exception {
		assertTrue(hints(loopWith("u8 mem[256];",
				"        if (a == 255) { for (u9 i = 0; i < 256; i++) { mem[i] = 0; fence; } }\n")).isEmpty());
	}

	@Test
	public void whileLoop_isSilent() throws Exception {
		assertTrue(hints(loopWith("u8 mem[256];",
				"        u9 k = 0; while (k < 256) { mem[k] = 0; k++; }\n")).isEmpty());
	}

	@Test
	public void noWriteLoop_isSilent() throws Exception {
		assertTrue(hints(loopWith("u8 mem[256];", "")).isEmpty());
	}

	@Test
	public void noRuntimeRead_shiftRegisterIsFlipFlopsByDesign_isSilent() throws Exception {
		assertTrue(hints("    u8 mem[256];\n"
				+ "    void loop() {\n"
				+ "        u8 d = din.read;\n"
				+ "        for (u9 i = 0; i < 255; i++) { mem[255 - i] = mem[254 - i]; }\n"
				+ "        mem[0] = d;\n"
				+ "        dout.write(mem[255] + mem[100]);\n"
				+ "    }\n").isEmpty());
	}

	@Test
	public void sizeEdge_1024BitsWarns_1016DoesNot() throws Exception {
		String clear = "        for (u9 i = 0; i < 64; i++) { mem[i] = 0; }\n";
		assertEquals("128 x 8 = 1024 bits", 1, hints(loopWith("u8 mem[128];", clear)).size());
		assertTrue("127 x 8 = 1016 bits", hints(loopWith("u8 mem[127];", clear)).isEmpty());
	}

	@Test
	public void constantArray_isSilent() throws Exception {
		assertTrue(hints("    const u8 mem[256] = {1, 2, 3};\n"
				+ "    void loop() {\n"
				+ "        u8 a = addr.read;\n"
				+ "        dout.write(mem[a]);\n"
				+ "    }\n").isEmpty());
	}

	/** The Fft64 butterfly: 2 runtime reads, 2 runtime writes of one array in one cycle. */
	private static final String BUTTERFLY = "        u6 k = (u6) a; u6 k2 = (u6) (a + 1);\n"
			+ "        int<16> p = xr[k]; int<16> q = xr[k2];\n"
			+ "        xr[k] = (int<16>) (p + q);\n"
			+ "        xr[k2] = (int<16>) (p - q);\n"
			+ "        dout.write((u8) p);\n";

	private static String butterfly(String body) {
		return "    int<16> xr[64];\n    void loop() {\n        u8 a = addr.read;\n" + body + "    }\n";
	}

	@Test
	public void fft64Butterfly_twoWritesTwoReadsInOneCycle_warnsWithTheReason() throws Exception {
		List<Diagnostic> found = hints(butterfly(BUTTERFLY));
		assertEquals(1, found.size());
		String m = found.get(0).getMessage();
		assertTrue(m, m.contains("'xr' (64 x 16 bits) has 2 writes and 2 reads at different indexes in one cycle"));
		assertTrue(m, m.contains("cannot be a RAM (a block RAM has at most 2 ports, one write each, and a registered "
				+ "read)"));
		assertTrue(m, m.contains("1024 flip-flops and a 64-way multiplexer"));
		assertTrue(m, m.contains("one write and one registered read per cycle") && m.contains("std.mem"));
	}

	@Test
	public void twoWritesSeparatedByAFence_areOnePerCycle_silent() throws Exception {
		assertTrue(hints(butterfly("        u6 k = (u6) a; u6 k2 = (u6) (a + 1);\n"
				+ "        int<16> p = xr[k];\n"
				+ "        xr[k] = p + 1;\n"
				+ "        fence;\n"
				+ "        xr[k2] = p - 1;\n")).isEmpty());
	}

	@Test
	public void writesInExclusiveBranches_areOnePerCycle_silent() throws Exception {
		assertTrue(hints(butterfly("        u6 k = (u6) a;\n"
				+ "        int<16> p = xr[k];\n"
				+ "        if (a > 3) { xr[k] = p + 1; } else { xr[k] = p - 1; }\n")).isEmpty());
	}

	@Test
	public void oneWriteOneRead_isTheRamShape_silent() throws Exception {
		assertTrue(hints(butterfly("        u6 k = (u6) a; u6 k2 = (u6) (a + 1);\n"
				+ "        xr[k] = (int<16>) a;\n"
				+ "        dout.write((u8) xr[k2]);\n")).isEmpty());
	}

	@Test
	public void twoWritesButNoRuntimeRead_isShiftRegister_silent() throws Exception {
		assertTrue(hints(butterfly("        u6 k = (u6) a; u6 k2 = (u6) (a + 1);\n"
				+ "        xr[k] = (int<16>) a;\n"
				+ "        xr[k2] = (int<16>) a;\n")).isEmpty());
	}

	@Test
	public void twoWritesOnSmallArray_silent() throws Exception {
		String small = BUTTERFLY.replace("xr", "xr");
		assertTrue(hints("    int<16> xr[32];\n    void loop() {\n        u8 a = addr.read;\n" + small + "    }\n")
				.isEmpty());
	}

	/** One task with a clearing loop over array {@code arr}, named {@code name}, plus an optional property line. */
	private static String clearTask(String name, String arr, String props) {
		return "task " + name + " {\n    " + props + "\n    in u8 addr; in u8 din; in bool we; out push u8 dout;\n"
				+ loopWith("u8 mem[256];", CLEAR_LOOP).replace("mem", arr) + "}\n";
	}

	private static final String TEST_NET = "network Bench { properties { test: { terminate: \"x.finished\" } } m = "
			+ "new Model(); }\n";

	private List<String> warnedArrays(String file) throws Exception {
		Module result = parseHelper.parse("package t;\n" + file);
		assertNotNull("parse result", result);
		assertTrue("no parse errors: " + result.eResource().getErrors(), result.eResource().getErrors().isEmpty());
		return validatorTester.validate(result).getDiagnostic().getChildren().stream()
				.filter(d -> d instanceof AbstractValidationDiagnostic
						&& WARN_ARRAY_IN_FLIP_FLOPS.equals(((AbstractValidationDiagnostic) d).getIssueCode()))
				.map(d -> d.getMessage().substring(0, d.getMessage().indexOf("' (") + 1))
				.sorted().collect(Collectors.toList());
	}

	@Test
	public void mixedFile_warnsOnTheDesignTask_notOnTheTestTask() throws Exception {
		assertEquals(List.of("'dmem'"), warnedArrays(clearTask("Design", "dmem", "") + clearTask("Model", "tmem", "")
				+ TEST_NET));
	}

	@Test
	public void taskWithATestProperty_isSilent() throws Exception {
		assertEquals(List.of(), warnedArrays(clearTask("Model", "tmem", "properties { test: { terminate: \"x\" } }")));
	}

	@Test
	public void monitorTask_isSilent() throws Exception {
		assertEquals(List.of(), warnedArrays(clearTask("BusMonitor", "tmem", "")));
	}

	@Test
	public void taskAlsoInstantiatedByADesignNetwork_isChecked() throws Exception {
		assertEquals(List.of("'tmem'"), warnedArrays(clearTask("Model", "tmem", "") + TEST_NET
				+ "network Top { m = new Model(); }\n"));
	}

	@Test
	public void twoWritesInATestbenchFile_designTaskStillChecked() throws Exception {
		assertEquals(List.of("'xr'"), warnedArrays("task T {\n    in u8 addr; out push u8 dout;\n"
				+ butterfly(BUTTERFLY)
				+ "}\nnetwork N { properties { test: { terminate: \"x.finished\" } } }\n"));
	}
}
