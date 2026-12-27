/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static com.neosyn.neosynide.NeosynIdeModule.VHDL;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.google.inject.name.Named;
import com.neosyn.cg.cg.Module;
import com.neosyn.core.ICodeGenerator;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;
import com.neosyn.neosynide.internal.generators.HdlText;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.xtext.generator.IGenerator;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Readability of the generated Verilog (and VHDL); fixture {@code tests/golden/GoldenReadability.cg}.
 */
@InjectWith(CustomCgInjectorProvider.class)
@RunWith(XtextRunner.class)
public class VerilogReadabilityTest extends AbstractVerilogCodegenTest {

	private static final String FIXTURE = "golden/GoldenReadability.cg";

	@Inject
	@Named(VHDL)
	private ICodeGenerator vhdlGenerator;

	/** A whole value or condition prints without the parentheses around all of it. */
	@Test
	public void runsOfBlankLinesAreCutToOneAndLinesEndCleanly() throws Exception {
		assertEquals("a\n\nb\n\nc  d\n", com.neosyn.neosynide.internal.generators.SourceMap
				.collapseBlankLines("a\n\n\n\nb\n  \n\t\nc  d \t\n"));
		for (String entity : new String[] { "com.neosyn.test.golden.Batch4",
				"com.neosyn.test.golden.LoopExit" }) {
			String v = generateVerilog(FIXTURE, entity);
			assertFalse(v, v.matches("(?s).*\n[ \t]*\n[ \t]*\n.*"));
			assertFalse(v, v.matches("(?s).*[ \t]\n.*"));
		}
	}

	@Test
	public void aPortTestedTwiceIsTestedOnce() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.AvailRead");
		assertTrue(v, v.contains("if (rx_valid) begin"));
		assertFalse(v, v.contains("rx_valid && rx_valid"));
	}

	@Test
	public void aTruncatedLeftShiftIsAConcatenationOfTheLowBits() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.ShlTrunc");
		assertTrue(v, v.contains("{sh[6 : 0], 1'b0}"));
		assertFalse(v, v.contains("sh_shl_1"));
	}

	@Test
	public void aWidenedByteShiftedIntoPlaceIsOneConcatenation() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.PackBytes");
		assertFalse(v, v.contains("_shl_8"));
		assertFalse(v, v.contains("{{"));
	}

	@Test
	public void bytesPutSideBySideAreOneConcatenation() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.PackBytes");
		assertTrue(v, v.matches("(?s).*\\{\\w+, \\w+\\}.*"));
		assertFalse(v, v.contains(" | "));
	}

	@Test
	public void aByteShiftedIntoPlaceIsAConcatenationInVhdl() throws Exception {
		String h = vhdlOf("PutHigh");
		assertTrue(h, h.contains(" & x\"00\")"));
		assertFalse(h, h.contains("shift_left"));
	}

	@Test
	public void aMaskedBitIsThatBitInVhdl() throws Exception {
		String h = vhdlOf("TopBit");
		assertTrue(h, h.contains("(7);"));
		assertFalse(h, h.contains("x\"80\""));
		assertFalse(h, h.contains("to_std_logic("));
	}

	@Test
	public void aLocalKeepsTheNameTheDesignerGaveIt() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.Magnitude");
		assertTrue(v, v.contains("reg [7 : 0] mag;"));
		assertFalse(v, v.contains("mag_"));
	}

	@Test
	public void aBundleIsMarkedAsAnIncludeFragment() throws Exception {
		String v = generateVerilog(FIXTURE, "com.neosyn.test.golden.GoldenVectors");
		assertTrue(v, v.contains("Include fragment"));
		assertTrue(v, v.contains("reg signed [31 : 0] GoldenVectors_x [0 : 3];"));
	}

	@Test
	public void anIntConstantIsAnIntegerParameter() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.Scale");
		assertTrue(v, v.contains("localparam integer K = 3;"));
		assertFalse(v, v.contains("localparam signed [31 : 0]"));
	}

	@Test
	public void twoBytesPackedAreConcatenationsInVhdl() throws Exception {
		String h = vhdlOf("PackBytes");
		assertTrue(h, h.contains(" & x\"00\")"));
		assertFalse(h, h.contains("shift_left"));
	}

	/** The VHDL of one task of the fixture. */
	private String vhdlOf(String task) throws Exception {
		Module module = getModule(FIXTURE);
		assertOk(module);
		getInjector().getInstance(IGenerator.class).doGenerate(module.eResource(), access);
		Resource ir = resourceSet.getResource(access.getURI("com/neosyn/test/golden/" + task + ".ir"), true);
		Entity top = (Entity) ir.getContents().get(0);
		vhdlGenerator.setOutputFolder(outputPath);
		vhdlGenerator.prepare(top);
		for (Entity e : DpnFactory.eINSTANCE.collectEntities(top)) {
			vhdlGenerator.transform(e);
			vhdlGenerator.print(e);
		}
		return new String(Files.readAllBytes(Paths.get(outputPath, "vhdl-gen/com/neosyn/test/golden/" + task + ".vhd")),
				StandardCharsets.UTF_8);
	}

	@Test
	public void aConditionalExpressionStaysOneExpression() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.ShiftIn");
		assertTrue(v, v.contains(" ? 8'h1 : 8'h0)"));
		assertFalse(v, v.contains("tmp_if"));
	}

	@Test
	public void aConstantIndexIsAPlainNumber() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.Window");
		assertTrue(v, v.contains("[3]"));
		assertFalse(v, v.matches("(?s).*\\[[0-9]+'h[0-9a-f]+\\].*"));
		String h = vhdlOf("Window");
		assertTrue(h, h.contains("(3)"));
		assertFalse(h, h.contains("to_integer(resize("));
		assertFalse(h, h.contains("to_integer(unsigned'("));
	}

	@Test
	public void aStateThatStaysDoesNotAssignItself() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.Countdown");
		// each state stays while it counts: the register holds, no `FSM <= <same state>;`
		assertTrue(v, v.contains("n <= n - 4'h1;\n          end else begin"));
		assertTrue(v, v.contains("n <= n + 4'h1;\n          end else begin"));
		assertEquals(v, 3, v.split("FSM <= ", -1).length - 1); // the reset and the two real transitions
		// the same in VHDL
		Module module = getModule(FIXTURE);
		assertOk(module);
		getInjector().getInstance(IGenerator.class).doGenerate(module.eResource(), access);
		Resource ir = resourceSet.getResource(access.getURI("com/neosyn/test/golden/Countdown.ir"), true);
		Entity top = (Entity) ir.getContents().get(0);
		vhdlGenerator.setOutputFolder(outputPath);
		vhdlGenerator.prepare(top);
		for (Entity e : DpnFactory.eINSTANCE.collectEntities(top)) {
			vhdlGenerator.transform(e);
			vhdlGenerator.print(e);
		}
		Path countdown = Paths.get(outputPath, "vhdl-gen/com/neosyn/test/golden/Countdown.vhd");
		String h = new String(Files.readAllBytes(countdown), StandardCharsets.UTF_8);
		assertEquals(h, 3, h.split("FSM <= s_", -1).length - 1);
		// an assignment's whole value has no parentheses around it: `n <= n - 1;`, not `n <= (n - 1);`
		assertFalse(h, h.contains("<= (n "));
		assertTrue(h, h.contains("n <= n - "));
	}

	@Test
	public void wholeExpressionHasNoOuterParentheses() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.WholeExpr");
		assertTrue(v, v.contains("if ((a != 8'h0) && (i < 4'h8)) begin"));
		assertTrue(v, v.contains("next_i = i + 4'h1;"));
		assertTrue(v, v.contains("o <= a ^ 8'h5a;"));
		assertFalse(v, v.contains("if (((a"));
		assertFalse(v, v.contains("= (i + 4'h1);"));
		// a comparison assigned keeps its parentheses: `done <= i == 8` would read badly
		assertTrue(v, v.contains("done <= (next_i == 4'h8);"));
	}

	/**
	 * A truncation that is a part-select of a variable is printed as one, with no temporary:
	 * `hi <= size[15 : 8];`, not `size_shr_8 = size >> 8; hi <= size_shr_8[7 : 0];`.
	 */
	@Test
	public void shiftThenTruncateIsAPartSelect() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.SliceTrunc");
		assertTrue(v, v.contains("hi <= size[15 : 8];"));
		assertTrue(v, v.contains("lo <= size[11 : 4];"));
		assertFalse(v, v.contains("size_shr_"));
	}

	/** An array index that is the low bits of a wider counter: `w[j[2 : 0]]`, no `j_1 = $unsigned(j);`. */
	@Test
	public void reinterpretThenTruncateIsAPartSelect() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.IndexTrunc");
		assertTrue(v, v.contains("w[j[2 : 0]]"));
		assertTrue(v, v.contains("w_waddr <= j[2 : 0];"));
		assertFalse(v, v.contains("$unsigned(j)"));
	}

	/** Constant arithmetic left by loop unrolling is folded: `local_q[2'h3]`, not `n_2_plus_1 = 3'h2 + 3'h1;`. */
	@Test
	public void unrolledIndexArithmeticIsFolded() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.ConstFold");
		assertTrue(v, v.contains("local_q[1] = q_0_1;"));
		assertTrue(v, v.contains("local_q[3] = q_0_1;"));
		assertFalse(v, v.contains("'h1 + "));
		assertFalse(v, v.contains("_plus_1"));
	}

	/**
	 * The copies leaving SSA leaves at each join merge into one temporary, named after the state
	 * variable it is the next value of: `next_level = level + 3'h1; ... level <= next_level;`, not
	 * `level_0_5 = ...; level_0_3 = level_0_5; level <= level_0_3;`. Here the next value is read
	 * again in the same cycle (`lvl <= next_level`), so it stays a temporary.
	 */
	@Test
	public void mergeCopiesIntoOneNextValue() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.NextValueRead");
		assertTrue(v, v.contains("level <= next_level;"));
		assertTrue(v, v.contains("lvl <= next_level;"));
		assertTrue(v, v.contains("next_level = level + 3'h1;"));
		assertTrue(v, v.contains("next_level = level - 3'h1;"));
		assertTrue(v, v.contains("next_level = level;"));
		assertFalse(v, v.contains("level_0_"));
		// one declaration per merged temporary
		assertEquals(v, 1, v.split("reg \\[2 : 0\\] next_level;", -1).length - 1);
	}

	/**
	 * A next value read by nothing but its store is written in the branch that computes it, and a
	 * branch that keeps the value writes nothing: `level <= level + 3'h1;`, no `next_level`, no
	 * `level <= level;`. The else left holding only the inner if flattens to `else if`.
	 */
	@Test
	public void storeInTheBranchThatChangesIt() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.NextValue");
		assertTrue(v, v.contains("level <= level + 3'h1;"));
		assertTrue(v, v.contains("level <= level - 3'h1;"));
		assertTrue(v, v.contains("full <= 1'b1;"));
		assertTrue(v, v.contains("full <= 1'b0;"));
		assertTrue(v, v.contains("end else if (level == 3'h7) begin"));
		assertFalse(v, v.contains("next_"));
		assertFalse(v, v.contains("level <= level;"));
		assertFalse(v, v.contains("full <= full;"));
	}

	/** A one-bit mask tested against zero is the bit: `next_acc[11]`, `!next_acc[3]`, no `& 12'h800`. */
	@Test
	public void bitTestIsABitSelect() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.BitTest");
		assertTrue(v, v.contains("[11]"));
		assertTrue(v, v.contains("if (!next_acc[3]) begin"));
		assertFalse(v, v.contains("12'h800"));
		assertFalse(v, v.contains("12'h8)"));
	}

	/** A local that is only a shifted copy of a port is read as part-selects of it, and goes. */
	@Test
	public void shiftedCopyIsReadAsPartSelects() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.SplitBytes");
		assertTrue(v, v.contains("b0 = din[7 : 0];"));
		assertTrue(v, v.contains("b1 = din[15 : 8];"));
		assertTrue(v, v.contains("b3 = din[31 : 24];"));
		assertFalse(v, v.contains(">> 8"));
		assertFalse(v, v.contains("reg [31 : 0] d"));
	}

	/** An if / else-if chain comparing one variable to distinct constants is a case, else = default. */
	@Test
	public void constantChainIsACase() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.OpDecode");
		assertTrue(v, v.contains("case (op)") || v.contains("case (o)"));
		assertTrue(v, v.contains("2'h0: begin"));
		assertTrue(v, v.contains("2'h2: begin"));
		assertTrue(v, v.contains("default: begin"));
		assertFalse(v, v.contains("== 2'h1"));

		String n = codeOf(FIXTURE, "com.neosyn.test.golden.NoElseDecode");
		assertTrue(n, n.contains("3'h5: begin"));
		assertTrue(n, n.contains("default: ;"));
	}

	/**
	 * A function result read once, later in the same statement list, is printed as the call where
	 * it is read: `o = xtime(xtime(v)) ^ v;`, no `xtime_ret_1 = xtime(v);` and no declaration.
	 */
	@Test
	public void singleUseCallIsInlined() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.CallInline");
		assertTrue(v, v.contains("o = xtime(xtime(v)) ^ v;"));
		assertFalse(v, v.contains("_ret_"));
	}

	/**
	 * Two actions whose guards read state only, the second the exact negation of the first: the
	 * second prints as `else`, not `else if (!(n != 8'h0))`.
	 */
	@Test
	public void negatedSecondGuardIsElse() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.LoopExit");
		assertTrue(v, v.contains("if (n != 8'h0) begin"));
		assertTrue(v, v.contains("end else begin"));
		assertFalse(v, v.contains("!(n != 8'h0)"));
	}

	/**
	 * A conversion's own parentheses group its operand: Verilog `$unsigned(a + b)`, VHDL
	 * `to_std_logic(next_i = x"8")`, `std_logic_vector(unsigned(a) xor x"5a")` -- not `((...))`.
	 */
	@Test
	public void conversionArgumentHasNoExtraParentheses() throws Exception {
		Module module = getModule(FIXTURE);
		assertOk(module);
		getInjector().getInstance(IGenerator.class).doGenerate(module.eResource(), access);
		Resource ir = resourceSet.getResource(access.getURI("com/neosyn/test/golden/WholeExpr.ir"), true);
		Entity top = (Entity) ir.getContents().get(0);
		vhdlGenerator.setOutputFolder(outputPath);
		vhdlGenerator.prepare(top);
		for (Entity e : DpnFactory.eINSTANCE.collectEntities(top)) {
			vhdlGenerator.transform(e);
			vhdlGenerator.print(e);
		}
		Path wholeExpr = Paths.get(outputPath, "vhdl-gen/com/neosyn/test/golden/WholeExpr.vhd");
		String h = new String(Files.readAllBytes(wholeExpr), StandardCharsets.UTF_8);
		assertTrue(h, h.contains("done <= to_std_logic(next_i = x\"8\");"));
		assertTrue(h, h.contains("o <= std_logic_vector(unsigned(a) xor x\"5a\");"));
		assertFalse(h, h.contains("to_std_logic(("));
		assertFalse(h, h.contains("std_logic_vector(("));
	}

	/** A cast of what is already unsigned, and a sign extension of a register assigned whole, print as the value. */
	@Test
	public void redundantCastsAreDropped() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.Batch4");
		assertTrue(v, v.contains("o = mem[i];"));
		assertFalse(v, v.contains("$unsigned("));
		// `t` is a signed 16-bit register assigned from a signed 8-bit one: Verilog sign-extends the plain name
		assertTrue(v, v.contains("t = sv;"));
		assertFalse(v, v.contains("t = $signed({{8{sv[7]}}, sv});"));
	}

	/** The negation of a comparison of two integers is the opposite comparison. */
	@Test
	public void negatedComparisonIsTheOppositeOne() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.Batch4");
		assertTrue(v, v.contains("same = (m == 4'h5);"));
		assertFalse(v, v.contains("!(m"));
		assertTrue(v, v.contains("atLeast = (i >= acc);"));
	}

	/** A negated equality against arithmetic stays negated; Vivado maps `a != (b - 1)` worse (-27 % Fmax). */
	@Test
	public void negatedEqualityAgainstArithmeticStaysNegated() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.Batch4");
		assertTrue(v, v.contains("notLast = !({1'b0, i} == ({1'b0, acc} - 9'h1));"));
		assertFalse(v, v.contains("i != (acc"));
	}

	/** A store overwritten by the next one, and a zero default overwritten before any read, are not printed. */
	@Test
	public void deadStoresAreNotPrinted() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.Batch4");
		assertEquals(v, 1, v.split("c = 3'h0;", -1).length - 1);
		assertFalse(v, v.contains("i = 0;"));
		assertFalse(v, v.contains("mem_0_1 = 0;"));
		// a local read before it is written keeps its default; `acc` is read by `acc + i` after `acc = 8'h0`
		assertTrue(v, v.contains("acc = 8'h0;"));
	}

	/**
	 * A nested write of the hoisted default stays for a local the chain also gives a computed value
	 * ({@code off = x & 0xff}): dropping Core8088's {@code boff = 16'h0;} writes cost 157.5 -> 147.1 MHz
	 * in Vivado. A local given only literals ({@code fl}) keeps its default once, before the chain.
	 */
	@Test
	public void nestedDefaultStaysForDatapathLocal() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.HoistKeep");
		assertEquals(v, 2, v.split("off = 16'h0;", -1).length - 1);
		assertEquals(v, 1, v.split("fl = 1'b0;", -1).length - 1);
	}

	/** A register copy given in most branches is written once before the chain, though a branch calls a function. */
	@Test
	public void registerCopyMovesBeforeChainWithCall() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.HoistCopyCall");
		assertEquals(v, 1, v.split("nip = ip;", -1).length - 1);
	}

	/** A register set to the same literal in most branches of a chain is written once, before it. */
	@Test
	public void registerDefaultIsWrittenOnceBeforeChain() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.HoistRegDefault");
		assertEquals(v, 2, v.split("busy <= 1'b0;", -1).length - 1); // the reset, and the default
		assertEquals(v, 1, v.split("busy <= 1'b1;", -1).length - 1);
	}

	/** A copy of the register an if-chain branches on stays in its branches when the chain calls a function. */
	@Test
	public void stateRegisterCopyStaysInBranchesWithCall() throws Exception {
		String v = codeOf(FIXTURE, "com.neosyn.test.golden.HoistStateCall");
		assertEquals(v, 3, v.split("nip = ip;", -1).length - 1);
	}

	/** No compiler-internal text (ids, class names, tool names) in the output; held output is said in plain words. */
	@Test
	public void noCompilerInternalsInComments() throws Exception {
		String v = generateVerilog(FIXTURE, "com.neosyn.test.golden.HeldOut");
		assertTrue(v, v.contains("  // State variables"));
		assertFalse(v, v.contains("StreamLinkMarker"));
		assertFalse(v, v.contains("TRAPS"));
		assertFalse(v, v.contains("Yosys"));
		assertFalse(v, v.contains("scheduler functions"));
	}

	/** A section header is one `//` line, not a three-line javadoc block (the file header keeps its block). */
	@Test
	public void sectionHeadersAreOneLineComments() throws Exception {
		String v = generateVerilog(FIXTURE, "com.neosyn.test.golden.HeldOut");
		assertTrue(v, v.contains("  // State variables\n"));
		assertTrue(v, v.contains("  // Synchronous process\n"));
		assertFalse(v, v.contains(" * State variables"));
		assertFalse(v, v.contains(" * Synchronous process"));
	}

	/** Traceability: the guard names its source line, the user's comments are kept, the header names the source. */
	@Test
	public void sourceLinesAndCommentsAreKept() throws Exception {
		String v = generateVerilog(FIXTURE, "com.neosyn.test.golden.Ticks");
		assertTrue(v, v.contains("if (tick_valid && tick) begin // line 266"));
		assertFalse(v, v.contains("begin // line 267"));
		assertTrue(v, v.contains("// a tick"));
		assertTrue(v, v.contains(" * Counts the ticks it sees."));
		assertFalse(v, v.contains("** Counts"));
		assertTrue(v, v.contains(" * Source     : GoldenReadability.cg"));
	}

	/** A one-bit port or register has one space after its keyword, not the two a missing range left. */
	@Test
	public void oneBitDeclarationsHaveOneSpace() throws Exception {
		String v = generateVerilog(FIXTURE, "com.neosyn.test.golden.Ticks");
		assertTrue(v, v.contains("  input tick,"));
		assertTrue(v, v.contains("  input tick_valid,"));
		assertFalse(v, v.contains("input  "));
		assertFalse(v, v.contains("reg  "));
	}

	/** Only a pair around the WHOLE text goes; anything else is returned as it is. */
	@Test
	public void bareRemovesOnlyAnEnclosingPair() {
		assertEquals("a + b", HdlText.bare("(a + b)").toString());
		assertEquals("(a) && (b)", HdlText.bare("(a) && (b)").toString());
		assertEquals("(a + b) * c", HdlText.bare("((a + b) * c)").toString());
		assertEquals("(a + b)[3 : 0]", HdlText.bare("(a + b)[3 : 0]").toString());
		assertEquals("x", HdlText.bare("x").toString());
		assertEquals("$signed(x)", HdlText.bare("$signed(x)").toString());
		assertEquals("\"(\"", HdlText.bare("(\"(\")").toString());
		assertEquals("(x\"01\" = a) and (b)", HdlText.bare("(x\"01\" = a) and (b)").toString());
		assertEquals("a = x\"0)\"", HdlText.bare("(a = x\"0)\")").toString());
		assertEquals("(\"", HdlText.bare("(\"").toString());
		assertEquals("('\"') & ('\"')", HdlText.bare("('\"') & ('\"')").toString());
		assertEquals("(a", HdlText.bare("(a").toString());
		assertEquals("()", HdlText.bare("(())").toString());
	}

}
