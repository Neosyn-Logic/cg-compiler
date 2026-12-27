/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;
import static com.neosyn.cg.tests.LspTestSupport.findWorkspaceRoot;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Assume;
import org.junit.Test;

/**
 * Ways a back end changed a value's meaning: mostly the HDL back ends when they inlined it (the
 * simulator right, Verilog and VHDL wrong the same way), twice the fast simulator (the T344 and T345
 * fixtures). Each fixture is a test-vector task: the simulator, iverilog and GHDL must all pass every vector.
 * <ul>
 * <li>TRAPS T331 (tools/qa/repro/T331/NegNarrow.cg): a value narrower than its variable (a u2
 * ternary or port in a u16), or of the other signedness, inlined in the variable's place under a
 * `-`: {@code u16 d = w ? 2 : 1; d = (u16) (0 - d);} gave 6 instead of 65534.</li>
 * <li>TRAPS T333 (tools/qa/repro/T333/StaleRead.cg): a const function reading a state variable
 * the pass had assigned before the call read the register (the start-of-clock value):
 * {@code x = a.read(); r.write(getx());} gave 0 on the first vector. The same with a
 * {@code return} inside a {@code while}, or a {@code for} bounded by a variable
 * (tools/qa/repro/T333/LoopReturn.cg): the inliner had left such a callee as a call.</li>
 * <li>TRAPS T207, the loop remainder (tools/qa/repro/T207/LoopReturn.cg): a {@code return} inside
 * a loop that stays a loop. Verilog-2001 has no {@code return}; it was printed as an assignment to the
 * function's name and the function's last return won: {@code while (i < 4) { if (i == 3) { return v + i; }
 * i++; } return 0;} gave 0 in Verilog (the simulator and VHDL were right).</li>
 * <li>TRAPS T335 (tools/qa/repro/T335/PolledCast.cg): a cast of a value that folded to the
 * constant 0 on one path printed as {@code resize("000", 3)} in VHDL, which GHDL cannot type (a
 * build failure, not a value).</li>
 * <li>TRAPS T337 (tools/qa/repro/T337/FoldedCast.cg): on that same kind of path, a cast that
 * folded to a literal lost the narrowing below it, {@code (u16) ((u8) 0x1FF5)} gave 0x1FF5 in
 * Verilog AND VHDL instead of 0xF5.</li>
 * <li>TRAPS T343 (tools/qa/repro/T343/MaskNot.cg): a `~` of a literal kept the literal's own
 * width next to a wider operand, so {@code u8 x; (x & ~030) == 0006} compared 5 bits and matched
 * 0xFE, and {@code x + ~030} added 0x1E7. The C rule applies: ~030 next to a u8 is 0xE7.
 * Not an HDL divergence (all three were wrong the same way); the vectors are C's values.
 * Follow-ups: a `~` of an expression of literals takes the wider width too
 * (T343/NotLitExpr.cg, {@code ~(0x10 | 0x08)}), and so does a negative literal under a bitwise
 * operator or a compare (T343/NegMask.cg: {@code (x & -2) == 6} compared 2 bits, {@code x < -2}
 * compared x as an i8); a `~` of a narrower variable keeps its type and is warned
 * (T343/NotNarrow.cg).</li>
 * <li>TRAPS T344 (tools/qa/repro/T344/SubWrap.cg, bytecode sim bug #24), the other direction: the
 * HDL was right and Fast Sim was not. {@code u8 x, y; r.write(x - y)} into a u9 held -225 on the
 * JVM where Verilog and VHDL hold 0x11F; the check printed both masked ("287 = 287") and failed.
 * Fast Sim now wraps a sum or difference to its type, as the HDL does.</li>
 * <li>TRAPS T345 (tools/qa/repro/T345/SignedNot.cg): a signed operand {@code &}, {@code |} or
 * {@code ^} the {@code ~} of a narrower unsigned value, {@code (i8) x & ~(u5) 030}. iverilog was
 * right (x &amp; -25). Fast Sim held the signed {@code ~} as its unsigned bits (0xE7 = 231) and
 * failed printing equal values ("-26 = -26"); the VHDL qualified the literal under {@code ~} as
 * unsigned next to a signed operand and did not compile.</li>
 * <li>TRAPS T332 (tools/qa/repro/T332/VoidCalls.cg, VoidCallsMore.cg): a call to a void function
 * that assigns state, inside an `if` of loop(), developed the `if` into one action per branch
 * (7 actions for a 7-way chain; 769 for the 8088 core). The values were right; the size was not.
 * Now the call is inlined where the `if` is translated whole, like the same assignments written
 * by hand: one action. The value legs pass on the old jar too (they guard the inlining); the
 * action count is the leg that fails there.</li>
 * <li>TRAPS T346 (tools/qa/repro/T346): a function called twice in one pass ran only its first
 * call, in all three back ends. The scheduler adds the callee's statements to the transition's
 * body once per call and the body was a unique EMF list, which dropped the second occurrence
 * ({@code set(v); q.write(x); set(7); p.write(x);} wrote v to both). Fixtures: a call with an
 * argument, a call with none, a write to a state array element, and the calls inside an if.</li>
 * </ul>
 * Each HDL leg is skipped when its simulator is not installed.
 */
public class InlinedMeaningTests {

	private static final String NEGATIVE_NARROWING = "T331/NegNarrow";
	private static final String STALE_READ = "T333/StaleRead";
	private static final String LOOP_RETURN_IN_CONST = "T333/LoopReturn";
	private static final String LOOP_REMAINDER_RETURN = "T207/LoopReturn";
	private static final String POLLED_CAST = "T335/PolledCast";
	private static final String FOLDED_CAST = "T337/FoldedCast";
	private static final String MASK_NOT = "T343/MaskNot";
	private static final String NOT_LITERAL_EXPRESSION = "T343/NotLitExpr";
	private static final String NEGATIVE_MASK = "T343/NegMask";
	private static final String SLICE_ASSIGN = "T350/SliceAssign";
	private static final String NOT_NARROWER = "T343/NotNarrow";
	private static final String SUB_WRAP = "T344/SubWrap";
	private static final String SIGNED_NOT = "T345/SignedNot";
	private static final String VOID_CALLS = "T332/VoidCalls";
	private static final String VOID_CALLS_MORE = "T332/VoidCallsMore";
	private static final String[] CALLED_TWICE = { "T346/Twice", "T346/NoParam", "T346/ArrElem", "T346/InIf" };

	/** `w[7:4] = v` changes only bits 7..4 (it overwrote the whole variable). */
	@Test
	public void bitRangeAssignmentChangesOnlyItsBits_simulator() throws Exception {
		simulator(SLICE_ASSIGN, 24);
	}

	@Test
	public void bitRangeAssignmentChangesOnlyItsBits_verilog() throws Exception {
		verilog(SLICE_ASSIGN);
	}

	@Test
	public void bitRangeAssignmentChangesOnlyItsBits_vhdl() throws Exception {
		vhdl(SLICE_ASSIGN);
	}

	@Test
	public void narrowValueUnderMinusKeepsItsVariablesWidth_simulator() throws Exception {
		simulator(NEGATIVE_NARROWING, 20);
	}

	@Test
	public void narrowValueUnderMinusKeepsItsVariablesWidth_verilog() throws Exception {
		verilog(NEGATIVE_NARROWING);
	}

	@Test
	public void narrowValueUnderMinusKeepsItsVariablesWidth_vhdl() throws Exception {
		vhdl(NEGATIVE_NARROWING);
	}

	@Test
	public void constFunctionSeesStateAssignedEarlierInThePass_simulator() throws Exception {
		simulator(STALE_READ, 18);
	}

	@Test
	public void constFunctionSeesStateAssignedEarlierInThePass_verilog() throws Exception {
		verilog(STALE_READ);
	}

	@Test
	public void constFunctionSeesStateAssignedEarlierInThePass_vhdl() throws Exception {
		vhdl(STALE_READ);
	}

	@Test
	public void constFunctionWithAReturnInALoopSeesStateAssignedEarlierInThePass_simulator() throws Exception {
		simulator(LOOP_RETURN_IN_CONST, 28);
	}

	@Test
	public void constFunctionWithAReturnInALoopSeesStateAssignedEarlierInThePass_verilog() throws Exception {
		verilog(LOOP_RETURN_IN_CONST);
	}

	@Test
	public void constFunctionWithAReturnInALoopSeesStateAssignedEarlierInThePass_vhdl() throws Exception {
		vhdl(LOOP_RETURN_IN_CONST);
	}

	@Test
	public void returnInsideALoopLeavesTheFunction_simulator() throws Exception {
		simulator(LOOP_REMAINDER_RETURN, 20);
	}

	@Test
	public void returnInsideALoopLeavesTheFunction_verilog() throws Exception {
		verilog(LOOP_REMAINDER_RETURN);
	}

	@Test
	public void returnInsideALoopLeavesTheFunction_vhdl() throws Exception {
		vhdl(LOOP_REMAINDER_RETURN);
	}

	@Test
	public void castOfAFoldedConstantIsTypedInVhdl_simulator() throws Exception {
		simulator(POLLED_CAST, 4);
	}

	@Test
	public void castOfAFoldedConstantIsTypedInVhdl_verilog() throws Exception {
		verilog(POLLED_CAST);
	}

	@Test
	public void castOfAFoldedConstantIsTypedInVhdl_vhdl() throws Exception {
		vhdl(POLLED_CAST);
	}

	@Test
	public void castOfAFoldedConstantKeepsItsNarrowing_simulator() throws Exception {
		simulator(FOLDED_CAST, 25);
	}

	@Test
	public void castOfAFoldedConstantKeepsItsNarrowing_verilog() throws Exception {
		verilog(FOLDED_CAST);
	}

	@Test
	public void castOfAFoldedConstantKeepsItsNarrowing_vhdl() throws Exception {
		vhdl(FOLDED_CAST);
	}

	@Test
	public void notOfALiteralTakesTheWiderOperandsWidth_simulator() throws Exception {
		simulator(MASK_NOT, 36);
	}

	@Test
	public void notOfALiteralTakesTheWiderOperandsWidth_verilog() throws Exception {
		verilog(MASK_NOT);
	}

	@Test
	public void notOfALiteralTakesTheWiderOperandsWidth_vhdl() throws Exception {
		vhdl(MASK_NOT);
	}

	@Test
	public void notOfALiteralExpressionTakesTheWiderOperandsWidth_simulator() throws Exception {
		simulator(NOT_LITERAL_EXPRESSION, 64);
	}

	@Test
	public void notOfALiteralExpressionTakesTheWiderOperandsWidth_verilog() throws Exception {
		verilog(NOT_LITERAL_EXPRESSION);
	}

	@Test
	public void notOfALiteralExpressionTakesTheWiderOperandsWidth_vhdl() throws Exception {
		vhdl(NOT_LITERAL_EXPRESSION);
	}

	@Test
	public void negativeLiteralUnderABitwiseOpOrCompareTakesTheWiderOperandsWidth_simulator() throws Exception {
		simulator(NEGATIVE_MASK, 72);
	}

	@Test
	public void negativeLiteralUnderABitwiseOpOrCompareTakesTheWiderOperandsWidth_verilog() throws Exception {
		verilog(NEGATIVE_MASK);
	}

	@Test
	public void negativeLiteralUnderABitwiseOpOrCompareTakesTheWiderOperandsWidth_vhdl() throws Exception {
		vhdl(NEGATIVE_MASK);
	}

	@Test
	public void notOfANarrowerVariableIsWarned() throws Exception {
		Path project = setUp(NOT_NARROWER);
		try {
			String gen = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", project.resolve("out").toString()), project);
			assertTrue("generate still builds (a warning)\n" + gen, gen.contains("Success!"));
			List<String> warnings = new ArrayList<>();
			for (String line : gen.split("\n")) {
				if (line.contains("cast first: `~(")) {
					warnings.add(line.substring(line.indexOf("warning: ")).trim());
				}
			}
			assertEquals("TRAPS T343: one warning per `~` of a narrower variable or constant under & + - *,"
					+ " none for |, a compare, a cast, a literal or a narrower other operand\n" + gen, List.of(
					"warning: NotNarrow.cg:16: `~y` is computed at the width of `y` (u5), not of the other operand"
							+ " (u8) as in C: this `&` is typed u5, so a compare or a store can drop its high bits."
							+ " To flip all 8 bits, cast first: `~(u8) y`",
					"warning: NotNarrow.cg:17: `~y` does not take the width of the other operand (u8) as in C: in"
							+ " this `+` its bits are flipped up to the result's width (u9). To flip only 8 bits, cast"
							+ " first: `~(u8) y`",
					"warning: NotNarrow.cg:18: `~M` is computed at the width of `M` (u5), not of the other operand"
							+ " (u8) as in C: this `&` is typed u5, so a compare or a store can drop its high bits."
							+ " To flip all 8 bits, cast first: `~(u8) M`"),
					warnings);
		} finally {
			deleteRecursive(project);
		}
	}

	@Test
	public void differenceWrapsToItsTypeInFastSim_simulator() throws Exception {
		simulator(SUB_WRAP, 55);
	}

	@Test
	public void differenceWrapsToItsTypeInFastSim_verilog() throws Exception {
		verilog(SUB_WRAP);
	}

	@Test
	public void differenceWrapsToItsTypeInFastSim_vhdl() throws Exception {
		vhdl(SUB_WRAP);
	}

	@Test
	public void signedOperandBitwiseNotOfNarrowerValue_simulator() throws Exception {
		simulator(SIGNED_NOT, 88);
	}

	@Test
	public void signedOperandBitwiseNotOfNarrowerValue_verilog() throws Exception {
		verilog(SIGNED_NOT);
	}

	@Test
	public void signedOperandBitwiseNotOfNarrowerValue_vhdl() throws Exception {
		vhdl(SIGNED_NOT);
	}

	@Test
	public void voidCallInAnIfIsInlined_simulator() throws Exception {
		simulator(VOID_CALLS, 6);
		simulator(VOID_CALLS_MORE, 24);
	}

	@Test
	public void voidCallInAnIfIsInlined_verilog() throws Exception {
		verilog(VOID_CALLS);
		verilog(VOID_CALLS_MORE);
	}

	@Test
	public void voidCallInAnIfIsInlined_vhdl() throws Exception {
		vhdl(VOID_CALLS);
		vhdl(VOID_CALLS_MORE);
	}

	/** TRAPS T332: the chain of `if`s with calls is ONE action, not one per branch. */
	@Test
	public void voidCallInAnIfIsOneAction() throws Exception {
		for (String fixture : List.of(VOID_CALLS, VOID_CALLS_MORE)) {
			Path project = setUp(fixture);
			try {
				Path out = project.resolve("out");
				String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
						"--target", "verilog", "--output", out.toString()), project);
				Path dut = find(out, entity(fixture) + ".v", log);
				List<String> lines = Files.readAllLines(dut, StandardCharsets.UTF_8);
				int actions = 0;
				boolean sync = false;
				for (String line : lines) {
					sync |= line.contains("Synchronous process");
					if (sync && line.matches("      (end else )?(if .*|begin.*)// line \\d+")) {
						actions++;
					}
				}
				assertEquals(trap(fixture) + ": one action for the whole `if` chain, as with the calls written inline\n"
						+ String.join("\n", lines), 1, actions);
				assertFalse(trap(fixture) + ": no isSchedulable function (one per developed action)",
						String.join("\n", lines).contains("function isSchedulable"));
			} finally {
				deleteRecursive(project);
			}
		}
	}

	@Test
	public void aFunctionCalledTwiceRunsBothCalls_simulator() throws Exception {
		simulator(CALLED_TWICE[0], 4);
	}

	@Test
	public void aFunctionCalledTwiceRunsBothCalls_verilog() throws Exception {
		verilog(CALLED_TWICE[0]);
	}

	@Test
	public void aFunctionCalledTwiceRunsBothCalls_vhdl() throws Exception {
		vhdl(CALLED_TWICE[0]);
	}

	@Test
	public void aParameterlessFunctionCalledTwiceRunsBothCalls_simulator() throws Exception {
		simulator(CALLED_TWICE[1], 4);
	}

	@Test
	public void aParameterlessFunctionCalledTwiceRunsBothCalls_verilog() throws Exception {
		verilog(CALLED_TWICE[1]);
	}

	@Test
	public void aParameterlessFunctionCalledTwiceRunsBothCalls_vhdl() throws Exception {
		vhdl(CALLED_TWICE[1]);
	}

	@Test
	public void aFunctionWritingAnArrayElementCalledTwiceRunsBothCalls_simulator() throws Exception {
		simulator(CALLED_TWICE[2], 4);
	}

	@Test
	public void aFunctionWritingAnArrayElementCalledTwiceRunsBothCalls_verilog() throws Exception {
		verilog(CALLED_TWICE[2]);
	}

	@Test
	public void aFunctionWritingAnArrayElementCalledTwiceRunsBothCalls_vhdl() throws Exception {
		vhdl(CALLED_TWICE[2]);
	}

	@Test
	public void aFunctionCalledTwiceInAnIfRunsBothCalls_simulator() throws Exception {
		simulator(CALLED_TWICE[3], 4);
	}

	@Test
	public void aFunctionCalledTwiceInAnIfRunsBothCalls_verilog() throws Exception {
		verilog(CALLED_TWICE[3]);
	}

	@Test
	public void aFunctionCalledTwiceInAnIfRunsBothCalls_vhdl() throws Exception {
		vhdl(CALLED_TWICE[3]);
	}

	/** Runs the fixture on Fast Sim, expects {@code checks} passing checks and returns what it wrote. */
	static String simulator(String fixture, int checks) throws Exception {
		String sim = simulate(fixture);
		assertFalse(trap(fixture) + ": the simulator disagreed with the expected vectors\n" + sim,
				sim.contains("Assertion failed") || sim.contains("mismatch"));
		// a run that checked nothing must not pass
		assertTrue("the simulator must check every vector\n" + sim, sim.contains("Checks executed: " + checks));
		return sim;
	}

	/** What Fast Sim writes for the fixture, passing or not. */
	static String simulate(String fixture) throws Exception {
		Path project = setUp(fixture);
		try {
			return run(List.of("java", "-jar", requireLspJar().toString(), "simulate",
					source(project, fixture).toString()), project);
		} finally {
			deleteRecursive(project);
		}
	}

	/** Runs the fixture's Verilog testbench, expects every vector to pass and returns what it wrote. */
	static String verilog(String fixture) throws Exception {
		String sim = runVerilog(fixture);
		check(fixture, "Verilog", sim);
		return sim;
	}

	/** What iverilog's run of the fixture's testbench writes, passing or not. */
	static String runVerilog(String fixture) throws Exception {
		Path project = setUp(fixture);
		String entity = entity(fixture);
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "verilog", "--output", out.toString()), project);
			Assume.assumeTrue("iverilog not installed", onPath("iverilog") && onPath("vvp"));
			Path dut = find(out, entity + ".v", log);
			Path tb = find(out, entity + ".tb.v", log);
			String built = run(List.of("iverilog", "-g2012", "-I", dut.getParent().toString(), "-y",
					dut.getParent().toString(), "-o", "m.vvp",
					tb.toString(), dut.toString()), out);
			assertTrue("iverilog failed\n" + built, lastExit == 0);
			return run(List.of("vvp", "-n", "m.vvp"), out);
		} finally {
			deleteRecursive(project);
		}
	}

	/** The same as {@link #verilog} with GHDL. */
	static String vhdl(String fixture) throws Exception {
		String sim = runVhdl(fixture);
		check(fixture, "VHDL", sim);
		return sim;
	}

	/** The same as {@link #runVerilog} with GHDL. */
	static String runVhdl(String fixture) throws Exception {
		Path project = setUp(fixture);
		String entity = entity(fixture);
		try {
			Path out = project.resolve("out");
			String log = run(List.of("java", "-jar", requireLspJar().toString(), "generate", project.toString(),
					"--target", "vhdl", "--output", out.toString()), project);
			Assume.assumeTrue("ghdl not installed", onPath("ghdl"));
			find(out, entity + ".tb.vhd", log);
			List<String> files;
			try (Stream<Path> walk = Files.walk(out)) {
				files = walk.map(Path::toString).filter(p -> p.endsWith(".vhd")).sorted().collect(Collectors.toList());
			}
			Files.createDirectories(out.resolve("w"));
			List<String> imp = new ArrayList<>(List.of("ghdl", "-i", "--std=08", "--workdir=w"));
			imp.addAll(files);
			String i = run(imp, out);
			String m = run(List.of("ghdl", "-m", "--std=08", "--workdir=w", entity + "_tb"), out);
			assertTrue("ghdl build failed\n" + i + m, lastExit == 0);
			return run(List.of("ghdl", "-r", "--std=08", "--workdir=w", entity + "_tb", "--stop-time=100us"), out);
		} finally {
			deleteRecursive(project);
		}
	}

	private static void check(String fixture, String backend, String sim) {
		assertFalse(trap(fixture) + ": " + backend + " disagreed with the simulator\n" + sim,
				sim.contains("Assertion failed") || sim.contains("assertion failure"));
		// the testbench's own end marker is what says every vector was checked
		assertTrue("the " + backend + " testbench must check all its vectors\n" + sim,
				sim.contains("[check]") && sim.contains("all_checked asserted"));
	}

	private static String trap(String fixture) {
		return "TRAPS " + fixture.substring(0, fixture.indexOf('/'));
	}

	private static String entity(String fixture) {
		return fixture.substring(fixture.indexOf('/') + 1);
	}

	private static String pkg(String fixture) {
		return trap(fixture).substring("TRAPS ".length()).toLowerCase(Locale.ROOT);
	}

	private static Path source(Path project, String fixture) {
		return project.resolve("src/" + pkg(fixture) + "/" + entity(fixture) + ".cg");
	}

	private static Path setUp(String fixture) throws IOException {
		requireLspJar();
		Path file = findWorkspaceRoot().resolve("tools/qa/repro/" + fixture + ".cg");
		Assume.assumeTrue("fixture missing: " + file, Files.isRegularFile(file));
		Path project = Files.createTempDirectory(pkg(fixture) + "-");
		Files.createDirectories(project.resolve("src/" + pkg(fixture)));
		writeUtf8(project.resolve(".project"), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription><name>"
				+ pkg(fixture) + "</name></projectDescription>\n");
		Files.copy(file, source(project, fixture));
		return project;
	}

	private static Path find(Path dir, String name, String log) throws IOException {
		try (Stream<Path> walk = Files.walk(dir)) {
			return walk.filter(p -> p.getFileName().toString().equals(name)).findFirst()
					.orElseThrow(() -> new AssertionError(name + " not generated\n" + log));
		}
	}

	private static boolean onPath(String tool) {
		for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
			if (Files.isExecutable(Paths.get(dir, tool))) {
				return true;
			}
		}
		return false;
	}

	private static int lastExit;

	private static String run(List<String> command, Path cwd) throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.directory(cwd.toFile());
		pb.redirectErrorStream(true);
		// a failed assert calls $stop, which drops vvp to a prompt that reads stdin
		pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
		// to a file: a fixture that prints more than a pipe holds would block until the time limit
		Path output = Files.createTempFile("inlined-", ".log");
		try {
			pb.redirectOutput(output.toFile());
			Process p = pb.start();
			if (!p.waitFor(120, TimeUnit.SECONDS)) {
				p.destroyForcibly();
				fail("timed out: " + command);
			}
			lastExit = p.exitValue();
			return Files.readString(output, StandardCharsets.UTF_8);
		} finally {
			Files.delete(output);
		}
	}
}
