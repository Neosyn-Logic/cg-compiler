/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.cg.validation.IssueCodes.ERR_CAST_IMPOSSIBLE;
import static com.neosyn.cg.validation.IssueCodes.ERR_CONFIRM_UNSUPPORTED;
import static com.neosyn.cg.validation.IssueCodes.ERR_INIT_VALUE_OUT_OF_RANGE;
import static com.neosyn.cg.validation.IssueCodes.ERR_NARROWING;
import static com.neosyn.cg.validation.IssueCodes.ERR_PORT_NO_TYPE;
import static com.neosyn.cg.validation.IssueCodes.ERR_TYPE_MISMATCH;
import static com.neosyn.cg.validation.IssueCodes.ERR_TYPE_ONE_BIT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.validation.BlockingIssueCodes;
import com.neosyn.cg.validation.CgValidator;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.xtext.junit4.validation.AssertableDiagnostics;
import org.eclipse.xtext.junit4.validation.ValidatorTester;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.AbstractValidationDiagnostic;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * A one-bit integer ({@code u1}, {@code i1}, {@code uint<1>} and the other
 * literal-width-1 spellings) and a {@code confirm} port
 * are refused, and the refusal BLOCKS -- on the CLI and in the editor, which read one list
 * ({@link BlockingIssueCodes}).
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class RefusedConstructsTest {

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

	/** Issue codes of the ERROR diagnostics for {@code src}, one entry per diagnostic. */
	private List<String> errorCodes(String src) throws Exception {
		Module m = parseHelper.parse(src);
		assertNotNull(m);
		assertTrue("should parse: " + m.eResource().getErrors(), m.eResource().getErrors().isEmpty());
		AssertableDiagnostics diagnostics = validatorTester.validate(m);
		List<String> codes = new ArrayList<>();
		for (Diagnostic d : diagnostics.getDiagnostic().getChildren()) {
			if (d.getSeverity() == Diagnostic.ERROR && d instanceof AbstractValidationDiagnostic) {
				String code = ((AbstractValidationDiagnostic) d).getIssueCode();
				if (code != null) {
					codes.add(code);
				}
			}
		}
		return codes;
	}

	private static String task(String ports, String body) {
		return "package test;\ntask T {\n" + ports + "\n    void loop() {\n" + body + "\n    }\n}\n";
	}

	private static long count(List<String> codes, String code) {
		return codes.stream().filter(code::equals).count();
	}

	@Test
	public void bothRefusalsBlock_andTheEditorReadsTheSameList() {
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_TYPE_ONE_BIT));
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_CONFIRM_UNSUPPORTED));
		// Two of the codes the editor's old copy lacked: it showed them as warnings the CLI refused.
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_CAST_IMPOSSIBLE));
		assertTrue(BlockingIssueCodes.CODES.contains(ERR_PORT_NO_TYPE));
		// Assigning a const crashed the simulator and wrote to a Verilog localparam
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_CANNOT_ASSIGN_CONST));
	}

	@Test
	public void oneBitIntegers_areRefused() throws Exception {
		List<String> codes = errorCodes(task("    in u1 a; in i1 b; out bool q;",
				"        q.write(a.read() == 0 && b.read() == 0);"));
		assertEquals(codes.toString(), 2, count(codes, ERR_TYPE_ONE_BIT));
	}

	@Test
	public void aLiteralWidthOfOne_isRefusedInEverySpelling() throws Exception {
		String[] types = { "uint<1>", "int<1>", "unsigned<1>", "signed<1>", "unsigned int<1>" };
		for (String t : types) {
			List<String> codes = errorCodes(task("    in " + t + " a; out bool q;", "        q.write(a.read() == 0);"));
			assertEquals(t + " -> " + codes, 1, count(codes, ERR_TYPE_ONE_BIT));
		}
	}

	/** Only a plain `=` may target a bit range; `+=` / `++` on one would read the whole variable. */
	@Test
	public void compoundAssignToABitRange_isRefused() throws Exception {
		List<String> codes = errorCodes(task("    in u8 a; out u16 q;",
				"        u16 w = 0;\n        w[7:4] += 1;\n        w[3:0]++;\n        q.write(w);"));
		assertEquals(codes.toString(), 2, count(codes, com.neosyn.cg.validation.IssueCodes.ERR_RANGE_TARGET_COMPOUND));
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_RANGE_TARGET_COMPOUND));
		List<String> ok = errorCodes(task("    in u8 a; out u16 q;",
				"        u16 w = 0;\n        w[7:4] = 1;\n        w[3:0] = (u4) a.read();\n        q.write(w);"));
		assertEquals(ok.toString(), 0, ok.size());
	}

	/** Bits outside the variable, or reversed, are an error on the source line, read side and target alike. */
	@Test
	public void bitRangeOutsideTheVariable_isRefusedOnBothSides() throws Exception {
		for (String stmt : new String[] { "w[9:4] = 1;", "q.write(w[9:4]);", "w[4:7] = 1;", "q.write(w[4:7]);" }) {
			List<String> codes = errorCodes(task("    in u8 a; out u8 q;",
					"        u8 w = a.read();\n        " + stmt + "\n        q.write(w);"));
			assertEquals(stmt + " -> " + codes, 1, count(codes, ERR_TYPE_MISMATCH));
		}
	}

	/** The value is checked against the range width like any assignment: a wider one needs a cast. */
	@Test
	public void widerValueIntoABitRange_needsACast() throws Exception {
		List<String> codes = errorCodes(task("    in u8 a; out u16 q;",
				"        u16 w = 0;\n        w[7:4] = a.read();\n        q.write(w);"));
		assertEquals(codes.toString(), 1, count(codes, ERR_NARROWING));
	}

	@Test
	public void widerOrNamedWidths_areAccepted() throws Exception {
		// uint<2> is two bits; a width given by a name is not judged here (a generic's width-1 instance is legitimate)
		List<String> codes = errorCodes("package test;\ntask T {\n    const int W = 1;\n    in uint<2> a; in "
				+ "uint<W> b; out bool q;\n"
				+ "    void loop() {\n        q.write(a.read() == 0 && b.read() == 0);\n    }\n}\n");
		assertEquals(codes.toString(), 0, count(codes, ERR_TYPE_ONE_BIT));
	}

	private static String stateVars(String decls) {
		return "package test;\ntask T {\n" + decls + "\n    out u8 q;\n    void loop() {\n        q.write(1);\n    "
				+ "}\n}\n";
	}

	/** `u2 w = 50;` was stored as 2 without a word. */
	@Test
	public void initialValueThatDoesNotFit_isRefused() throws Exception {
		String[] bad = { "    u2 w = 50;", "    u8 w = 256;", "    u8 w = -1;", "    i4 w = 8;", "    i4 w = -9;" };
		for (String d : bad) {
			List<String> codes = errorCodes(stateVars(d));
			assertEquals(d + " -> " + codes, 1, count(codes, ERR_INIT_VALUE_OUT_OF_RANGE));
		}
	}

	@Test
	public void initialValueAtTheEdges_isAccepted() throws Exception {
		List<String> codes = errorCodes(stateVars("    u2 a = 3; u8 b = 255; u8 c = 0; i4 d = 7; i4 e = -8; u16 f = "
				+ "0xFFFF;"));
		assertEquals(codes.toString(), 0, count(codes, ERR_INIT_VALUE_OUT_OF_RANGE));
	}

	/** A 5-value initialiser for a 2-element array crashed the simulator. */
	@Test
	public void arrayInitialiserLongerThanTheArray_isRefused() throws Exception {
		List<String> codes = errorCodes(stateVars("    u5 w[2] = { 1, 2, 1, 2, 1 };"));
		assertEquals(codes.toString(), 1, count(codes, ERR_INIT_VALUE_OUT_OF_RANGE));
		codes = errorCodes(stateVars("    u4 w[3] = { 1, 2, 16 };"));   // right length, one element too big
		assertEquals(codes.toString(), 1, count(codes, ERR_INIT_VALUE_OUT_OF_RANGE));
	}

	@Test
	public void arrayInitialiserOfTheRightLengthOrShorter_isAccepted() throws Exception {
		List<String> codes = errorCodes(stateVars("    u4 a[3] = { 1, 2, 15 }; u4 b[4] = { 1, 2 };"));
		assertEquals(codes.toString(), 0, count(codes, ERR_INIT_VALUE_OUT_OF_RANGE));
	}

	@Test
	public void bundleConstantThatDoesNotFit_isRefused() throws Exception {
		List<String> codes = errorCodes("package test;\nbundle B {\n    u2 w = 50;\n}\n");
		assertEquals(codes.toString(), 1, count(codes, ERR_INIT_VALUE_OUT_OF_RANGE));
	}

	@Test
	public void bool_isAccepted() throws Exception {
		List<String> codes = errorCodes(task("    in bool a; out bool q;", "        q.write(!a.read());"));
		assertEquals(codes.toString(), 0, count(codes, ERR_TYPE_ONE_BIT));
	}

	@Test
	public void confirm_isRefusedInEverySpelling() throws Exception {
		// inline, parentheses, block, and the deprecated `sync ack` / `(ack)`: one error per port
		String[] spellings = {
				"    in stream u8 x; out confirm u8 y;",
				"    in stream u8 x; out u8 y(confirm);",
				"    in stream u8 x; confirm { out u8 y; }",
				"    in stream u8 x; out sync ack u8 y;",
				"    in stream u8 x; out u8 y(ack);",
		};
		for (String ports : spellings) {
			List<String> codes = errorCodes(task(ports, "        y.write(x.read());"));
			assertEquals(ports + " -> " + codes, 1, count(codes, ERR_CONFIRM_UNSUPPORTED));
		}
	}

	@Test
	public void confirm_inheritedFromACommaList_isRefused() throws Exception {
		// `y2` has no type of its own: it takes type AND interface from `y1`
		List<String> codes = errorCodes(task("    in stream u8 x; out confirm u8 y1, y2;",
				"        u8 v = x.read();\n        y1.write(v);\n        y2.write(v);"));
		assertEquals(codes.toString(), 2, count(codes, ERR_CONFIRM_UNSUPPORTED));
	}

	private static final String BOOL_STATE = "    in stream bool a; out stream u4 n;\n    bool buf[2][4]; bool rowp;";

	/** `1 - rowp` was a warning, and in an index not reported at all; IR generation then crashed. */
	@Test
	public void arithmeticOnABool_isRefused_inAnIndexToo() throws Exception {
		String[] bodies = {
				"        u4 z = 1 - rowp; n.write(z);",
				"        bool x = buf[1 - rowp][1]; n.write(x ? 1 : 0);",
				"        buf[1 - rowp][1] = a.read(); n.write(0);",
				"        u4 z = rowp << 1; n.write(z);",
		};
		for (String body : bodies) {
			List<String> codes = errorCodes(task(BOOL_STATE, body));
			assertEquals(body + " -> "
					+ "" + codes, 1, count(codes, com.neosyn.cg.validation.IssueCodes.ERR_BOOL_ARITHMETIC));
		}
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_BOOL_ARITHMETIC));
	}

	/**
	 * Neither shape is bool ARITHMETIC. Integer arithmetic in an index is fine; `bool == 1` was
	 * once supported on purpose; it is now the
	 * blocking ERR_OPERATOR_UNDEFINED, not this code.
	 */
	@Test
	public void comparingABool_andIntegerIndexArithmetic_areNotThisError() throws Exception {
		String[] bodies = {
				"        bool x = a.read(); n.write(x == 1 ? 1 : 0);",
				"        bool x = buf[(rowp ? 1 : 0)][1]; n.write(x ? 1 : 0);",
				"        u2 i = 1; bool x = buf[1][i + 1]; n.write(x ? 1 : 0);",
		};
		for (String body : bodies) {
			List<String> codes = errorCodes(task(BOOL_STATE, body));
			assertEquals(body + " -> "
					+ "" + codes, 0, count(codes, com.neosyn.cg.validation.IssueCodes.ERR_BOOL_ARITHMETIC));
		}
		List<String> cmp = errorCodes(task(BOOL_STATE, bodies[0]));
		assertEquals(bodies[0] + " -> "
				+ "" + cmp, 1, count(cmp, com.neosyn.cg.validation.IssueCodes.ERR_OPERATOR_UNDEFINED));
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_OPERATOR_UNDEFINED));
	}

	/**
	 * A validation phase that throws skips the rest of the entity's checks. It was a
	 * warning and the CLI printed "Success!" (a null-typed `?:` condition NPE'd the
	 * whole type check). Its code must block. No shape is known to throw any more, so this pins the
	 * code; the behaviour is CgValidator.guarded().
	 */
	@Test
	public void anUnfinishedCheck_blocks() {
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_CHECK_DID_NOT_FINISH));
	}

	/** A bit or a slice of a bool was a narrowing warning; then an NPE (bit) or wrong HDL (slice). */
	@Test
	public void selectingBitsOfABool_isRefused() throws Exception {
		String ports = "    in push u16 w; out push u8 lo;\n    bool flags[4];";
		String[] bodies = {
				"        bool v = w.read(); lo.write(v[7:0]);",
				"        bool v = w.read(); lo.write(v[3] ? 1 : 0);",
				"        bool v = w.read(); v[0] = true; lo.write(v ? 1 : 0);",
				"        lo.write(flags[1][2] ? 1 : 0);",
				"        bool v = w.read(); lo.write(w.available() ? v[7:0] : 0);",
		};
		for (String body : bodies) {
			List<String> codes = errorCodes(task(ports, body));
			assertEquals(body + " -> "
					+ "" + codes, 1, count(codes, com.neosyn.cg.validation.IssueCodes.ERR_BOOL_BIT_SELECT));
		}
		String[] fine = {
				"        u16 v = w.read(); lo.write(v[7:0]);",
				"        u16 v = w.read(); lo.write(v[3] ? 1 : 0);",
				"        lo.write(flags[1] ? 1 : 0);",
		};
		for (String body : fine) {
			List<String> codes = errorCodes(task(ports, body));
			assertEquals(body + " -> "
					+ "" + codes, 0, count(codes, com.neosyn.cg.validation.IssueCodes.ERR_BOOL_BIT_SELECT));
		}
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_BOOL_BIT_SELECT));
	}

	/**
	 * `v[i]` with a `for` index (or any run-time index) was a type-mismatch warning, then the
	 * simulator, Verilog and VHDL all used a fixed bit -- a popcount loop gave 0. A constant index is fine.
	 */
	@Test
	public void aBitSelectWithARunTimeIndex_isRefused() throws Exception {
		String ports = "    in push u16 w; out push u8 lo;\n    const int K = 3;";
		String[] bodies = {
				"        u16 v = w.read(); u8 c = 0; for (int i = 0; i < 16; i++) { if (v[i]) { c++; } } lo.write(c);",
				"        u16 v = w.read(); u4 k = (u4) v; lo.write(v[k] ? 1 : 0);",
				"        u16 v = w.read(); for (int i = 0; i < 8; i++) { v[i] = 1; } lo.write((u8) v);",
		};
		for (String body : bodies) {
			List<String> codes = errorCodes(task(ports, body));
			assertEquals(body + " -> " + codes, 1,
					count(codes, com.neosyn.cg.validation.IssueCodes.ERR_NON_CONSTANT_BIT_SELECT));
		}
		String[] fine = {
				"        u16 v = w.read(); lo.write(v[3] ? 1 : 0);",
				"        u16 v = w.read(); lo.write(v[K] ? 1 : 0);",
				"        u16 v = w.read(); lo.write(v[K + 1] ? 1 : 0);",
				"        u16 v = w.read(); v[K] = 1; lo.write((u8) v);",
		};
		for (String body : fine) {
			List<String> codes = errorCodes(task(ports, body));
			assertEquals(body + " -> " + codes, 0,
					count(codes, com.neosyn.cg.validation.IssueCodes.ERR_NON_CONSTANT_BIT_SELECT));
		}
		// an ARRAY port's index selects the port, not a bit: it keeps the port-index message
		List<String> portCodes = errorCodes(task("    in push u8 W[4]; out push u8 lo;\n    u8 i;",
				"        i = 1; lo.write(W[i].read());"));
		assertEquals("W[i].read() -> " + portCodes, 0,
				count(portCodes, com.neosyn.cg.validation.IssueCodes.ERR_NON_CONSTANT_BIT_SELECT));
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_NON_CONSTANT_BIT_SELECT));
	}

	/**
	 * A push or stream input used as a value without `.read()` -- `acc + x` -- had no
	 * diagnostic: the simulator waited for the input, the Verilog used the data wires every clock.
	 */
	@Test
	public void aPushInputUsedWithoutRead_isRefused() throws Exception {
		String ports = "    in push u8 x; in stream u8 s; in u8 b; out push u16 y;\n    u16 acc;";
		String[] bodies = {
				"        acc = (u16) (acc + x); y.write(acc);",
				"        y.write((u16) s);",
				"        if (x == 3) { y.write(1); }",
		};
		for (String body : bodies) {
			List<String> codes = errorCodes(task(ports, body));
			assertEquals(body + " -> " + codes, 1,
					count(codes, com.neosyn.cg.validation.IssueCodes.ERR_PORT_WITHOUT_READ));
		}
		String[] fine = {
				"        acc = (u16) (acc + x.read()); y.write(acc);",
				"        if (s.available()) { y.write((u16) s.read()); }",
				"        y.write((u16) b);", // a bare (wire) input is read by its name
				// a bare use of a port the task also reads: the value just read (AES AddRoundKey)
				"        acc = (u16) x.read(); y.write((u16) (acc + x));",
				// a bare use next to `.available()` on the same port (Ethernet RGMII_Recv)
				"        if (s.available()) { y.write((u16) s); }",
		};
		for (String body : fine) {
			List<String> codes = errorCodes(task(ports, body));
			assertEquals(body + " -> " + codes, 0,
					count(codes, com.neosyn.cg.validation.IssueCodes.ERR_PORT_WITHOUT_READ));
		}
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_PORT_WITHOUT_READ));
	}

	/**
	 * A duplicate declaration was reported but did not block: a `const` declared twice made
	 * `simulate` die with a ClassFormatError (duplicate field), a local declared twice in one block
	 * silently kept the second, and `generate` printed Success! for both.
	 */
	@Test
	public void aDuplicateDeclaration_blocks() throws Exception {
		String dup = com.neosyn.cg.validation.IssueCodes.ERR_DUPLICATE_DECLARATIONS;
		String port = "    push { in u8 x; out u8 y; }";
		String twoConsts = "package test;\ntask T {\n    const int N = 4;\n    const int N = 5;\n" + port
				+ "\n    void loop() { y.write((u8) (x.read() + N)); }\n}\n";
		assertTrue(twoConsts + " -> " + errorCodes(twoConsts), count(errorCodes(twoConsts), dup) >= 1);
		String twoLocals = task(port, "        u8 v = x.read();\n        u8 v = 0;\n        y.write(v);");
		assertTrue(twoLocals + " -> " + errorCodes(twoLocals), count(errorCodes(twoLocals), dup) >= 1);
		// the same local name in two SIBLING blocks is two variables, not a duplicate
		String siblings = task(port, "        u8 a = x.read();\n        if (a > 3) { u8 t = a; y.write(t); }"
				+ " else { u8 t = 1; y.write(t); }");
		assertEquals(siblings + " -> " + errorCodes(siblings), 0, count(errorCodes(siblings), dup));
		assertTrue(BlockingIssueCodes.CODES.contains(dup));
	}

	private static String combinational(String fields, String body) {
		return "package test;\ntask T {\n    properties { type: \"combinational\" }\n"
				+ "    push { in u3 addr; out u2 y; }\n" + fields + "\n    void loop() {\n" + body + "\n    }\n}\n";
	}

	/** A written state variable in a combinational task became a latch behind a warning. */
	@Test
	public void aCombinationalTaskThatWritesStateIsRefused() throws Exception {
		String[][] cases = {
				{ "    u3 last;", "        if (addr.available()) { last = addr.read(); }\n        y.write((u2) "
						+ "(last >> 1));" },
				{ "    u2 t[4];", "        u3 a = addr.read(); t[1] = (u2) a; y.write(t[0]);" },
				{ "    u2 n;", "        u3 a = addr.read(); n++; y.write(n);" },
		};
		for (String[] c : cases) {
			List<String> codes = errorCodes(combinational(c[0], c[1]));
			assertEquals(c[0] + " -> " + codes, 1,
					count(codes, com.neosyn.cg.validation.IssueCodes.ERR_COMBINATIONAL_STATE));
		}
		assertTrue(BlockingIssueCodes.CODES.contains(com.neosyn.cg.validation.IssueCodes.ERR_COMBINATIONAL_STATE));
	}

	/** A table it only reads is a ROM (Intel-8088 BIU_RF): no error. */
	@Test
	public void aCombinationalTaskThatOnlyReadsATableIsAccepted() throws Exception {
		List<String> codes = errorCodes(combinational("    u2 table[4] = {0, 1, 2, 3};",
				"        u3 a = addr.read(); y.write(table[(u2) a]);"));
		assertEquals(codes.toString(), 0, count(codes, com.neosyn.cg.validation.IssueCodes.ERR_COMBINATIONAL_STATE));
	}

	@Test
	public void pushAndStream_areAccepted() throws Exception {
		List<String> codes = errorCodes(task("    in stream u8 x; out push u8 p; out stream u8 s;",
				"        u8 v = x.read();\n        p.write(v);\n        s.write(v);"));
		assertEquals(codes.toString(), 0, count(codes, ERR_CONFIRM_UNSUPPORTED));
	}
}
