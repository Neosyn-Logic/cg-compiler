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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.CgValidator;
import com.neosyn.cg.validation.IssueCodes;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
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
 * <code>i32 W[n] = file("w1.hex");</code>. Every way the file can be wrong is an error on
 * the <code>file(...)</code> call, with one line, the exact names and numbers, and a stable code.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class ArrayFileInitValidationTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	@Inject
	private XtextResourceSet resourceSet;

	private ValidatorTester<CgValidator> validatorTester;

	private static int counter;

	/** Creates the validator tester that checks sources against the compiler's validator. */
	@Before
	public void setUp() {
		validatorTester = new ValidatorTester<>(injector.getInstance(CgValidator.class), injector);
	}

	/**
	 * The "code: message" of every ERROR on a bundle {@code B { elementType W[size] = file(call); }}, with the
	 * file {@code words} next to it.
	 */
	private List<String> errors(String words, String type, int size, String call) throws Exception {
		Path dir = Files.createTempDirectory("t369-");
		try {
			if (words != null) {
				Files.write(dir.resolve("w1.hex"), words.getBytes(StandardCharsets.UTF_8));
			}
			counter++;
			String src = "package test;\nbundle B" + counter + " {\n    " + type + " W[" + size + "] = " + call
					+ ";\n}\n";
			Module m = parseHelper.parse(src, URI.createFileURI(dir.resolve("B" + counter + ".cg").toString()),
					resourceSet);
			assertNotNull(m);
			assertTrue("should parse: " + m.eResource().getErrors(), m.eResource().getErrors().isEmpty());
			List<String> out = new ArrayList<>();
			for (Diagnostic d : validatorTester.validate(m).getDiagnostic().getChildren()) {
				if (d.getSeverity() == Diagnostic.ERROR && d instanceof AbstractValidationDiagnostic) {
					out.add(((AbstractValidationDiagnostic) d).getIssueCode() + ": " + d.getMessage());
				}
			}
			return out;
		} finally {
			Files.deleteIfExists(dir.resolve("w1.hex"));
			Files.deleteIfExists(dir);
		}
	}

	@Test
	public void aGoodFile_isAccepted() throws Exception {
		assertEquals(Collections.emptyList(), errors("// weights\n00000010 FFFFFFFF\n3\n7FFFFFFF 80000000\n", "i32", 5,
				"file(\"w1.hex\")"));
		assertEquals(Collections.emptyList(), errors("0 1 2\n", "u8", 3, "file(\"w1.hex\")"));
		assertEquals(Collections.emptyList(), errors("-3 0 127\n", "i8", 3, "file(\"w1.hex\", dec)"));
	}

	@Test
	public void aMissingFile_isRefusedWithTheFolderItLookedIn() throws Exception {
		List<String> e = errors(null, "i32", 4, "file(\"w1.hex\")");
		assertEquals(e.toString(), 1, e.size());
		assertTrue(e.toString(), e.get(0).startsWith(IssueCodes.ERR_FILE_INIT_NOT_FOUND + ": file 'w1.hex' not found "
				+ "(looked in /"));
		assertTrue(e.toString(), e.get(0).endsWith(")"));
	}

	@Test
	public void aBadToken_isRefusedWithItsLineAndTheToken() throws Exception {
		List<String> e = errors("00 01\n0xZ 03\n", "u8", 4, "file(\"w1.hex\")");
		assertEquals(Collections.singletonList(IssueCodes.ERR_FILE_INIT_BAD_TOKEN
				+ ": w1.hex line 2: bad token '0xZ' (hex digits expected)"), e);
		e = errors("1 2 x3\n", "u8", 3, "file(\"w1.hex\", dec)");
		assertEquals(Collections.singletonList(IssueCodes.ERR_FILE_INIT_BAD_TOKEN
				+ ": w1.hex line 1: bad token 'x3' (decimal number expected)"), e);
	}

	@Test
	public void aValueTooWideForTheElement_isRefused() throws Exception {
		List<String> e = errors("00 01 02\n1FF\n", "u8", 4, "file(\"w1.hex\")");
		assertEquals(Collections.singletonList(IssueCodes.ERR_FILE_INIT_TOO_WIDE
				+ ": w1.hex line 2: value '1FF' does not fit u8 (8 bits)"), e);
		e = errors("128\n", "i8", 1, "file(\"w1.hex\", dec)");
		assertEquals(Collections.singletonList(IssueCodes.ERR_FILE_INIT_TOO_WIDE
				+ ": w1.hex line 1: value '128' does not fit i8 (8 bits)"), e);
	}

	@Test
	public void anEntryCountThatIsNotTheDeclaredSize_isRefused() throws Exception {
		List<String> e = errors("00 01 02\n", "u8", 5, "file(\"w1.hex\")");
		assertEquals(Collections.singletonList(IssueCodes.ERR_FILE_INIT_COUNT
				+ ": w1.hex has 3 entries, W[] declares 5"), e);
		e = errors("00 01 02 03 04 05\n", "u8", 5, "file(\"w1.hex\")");
		assertEquals(Collections.singletonList(IssueCodes.ERR_FILE_INIT_COUNT
				+ ": w1.hex has 6 entries, W[] declares 5"), e);
	}

	@Test
	public void anAddress_isRefused() throws Exception {
		List<String> e = errors("@10 00 01\n", "u8", 2, "file(\"w1.hex\")");
		assertEquals(e.toString(), 1, e.size());
		assertTrue(e.toString(), e.get(0).startsWith(IssueCodes.ERR_FILE_INIT_ADDRESS + ": w1.hex line 1: '@10' is an "
				+ "@address"));
	}

	@Test
	public void otherNamesAndFormats_areRefused() throws Exception {
		List<String> e = errors("00\n", "u8", 1, "file(\"w1.hex\", oct)");
		assertEquals(e.toString(), 1, e.size());
		assertTrue(e.toString(), e.get(0).startsWith(IssueCodes.ERR_FILE_INIT_FORMAT + ":"));
		e = errors("00\n", "u8", 1, "read(\"w1.hex\")");
		assertEquals(e.toString(), 1, e.size());
		assertTrue(e.toString(), e.get(0).startsWith(IssueCodes.ERR_FILE_INIT_FORMAT + ": 'read("));
	}

	@Test
	public void everyFileCodeBlocks() {
		for (String code : new String[] { IssueCodes.ERR_FILE_INIT_NOT_FOUND, IssueCodes.ERR_FILE_INIT_BAD_TOKEN,
				IssueCodes.ERR_FILE_INIT_ADDRESS, IssueCodes.ERR_FILE_INIT_TOO_WIDE, IssueCodes.ERR_FILE_INIT_COUNT,
				IssueCodes.ERR_FILE_INIT_FORMAT, IssueCodes.ERR_FILE_INIT_TYPE }) {
			assertTrue(code, BlockingIssueCodes.CODES.contains(code));
		}
	}
}
