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
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/**
 * {@code c.write(1); u8 v = r.read();} where {@code c} goes to an instance and
 * {@code r} comes back from the same instance was fused into ONE action whose guard waits for the
 * reply before the request is sent. {@code generate} said "Success!" and {@code simulate} printed
 * nothing until a 10-million-cycle timeout. It is now refused, naming both ports and the fix; the
 * same design with {@code fence;} between them still generates.
 *
 * <p>Skipped when the LSP jar isn't built.
 */
public class RequestReplyDeadlockTests {

	private static String design(String between) {
		return design(between, false);
	}

	/** {@code relay}: the request reaches {@code dut} through one more task (seq.c -> relay -> dut). */
	private static String design(String between, boolean relay) {
		return "package com.neosyn.test.reqrep;\n"
				+ "network R_HandshakeLoop {\n"
				+ "    properties { test: { terminate: \"seq.finished\" } }\n"
				+ (relay
						? "    relay = new task {\n"
								+ "        in stream u8 a;  out stream u8 b;\n"
								+ "        void loop() { b.write(a.read()); }\n"
								+ "    };\n"
						: "")
				+ "    dut = new task {\n"
				+ "        in stream u8 c;  out push u8 r;\n"
				+ "        void loop() { r.write((u8) (c.read() + 1)); }\n"
				+ "    };\n"
				+ "    seq = new task {\n"
				+ "        out stream u8 c;  in push u8 r;\n"
				+ "        bool finished = false;\n"
				+ "        void setup() {\n"
				+ "            c.write(1);\n"
				+ between
				+ "            u8 v = r.read();\n"
				+ "            print(\"v=\", v, \"\\n\");\n"
				+ "            finished = true;\n"
				+ "        }\n"
				+ "    };\n"
				+ (relay ? "    relay.reads(seq.c);\n    dut.reads(relay.b);\n" : "    dut.reads(seq.c);\n")
				+ "    seq.reads(dut.r);\n"
				+ "}\n";
	}

	private static String generate(String source) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("request-reply-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/reqrep");
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "request-reply");
			writeUtf8(pkgDir.resolve("R_HandshakeLoop.cg"), source);
			return runLspGenerate(lspJar, projectDir, projectDir.resolve("out"), "verilog");
		} finally {
			deleteRecursive(projectDir);
		}
	}

	private static String generate(String name, String source, String extraName, String extra) throws Exception {
		Path lspJar = requireLspJar();
		Path projectDir = Files.createTempDirectory("request-reply-");
		try {
			Path pkgDir = projectDir.resolve("src/com/neosyn/test/reqrep");
			Files.createDirectories(pkgDir);
			writeProject(projectDir, "request-reply");
			writeUtf8(pkgDir.resolve(name + ".cg"), source);
			if (extra != null) {
				writeUtf8(pkgDir.resolve(extraName + ".cg"), extra);
			}
			return runLspGenerate(lspJar, projectDir, projectDir.resolve("out"), "verilog");
		} finally {
			deleteRecursive(projectDir);
		}
	}

	@Test
	public void requestAndReplyInOneCycle_isRefused() throws Exception {
		String log = generate(design(""));
		assertTrue("TRAPS T31: the deadlock must be named, with its line and the fix\n" + log,
				log.contains("R_HandshakeLoop.cg:13:") && log.contains("never completes")
						&& log.contains("fence;"));
		// The refusal stays, and it says WHERE the fix goes -- `c.write(1);` is line 12
		assertTrue("TRAPS T31: the error must point at the line of the write to put `fence;` after\n" + log,
				log.contains("Fix: add `fence;` on a new line right after `c.write(...)` (line 12)"));
		assertFalse("TRAPS T31: generate must not report success\n" + log, log.contains("Success!"));
	}

	@Test
	public void withAFence_itStillGenerates() throws Exception {
		String log = generate(design("            fence;\n"));
		assertFalse("a fenced request/reply is correct and must not be flagged\n" + log,
				log.contains("never completes"));
		assertTrue(log, log.contains("Success!"));
	}

	@Test
	public void requestThroughARelay_isRefused() throws Exception {
		String log = generate(design("", true));
		assertTrue("TRAPS T31: the reply comes back from dut through relay -- still a deadlock, and it hung"
				+ " silently on both backends before the walk followed the chain\n" + log,
				log.contains("R_HandshakeLoop.cg:17:") && log.contains("never completes")
						&& log.contains("through `relay`") && log.contains("fence;"));
		assertFalse("TRAPS T31: generate must not report success\n" + log, log.contains("Success!"));
	}

	@Test
	public void throughARelayWithAFence_itStillGenerates() throws Exception {
		String log = generate(design("            fence;\n", true));
		assertFalse("a fenced request/reply through a relay is correct and must not be flagged\n" + log,
				log.contains("never completes"));
		assertTrue(log, log.contains("Success!"));
	}

	/**
	 * The shapes the strict walk did not follow. {@code peer} holds the
	 * instances (and connections) between {@code seq.c} and {@code seq.r}.
	 */
	private static String shape(String name, String replyKind, String between, String peer) {
		return "package com.neosyn.test.reqrep;\n"
				+ "network " + name + " {\n"
				+ "    properties { test: { terminate: \"seq.finished\" } }\n"
				+ "    seq = new task {\n"
				+ "        out stream u8 c;  in " + replyKind + " u8 r;\n"
				+ "        bool finished = false;\n"
				+ "        void setup() {\n"
				+ "            c.write(1);\n"
				+ between
				+ "            u8 v = r.read();\n"
				+ "            print(\"v=\", v, \"\\n\");\n"
				+ "            finished = true;\n"
				+ "        }\n"
				+ "    };\n"
				+ peer
				+ "}\n";
	}

	private static final String MULTI_CYCLE_PEER =
			"    dut = new task { in stream u8 c; out push u8 r;\n"
			+ "        void loop() { u8 x = c.read(); fence; r.write((u8) (x + 1)); } };\n"
			+ "    dut.reads(seq.c);\n    seq.reads(dut.r);\n";

	private static final String FIFO_ON_REQUEST =
			"    fifo = new std.fifo.SynchronousFIFO({size: 4, width: 8});\n"
			+ "    dut = new task { in stream u8 c; out push u8 r; void loop() { r.write((u8) (c.read() + 1)); } };\n"
			+ "    fifo.reads(seq.c);\n    dut.reads(fifo.dout);\n    seq.reads(dut.r);\n";

	private static final String FIFO_ON_REPLY =
			"    fifo = new std.fifo.SynchronousFIFO({size: 4, width: 8});\n"
			+ "    dut = new task { in stream u8 c; out stream u8 r; void loop() { r.write((u8) (c.read() + 1)); } };\n"
			+ "    dut.reads(seq.c);\n    fifo.reads(dut.r);\n    seq.reads(fifo.dout);\n";

	private static final String SUB_NETWORK_PEER =
			"    dut = new Inc();\n    dut.reads(seq.c);\n    seq.reads(dut.r);\n";

	private static final String INC =
			"package com.neosyn.test.reqrep;\n"
			+ "network Inc {\n"
			+ "    in stream u8 c; out push u8 r;\n"
			+ "    t = new task { in stream u8 c; out push u8 r; void loop() { r.write((u8) (c.read() + 1)); } };\n"
			+ "    t.reads(c);\n"
			+ "    this.reads(t.r);\n"
			+ "}\n";

	private static void assertRefused(String why, String log, String file, String through) {
		assertTrue("TRAPS T31: " + why + " -- it hung silently in Fast Sim, iverilog and GHDL\n" + log,
				log.contains(file + ":9:") && log.contains("never completes") && log.contains(through)
						&& log.contains("fence;"));
		assertFalse("TRAPS T31: generate must not report success\n" + log, log.contains("Success!"));
	}

	private static void assertGenerates(String log) {
		assertFalse("a request/reply that can complete must not be flagged\n" + log,
				log.contains("never completes"));
		assertTrue(log, log.contains("Success!"));
	}

	@Test
	public void aPeerThatAnswersACycleLater_isRefused() throws Exception {
		assertRefused("dut reads c, then writes r one cycle later (no action does both)",
				generate("MultiCycle", shape("MultiCycle", "push", "", MULTI_CYCLE_PEER), null, null),
				"MultiCycle.cg", "go through `dut`,");
		assertGenerates(generate("MultiCycle", shape("MultiCycle", "push", "            fence;\n",
				MULTI_CYCLE_PEER), null, null));
	}

	@Test
	public void aFifoOnTheRequest_isRefused() throws Exception {
		assertRefused("the request reaches dut through a SynchronousFIFO",
				generate("FifoReq", shape("FifoReq", "push", "", FIFO_ON_REQUEST), null, null),
				"FifoReq.cg", "go through `dut` (through `fifo`)");
		assertGenerates(generate("FifoReq", shape("FifoReq", "push", "            fence;\n", FIFO_ON_REQUEST),
				null, null));
	}

	@Test
	public void aFifoOnTheReply_isRefused() throws Exception {
		assertRefused("the reply comes back through a SynchronousFIFO",
				generate("FifoRep", shape("FifoRep", "stream", "", FIFO_ON_REPLY), null, null),
				"FifoRep.cg", "go through `fifo` (through `dut`)");
		assertGenerates(generate("FifoRep", shape("FifoRep", "stream", "            fence;\n", FIFO_ON_REPLY),
				null, null));
	}

	@Test
	public void aSubNetworkPeer_isRefused() throws Exception {
		assertRefused("the peer is a sub-network whose inner task answers",
				generate("SubNet", shape("SubNet", "push", "", SUB_NETWORK_PEER), "Inc", INC),
				"SubNet.cg", "go through `dut`,");
		assertGenerates(generate("SubNet", shape("SubNet", "push", "            fence;\n", SUB_NETWORK_PEER),
				"Inc", INC));
	}

	@Test
	public void aPeerTaskInAnotherFile_isRefused() throws Exception {
		// `dut = new Dut();` with Dut in its own file -- the most common shape, and main `22c578eb`
		// missed it whichever file was compiled first: the check saw this file's copy of Dut, which
		// a later file skips as already transformed (no actions), or Dut was not transformed yet.
		for (String dut : new String[] { "ADut", "ZDut" }) {
			String peer = "    dut = new " + dut + "();\n    dut.reads(seq.c);\n    seq.reads(dut.r);\n";
			String task = "package com.neosyn.test.reqrep;\n"
					+ "task " + dut + " {\n"
					+ "    in stream u8 c; out push u8 r;\n"
					+ "    void loop() { r.write((u8) (c.read() + 1)); }\n"
					+ "}\n";
			assertRefused("the peer is a task of another file (" + dut + ".cg)",
					generate("Named", shape("Named", "push", "", peer), dut, task),
					"Named.cg", "go through `dut`,");
			assertGenerates(generate("Named", shape("Named", "push", "            fence;\n", peer), dut, task));
		}
	}

	@Test
	public void anEarlierRequest_keepsTheLooseWalkOff() throws Exception {
		// seq sends a request in an earlier cycle, so the reply to it may already be on its way: the
		// loose walk (first-request argument) does not apply, and nothing is refused.
		String log = generate("Earlier", shape("Earlier", "push", "", MULTI_CYCLE_PEER)
				.replace("            c.write(1);\n",
				"            c.write(0);\n            fence;\n            c.write(1);\n"),
				null, null);
		assertFalse("an earlier request may be answered: not a certain deadlock\n" + log,
				log.contains("never completes"));
	}

	/**
	 * The peer is a std.math built-in. {@code seq} writes both operands and reads the
	 * result in one cycle (line 11; the later operand write is line 10). {@code pipelined}: setup()
	 * sends a first pair, and loop() then sends the next pair and reads the pending result in one
	 * cycle -- that runs (Fast Sim and iverilog) and must not be refused.
	 */
	private static String mathPeer(String name, String builtin, String result, int rwidth, String between,
			boolean pipelined) {
		String body = pipelined
				? "        u8 n = 0;\n"
						+ "        void setup() { ma.write(1); mb.write(2); }\n"
						+ "        void loop() {\n"
						+ "            ma.write(7);\n"
						+ "            mb.write(-3);\n"
						+ between
						+ "            int<" + rwidth + "> v = mr.read();\n"
						+ "            n++;\n"
						+ "            if (n == 4) { print(\"v=\", v, \"\\n\"); finished = true; }\n"
						+ "        }\n"
				: "        void setup() {\n"
						+ "            ma.write(7);\n"
						+ "            mb.write(-3);\n"
						+ between
						+ "            int<" + rwidth + "> v = mr.read();\n"
						+ "            print(\"v=\", v, \"\\n\");\n"
						+ "            finished = true;\n"
						+ "        }\n";
		return "package com.neosyn.test.reqrep;\n"
				+ "network " + name + " {\n"
				+ "    properties { test: { terminate: \"seq.finished\" } }\n"
				+ "    op = new std.math." + builtin + "();\n"
				+ "    seq = new task {\n"
				+ "        out stream int<32> ma;  out stream int<32> mb;  in stream int<" + rwidth + "> mr;\n"
				+ "        bool finished = false;\n"
				+ body
				+ "    };\n"
				+ "    op.reads(seq.ma, seq.mb);\n"
				+ "    seq.mr.reads(op." + result + ");\n"
				+ "}\n";
	}

	private static void assertMathPeerRefused(String builtin, String result, int rwidth) throws Exception {
		String log = generate("Op" + builtin, mathPeer("Op" + builtin, builtin, result, rwidth, "", false), null, null);
		assertTrue("TRAPS T327: the operands and the result of a " + builtin + " in one cycle is a deadlock --"
				+ " it said Success! and hung silently in Fast Sim and iverilog\n" + log,
				log.contains("Op" + builtin + ".cg:11:") && log.contains("never completes")
						&& log.contains("go through `op`,"));
		// two request ports: the fix must name the LATER write, or the first fence leaves mb in the cycle
		assertTrue("TRAPS T327: the fix goes after the last operand write (line 10)\n" + log,
				log.contains("Fix: add `fence;` on a new line right after `mb.write(...)` (line 10)"));
		assertFalse("TRAPS T327: generate must not report success\n" + log, log.contains("Success!"));
		assertGenerates(generate("Op" + builtin,
				mathPeer("Op" + builtin, builtin, result, rwidth, "            fence;\n", false), null, null));
	}

	@Test
	public void aMultiplyPeer_isRefused() throws Exception {
		assertMathPeerRefused("Multiply", "p", 64);
	}

	@Test
	public void aDividePeer_isRefused() throws Exception {
		assertMathPeerRefused("Divide", "q", 32);
	}

	@Test
	public void aMathPeerFedTheCycleBefore_isNotRefused() throws Exception {
		// The result read in the same cycle as the next operands is the one setup() asked for: it runs
		// on Fast Sim and iverilog (Multiply and Divide). No false refusal.
		assertGenerates(generate("PipeMul", mathPeer("PipeMul", "Multiply", "p", 64, "", true), null, null));
		assertGenerates(generate("PipeDiv", mathPeer("PipeDiv", "Divide", "q", 32, "", true), null, null));
	}

	private static String bare(String dutLoop) {
		return "package com.neosyn.test.reqrep;\n"
				+ "network Bare {\n"
				+ "    properties { test: { terminate: \"seq.finished\" } }\n"
				+ "    seq = new task {\n"
				+ "        out bool c;  in bool r;\n"
				+ "        bool finished = false;\n"
				+ "        u8 n = 0;\n"
				+ "        void loop() {\n"
				+ "            c.write(true);\n"
				+ "            bool v = r.read();\n"
				+ "            n++;\n"
				+ "            if (n == 9) { print(\"v=\", v, \"\\n\"); finished = true; }\n"
				+ "        }\n"
				+ "    };\n"
				+ "    dut = new task { in bool c; out bool r;\n"
				+ "        void loop() { " + dutLoop + " } };\n"
				+ "    dut.reads(seq.c);\n    seq.reads(dut.r);\n"
				+ "}\n";
	}

	@Test
	public void bareRequestAndReply_neverWait() throws Exception {
		// A bare read never waits for a valid, so nothing can hold the cycle back: the design runs
		// (v=1 in Fast Sim, iverilog and GHDL). Main `22c578eb` refused the direct shape; the first
		// version of the loose walk also refused the PWM cores' monitors (bare `fault`, bare `hi`).
		assertGenerates(generate("Bare", bare("r.write(c.read());"), null, null));
		assertGenerates(generate("Bare", bare("bool x = c.read(); fence; r.write(x);"), null, null));
	}

	// --- helpers ---

	private static void writeProject(Path projectDir, String name) throws IOException {
		writeUtf8(projectDir.resolve(".project"),
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<projectDescription><name>" + name + "</name></projectDescription>\n");
	}

	private static String runLspGenerate(Path lspJar, Path entry, Path outputDir, String target)
			throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(
				"java", "-jar", lspJar.toString(),
				"generate", entry.toAbsolutePath().toString(),
				"--target", target,
				"--output", outputDir.toAbsolutePath().toString());
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.redirectErrorStream(true);
		Process p = pb.start();
		boolean done = p.waitFor(120, TimeUnit.SECONDS);
		if (!done) {
			p.destroyForcibly();
			fail("LSP generate timed out after 120s");
		}
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}

	/**
	 * Two chained tiles, as in a two-layer network: the driver buffers tile A's two answers, then asks tile B.
	 * Tile A writes its two answers in two actions of one loop(); the second one does not read the request.
	 * {@code afterA} sits between the writes to A and the reads of A's answers, {@code afterB} the same for B.
	 */
	private static String tileChain(String afterA, String afterB) {
		return "package com.neosyn.test.reqrep;\n"
				+ "network TileChain {\n"
				+ "    properties { test: { terminate: \"driver.finished\" } }\n"
				+ "    tileA = new task {\n"
				+ "        in stream int<16> x;  out stream int<32> y;\n"
				+ "        void loop() {\n"
				+ "            int<16> x0 = x.read;\n"
				+ "            int<16> x1 = x.read;\n"
				+ "            y.write((int<32>) (x0 + x1));\n"
				+ "            y.write((int<32>) (x0 - x1));\n"
				+ "        }\n"
				+ "    };\n"
				+ "    tileB = new task {\n"
				+ "        in stream int<32> h;  out stream int<32> y;\n"
				+ "        void loop() {\n"
				+ "            int<32> h0 = h.read;\n"
				+ "            int<32> h1 = h.read;\n"
				+ "            y.write(h0 + h1);\n"
				+ "        }\n"
				+ "    };\n"
				+ "    driver = new task {\n"
				+ "        out stream int<16> toA;  in stream int<32> fromA;\n"
				+ "        out stream int<32> toB;  in stream int<32> fromB;\n"
				+ "        int<32> hidden[2];\n"
				+ "        bool finished = false;\n"
				+ "        void loop() {\n"
				+ "            toA.write(1);\n"
				+ "            toA.write(2);\n"
				+ afterA
				+ "            hidden[0] = fromA.read;\n"
				+ "            hidden[1] = fromA.read;\n"
				+ "            toB.write(hidden[0]);\n"
				+ "            toB.write(hidden[1]);\n"
				+ afterB
				+ "            int<32> y = fromB.read;\n"
				+ "            print(\"y=\", y, \"\\n\");\n"
				+ "            finished = true;\n"
				+ "        }\n"
				+ "    };\n"
				+ "    backA = new std.fifo.SynchronousFIFO({size: 4, width: 32});\n"
				+ "    backB = new std.fifo.SynchronousFIFO({size: 4, width: 32});\n"
				+ "    tileA.reads(driver.toA);\n    tileB.reads(driver.toB);\n"
				+ "    backA.reads(tileA.y);\n    backB.reads(tileB.y);\n"
				+ "    driver.reads(backA.dout, backB.dout);\n"
				+ "}\n";
	}

	@Test
	public void layerNeedingTwoRequestsIsRefused() throws Exception {
		String log = generate("TileChain", tileChain("", "            fence;\n"), null, null);
		assertTrue("the read of fromA waits for the answer to toA, which tile A only gives after both writes\n" + log,
				log.contains("`fromA.read()` waits in the same cycle for the answer to `toA.write(...)`"));
		assertFalse("tile B has its fence: only tile A is named\n" + log, log.contains("`fromB.read()` waits"));
		assertFalse("generate must not report success\n" + log, log.contains("Success!"));
	}

	@Test
	public void twoLayersWithoutFencesAreBothNamed() throws Exception {
		String log = generate("TileChain", tileChain("", ""), null, null);
		assertTrue("tile A is named\n" + log,
				log.contains("`fromA.read()` waits in the same cycle for the answer to `toA.write(...)`"));
		assertTrue("tile B is named too, with its own message\n" + log,
				log.contains("`fromB.read()` waits in the same cycle for the answer to `toB.write(...)`"));
		assertFalse("generate must not report success\n" + log, log.contains("Success!"));
	}

	@Test
	public void twoLayersWithFencesGenerate() throws Exception {
		String log = generate("TileChain", tileChain("            fence;\n", "            fence;\n"), null, null);
		assertGenerates(log);
	}
}
