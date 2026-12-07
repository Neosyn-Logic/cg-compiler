/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests.codegen;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static com.neosyn.cg.tests.LspTestSupport.requireLspJar;
import static com.neosyn.cg.tests.LspTestSupport.writeUtf8;
import static com.neosyn.cg.tests.LspTestSupport.deleteRecursive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/**
 * TRAPS T31: {@code c.write(1); u8 v = r.read();} where {@code c} goes to an instance and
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

	@Test
	public void requestAndReplyInOneCycle_isRefused() throws Exception {
		String log = generate(design(""));
		assertTrue("TRAPS T31: the deadlock must be named, with its line and the fix\n" + log,
				log.contains("R_HandshakeLoop.cg:13:") && log.contains("never completes")
						&& log.contains("fence;"));
		// decision 12-06: the refusal stays, and it says WHERE the fix goes -- `c.write(1);` is line 12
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
	 * TRAPS T31 (S235): the shapes the strict walk did not follow. {@code peer} holds the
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
				.replace("            c.write(1);\n", "            c.write(0);\n            fence;\n            c.write(1);\n"),
				null, null);
		assertFalse("an earlier request may be answered: not a certain deadlock\n" + log,
				log.contains("never completes"));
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

	private static int lastExit;

	private static String run(List<String> command, Path cwd) throws IOException, InterruptedException {
		ProcessBuilder pb = new ProcessBuilder(command);
		pb.environment().put("NEOSYN_CG_DEV", "1");
		pb.directory(cwd.toFile());
		pb.redirectErrorStream(true);
		Process p = pb.start();
		if (!p.waitFor(120, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			fail("timed out: " + command);
		}
		lastExit = p.exitValue();
		return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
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
}
