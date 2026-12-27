/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.tests.SyntaxErrorChecks.messagesOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.neosyn.cg.cg.Module;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins how reserved words, array dimensions in a declaration and the contextual keywords ({@code in},
 * {@code out}, {@code sync}, {@code ack}, {@code ready}) are parsed and reported.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class CgReservedWordSyntaxTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	// ==================== RESERVED WORDS ====================

	/**
	 * `out push bool ack;` reported `mismatched input 'ack' expecting RULE_ID` — the token
	 * named, and nothing to say WHY an ordinary-looking port name was refused. There is no
	 * reserved-word list published anywhere the user can read, so the bare token was not
	 * actionable. This exact shape shipped in the public docs for months.
	 *
	 * <p>`ack` is a CONTEXTUAL keyword and that port is legal (see
	 * {@link #contextualKeywordsAreNamesInEveryPosition}); the guard keeps the shape with a word
	 * that is still reserved, `framed`.
	 */
	@Test
	public void reservedWordAsPortNameSaysReservedWord() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task Q {\n"
				+ "    properties { implementation: { type: \"external\" } }\n"
				+ "    in  push u16 din;\n"
				+ "    out push bool framed;\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		String msgs = messagesOf(result.eResource().getErrors());
		assertTrue("the diagnostic must say `framed` is reserved. Actual: " + msgs,
				msgs.contains("`framed` is a reserved word"));
	}

	/**
	 * A network body missing its `}` and then `task M {` / `network M {` must not say
	 * "`task` is a reserved word ... rename it" -- the one fix that cannot be right. It must say
	 * a `}` is missing. A port really named `task` keeps the reserved-word message.
	 */
	@Test
	public void aDeclarationAfterAnUnclosedBodySaysTheBraceIsMissing() throws Exception {
		for (String keyword : new String[] { "task", "network" }) {
			Module result = parseHelper.parse(
					"package test;\n"
					+ "network N {\n"
					+ "    in push u8 i;\n"
					+ "    p = new task {\n"
					+ "        in push u8 a; out push u8 b;\n"
					+ "        void loop() { b.write(a.read()); }\n"
					+ "    };\n"
					+ "    p.reads(i);\n"
					+ "\n"
					+ keyword + " M {\n"
					+ "    in push u8 i;\n"
					+ "}\n"
			);
			assertNotNull(result);
			String msgs = messagesOf(result.eResource().getErrors());
			assertTrue(keyword + ": must say the brace is missing. Actual: " + msgs,
					msgs.contains("`" + keyword + " M` starts a new declaration") && msgs.contains("a `}` is missing"));
			assertFalse(keyword + ": must not say rename it. Actual: " + msgs, msgs.contains("rename it"));
		}
		Module port = parseHelper.parse("package test;\ntask Q {\n    in push u8 task;\n}\n");
		assertTrue(messagesOf(port.eResource().getErrors()).contains("`task` is a reserved word"));
	}

	/**
	 * `properties` before `import` in a network or task body said "`import` is a
	 * reserved word ... rename it (for example `import_`)" -- nothing was used as a name, and
	 * the advice could not be followed. It must say the import is out of order.
	 */
	@Test
	public void importAfterPropertiesSaysImportsGoFirst() throws Exception {
		Module network = parseHelper.parse(
				"package test;\n"
				+ "network N {\n"
				+ "    properties { test: { terminate: \"t.finished\" } }\n"
				+ "    import test.T;\n"
				+ "    t = new T();\n"
				+ "}\n"
		);
		String nm = messagesOf(network.eResource().getErrors());
		assertTrue("a network must be told imports go first. Actual: " + nm,
				nm.contains("`import` is out of place") && nm.contains("imports go first"));
		assertFalse("...and not to rename `import`. Actual: " + nm, nm.contains("import_"));

		Module task = parseHelper.parse(
				"package test;\n"
				+ "task T {\n"
				+ "    properties { type: \"combinational\" }\n"
				+ "    import test.Defs.*;\n"
				+ "    out u8 y;\n"
				+ "    void loop() { y.write(1); }\n"
				+ "}\n"
		);
		String tm = messagesOf(task.eResource().getErrors());
		assertTrue("a task must be told imports go first. Actual: " + tm,
				tm.contains("`import` is out of place"));
	}

	/**
	 * Three positions, three DIFFERENT parser messages for the same mistake — a port and a
	 * local yield "mismatched input", a state variable yields "no viable alternative". All
	 * three must reach the same advice, which is why the branch keys off the offending TOKEN
	 * rather than off one message spelling.
	 */
	@Test
	public void reservedWordIsRecognisedInEveryNamePosition() throws Exception {
		Module local = parseHelper.parse(
				"package test;\n"
				+ "task L {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    void loop() { u8 push = x.read(); y.write(push); }\n"
				+ "}\n"
		);
		assertTrue("a reserved word as a LOCAL must be named: "
				+ messagesOf(local.eResource().getErrors()),
				messagesOf(local.eResource().getErrors()).contains("`push` is a reserved word"));

		Module state = parseHelper.parse(
				"package test;\n"
				+ "task S {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    u8 stream;\n"
				+ "    void loop() { y.write(x.read()); }\n"
				+ "}\n"
		);
		assertTrue("a reserved word as a STATE VARIABLE must be named: "
				+ messagesOf(state.eResource().getErrors()),
				messagesOf(state.eResource().getErrors()).contains("`stream` is a reserved word"));
	}

	/**
	 * The keyword set is read from the LIVE grammar so it cannot drift, and Xtext counts
	 * punctuation as keywords too — so the branch additionally requires the token to be
	 * NAME-SHAPED. Without that, `(` and `;` would be announced as reserved words.
	 *
	 * <p>These controls also pin the ORDER of the branches: `const` and `[` are both
	 * reserved/keyword tokens, and each has its own more specific advice that must still win.
	 */
	@Test
	public void moreSpecificKeywordAdviceStillWins() throws Exception {
		Module constOrder = parseHelper.parse(
				"package test;\n"
				+ "task C {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    u16 const f(u8 v) { return (u16) v; }\n"
				+ "    void loop() { y.write(x.read()); }\n"
				+ "}\n"
		);
		String cm = messagesOf(constOrder.eResource().getErrors());
		assertTrue("`const` must keep its modifier-order advice. Actual: " + cm,
				cm.contains("`const` is a modifier and goes BEFORE the type"));
		assertFalse("...and must NOT be demoted to the generic reserved-word message: " + cm,
				cm.contains("`const` is a reserved word"));

		// An array PORT is legal (it fans out to one port per element),
		// so it is a control, not an advice check: it must parse cleanly.
		Module arr = parseHelper.parse(
				"package test;\n"
				+ "task A {\n"
				+ "    sync { in u8 W[4]; out u8 y; }\n"
				+ "    void loop() { y.write(W[0].read()); }\n"
				+ "}\n"
		);
		assertTrue("an array port must parse: " + messagesOf(arr.eResource().getErrors()),
				arr.eResource().getErrors().isEmpty());
	}

	/** An ordinary undefined name is NOT a reserved word and must not be called one. */
	@Test
	public void anOrdinaryUnknownNameIsNotCalledReserved() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task U {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    u8 counter;\n"
				+ "    void loop() { counter = x.read(); y.write(counter); }\n"
				+ "}\n"
		);
		assertTrue("an ordinary identifier must parse cleanly: "
				+ messagesOf(result.eResource().getErrors()),
				result.eResource().getErrors().isEmpty());
	}

	// ==================== ARRAY DIMENSIONS IN A DECLARATION ====================

	/**
	 * Models reach for array PORTS whenever a design carries weights or coefficients
	 * (`in push int<32> W[32];` — a real devstral run did it even when handed a scaffold
	 * whose ports it was told not to change). Rather than keep explaining why that is
	 * rejected, the language accepts it: an array port fans out to one port per element,
	 * which is what the old diagnostic told people to hand-write. Both the plain and the
	 * `push` form must parse, since the report was about the `push` one.
	 */
	@Test
	public void arrayPortsParse() throws Exception {
		Module bare = parseHelper.parse(
				"package test;\n"
				+ "task Arr {\n"
				+ "    sync { in int<32> W[4]; out u8 y; }\n"
				+ "    void loop() { y.write((u8) W[0].read()); }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", bare);
		assertTrue("a bare array port must parse: " + messagesOf(bare.eResource().getErrors()),
				bare.eResource().getErrors().isEmpty());

		Module push = parseHelper.parse(
				"package test;\n"
				+ "task ArrPush {\n"
				+ "    in push int<32> W[32];\n"
				+ "    out push u8 y;\n"
				+ "    void loop() { y.write((u8) W[31].read()); }\n"
				+ "}\n"
		);
		assertTrue("the reported `push` form must parse: "
				+ messagesOf(push.eResource().getErrors()),
				push.eResource().getErrors().isEmpty());
	}

	/** An array OUTPUT port is written through an index, which needed its own grammar slot. */
	@Test
	public void arrayOutputPortWriteParses() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task ArrOut {\n"
				+ "    in push u8 x;\n"
				+ "    out push u8 y[2];\n"
				+ "    void loop() { u8 v = x.read(); y[0].write(v); y[1].write(v); }\n"
				+ "}\n"
		);
		assertTrue("an indexed port write must parse: "
				+ messagesOf(result.eResource().getErrors()),
				result.eResource().getErrors().isEmpty());
	}

	/**
	 * The write-statement index shares its prefix with an assignment target, so the two are
	 * only told apart after the brackets. This is the control that an ordinary indexed
	 * ASSIGNMENT did not become a casualty of that change.
	 */
	@Test
	public void indexedAssignmentStillParses() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "task Asg {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    u8 acc[4];\n"
				+ "    void loop() { acc[0] = x.read(); acc[1] = acc[0]; y.write(acc[1]); }\n"
				+ "}\n"
		);
		assertTrue("an indexed assignment must still parse: "
				+ messagesOf(result.eResource().getErrors()),
				result.eResource().getErrors().isEmpty());
	}

	/**
	 * The SAME parser message comes from a struct field and from a typedef, which is why the
	 * message must not say "there are no array ports" — that wording would be confidently
	 * wrong here. Established by running each position, not inferred from the grammar.
	 */
	@Test
	public void arrayStructFieldGetsTheSameRuleNotAPortSpecificOne() throws Exception {
		Module result = parseHelper.parse(
				"package test;\n"
				+ "struct P { u8 a[2]; u8 b; }\n"
				+ "task Arr {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    void loop() { y.write(x.read()); }\n"
				+ "}\n"
		);
		assertNotNull("Parse result should not be null", result);
		String msgs = messagesOf(result.eResource().getErrors());
		assertTrue("a struct-field array reaches the same message. Actual: " + msgs,
				msgs.contains("array dimensions are not allowed in this declaration"));
		assertFalse("...so the message must NOT claim this is about ports. Actual: " + msgs,
				msgs.contains("no array ports"));
	}

	/**
	 * The controls that keep the rule honest: every position the message names as ALLOWED
	 * must actually parse. Without these, the message could describe a language that does
	 * not exist and nothing would notice.
	 */
	@Test
	public void arrayDimensionsAreAllowedOnStateLocalAndConst() throws Exception {
		Module state = parseHelper.parse(
				"package test;\n"
				+ "task S {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    u8 acc[4];\n"
				+ "    void loop() { acc[0] = x.read(); y.write(acc[0]); }\n"
				+ "}\n"
		);
		assertTrue("a state-variable array must parse: " + messagesOf(state.eResource().getErrors()),
				state.eResource().getErrors().isEmpty());

		Module local = parseHelper.parse(
				"package test;\n"
				+ "task L {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    void loop() { u8 t[2]; t[0] = x.read(); y.write(t[0]); }\n"
				+ "}\n"
		);
		assertTrue("a local array must parse: " + messagesOf(local.eResource().getErrors()),
				local.eResource().getErrors().isEmpty());

		Module konst = parseHelper.parse(
				"package test;\n"
				+ "task K {\n"
				+ "    sync { in u8 x; out u8 y; }\n"
				+ "    const u8 T[2] = {1, 2};\n"
				+ "    void loop() { y.write(T[0]); }\n"
				+ "}\n"
		);
		assertTrue("a const array must parse: " + messagesOf(konst.eResource().getErrors()),
				konst.eResource().getErrors().isEmpty());

		Module port = parseHelper.parse(
				"package test;\n"
				+ "task P {\n"
				+ "    sync { in u8 W[4]; out u8 y; }\n"
				+ "    void loop() { y.write(W[0].read()); }\n"
				+ "}\n"
		);
		assertTrue("a port array must parse: " + messagesOf(port.eResource().getErrors()),
				port.eResource().getErrors().isEmpty());
	}

	// ==================== CONTEXTUAL KEYWORDS ====================

	/** PORT names, read and written. */
	private static final String PORT_NAMES_SOURCE = "package test;\n"
			+ "task P {\n"
			+ "    in  push u8 in;\n"
			+ "    out push u8 out;\n"
			+ "    in  push u8 sync;\n"
			+ "    out push bool ack;\n"
			+ "    void loop() {\n"
			+ "        u8 v = in.read();\n"
			+ "        out.write(v + 1);\n"
			+ "        ack.write(sync.read() == v);\n"
			+ "    }\n"
			+ "}\n";

	/** STATE VARIABLES (all five, `ready` included), assigned and read in expressions. */
	private static final String STATE_VARIABLES_SOURCE = "package test;\n"
			+ "task V {\n"
			+ "    in push u8 x; out push u8 y;\n"
			+ "    u8 in; u8 out = 1; bool sync; bool ready; bool ack;\n"
			+ "    void loop() {\n"
			+ "        in = x.read();\n"
			+ "        ready = in > 3;\n"
			+ "        sync = !ready;\n"
			+ "        ack = sync && ready;\n"
			+ "        out = ready ? in : out;\n"
			+ "        out++;\n"
			+ "        y.write(out);\n"
			+ "    }\n"
			+ "}\n";

	/** LOCALS, PARAMETERS and a FUNCTION name. */
	private static final String LOCALS_SOURCE = "package test;\n"
			+ "task L {\n"
			+ "    in push u8 x; out push u8 y;\n"
			+ "    u8 ack(u8 in, u8 ready) { return in + ready; }\n"
			+ "    void loop() {\n"
			+ "        u8 in = x.read();\n"
			+ "        u8 out = in + 1;\n"
			+ "        bool ready = out > 2;\n"
			+ "        u8 sync[2];\n"
			+ "        sync[0] = ack(in, out);\n"
			+ "        for (u8 i = 0; i < 2; i++) { sync[1] = sync[0] + i; }\n"
			+ "        y.write(ready ? sync[1] : out);\n"
			+ "    }\n"
			+ "}\n";

	/** STRUCT FIELDS and ENUM LITERALS, reached after a `.`. */
	private static final String MEMBERS_SOURCE = "package test;\n"
			+ "struct S { u8 in; u8 out; bool sync; bool ack; };\n"
			+ "enum E { in, out, sync, ack };\n"
			+ "task F {\n"
			+ "    in push u8 x; out push u8 y;\n"
			+ "    S s; E e;\n"
			+ "    void loop() {\n"
			+ "        s.in = x.read();\n"
			+ "        s.out = s.in + 1;\n"
			+ "        s.sync = true;\n"
			+ "        s.ack = s.sync;\n"
			+ "        e = E.ack;\n"
			+ "        y.write(s.out);\n"
			+ "    }\n"
			+ "}\n";

	/**
	 * INSTANCE names (`ready` included) and the wiring that names them; a sub-task PORT named `out` reached as
	 * `inst.out`.
	 */
	private static final String INSTANCES_SOURCE = "package test;\n"
			+ "task Sub { in push u8 in; out push u8 out; void loop() { out.write(in.read()); } }\n"
			+ "network N {\n"
			+ "    in push u8 in;\n"
			+ "    out = new Sub();\n"
			+ "    ready = new Sub();\n"
			+ "    out.reads(in);\n"
			+ "    ready.reads(out.out);\n"
			+ "    this.reads(ready.out);\n"
			+ "}\n";

	/** Parses, resolves every cross-reference, and returns the syntax + linking errors. */
	private String errorsAfterLinking(String src) throws Exception {
		Module m = parseHelper.parse(src);
		assertNotNull("Parse result should not be null", m);
		org.eclipse.xtext.EcoreUtil2.resolveAll(m);
		return messagesOf(m.eResource().getErrors());
	}

	/**
	 * `in`, `out`, `sync`, `ack` and `ready` are CONTEXTUAL keywords -- names
	 * wherever the grammar can tell them from the keyword: `out` as a port and as an instance, `ready` as a
	 * state variable, `sync` as a local, none refused as "a reserved word". Every name position is covered
	 * here, and every use after a declaration (read, write, assign, member, call, wiring), because a
	 * declaration that parses but cannot be REFERENCED would be worse than the error it replaced.
	 */
	@Test
	public void contextualKeywordsAreNamesInEveryPosition() throws Exception {
		assertParsesAndLinks("ports named in/out/sync/ack must parse and link", PORT_NAMES_SOURCE);
		assertParsesAndLinks("state variables named in/out/sync/ready/ack must parse and link", STATE_VARIABLES_SOURCE);
		assertParsesAndLinks("locals, parameters and a function named after contextual keywords must parse and link",
				LOCALS_SOURCE);
		assertParsesAndLinks("struct fields and enum literals named after contextual keywords must parse and link",
				MEMBERS_SOURCE);
		assertParsesAndLinks("instances named out/ready and their wiring must parse and link", INSTANCES_SOURCE);
	}

	private void assertParsesAndLinks(String message, String source) throws Exception {
		assertEquals(message, "", errorsAfterLinking(source));
	}

	/**
	 * The keyword meaning of each contextual word is unchanged where it IS the keyword: the old
	 * `sync ready` / `sync ack` port syntax keeps its flags, and `x.ready` is still the handshake test of
	 * port `x`, not a member named `ready`.
	 */
	@Test
	public void contextualKeywordsKeepTheirKeywordMeaning() throws Exception {
		Module m = parseHelper.parse(
				"package test;\n"
				+ "task K {\n"
				+ "    in sync ready u8 a;\n"
				+ "    in sync ack u8 b;\n"
				+ "    in sync ack;\n"
				+ "    out push u8 y;\n"
				+ "    void loop() { if (a.ready) { y.write(a.read() + b.read()); } }\n"
				+ "}\n");
		assertNotNull(m);
		assertEquals("", messagesOf(m.eResource().getErrors()));
		com.neosyn.cg.cg.Task k = (com.neosyn.cg.cg.Task) m.getEntities().get(0);
		com.neosyn.cg.cg.PortDef a = ((com.neosyn.cg.cg.SinglePortDecl) k.getPortDecls().get(0)).getPorts().get(0);
		assertTrue("`sync ready` must stay the old-syntax flags", a.isSyncOld() && a.isReadyOld());
		assertEquals("a", a.getVar().getName());
		com.neosyn.cg.cg.PortDef b = ((com.neosyn.cg.cg.SinglePortDecl) k.getPortDecls().get(1)).getPorts().get(0);
		assertTrue("`sync ack` must stay the old-syntax flags", b.isSyncOld() && b.isAckOld());
		assertEquals("b", b.getVar().getName());
		com.neosyn.cg.cg.PortDef c = ((com.neosyn.cg.cg.SinglePortDecl) k.getPortDecls().get(2)).getPorts().get(0);
		assertTrue("`in sync ack;` is a sync port NAMED ack", c.isSyncOld() && !c.isAckOld());
		assertEquals("ack", c.getVar().getName());
		boolean readyTest = false;
		for (com.neosyn.cg.cg.ExpressionVariable ev : org.eclipse.xtext.EcoreUtil2.getAllContentsOfType(m,
				com.neosyn.cg.cg.ExpressionVariable.class)) {
			if ("ready".equals(ev.getReady()) && ev.getMembers().isEmpty()) {
				readyTest = true;
			}
		}
		assertTrue("`a.ready` must still be the handshake test, not a member", readyTest);
	}

	/**
	 * Controls: a word that is still RESERVED is refused with the reserved-word message, and
	 * `ready` -- a name only where it is never reached after a `.` -- is refused as a PORT name
	 * with a message that says why instead of the false "reserved word".
	 */
	@Test
	public void reservedWordsStayReservedAndReadyIsNoPortName() throws Exception {
		Module reserved = parseHelper.parse(
				"package test;\n"
				+ "task R {\n"
				+ "    in push u8 x; out push u8 y;\n"
				+ "    u8 push;\n"
				+ "    void loop() { y.write(x.read()); }\n"
				+ "}\n");
		String rm = messagesOf(reserved.eResource().getErrors());
		assertTrue("`push` must stay reserved. Actual: " + rm, rm.contains("`push` is a reserved word"));

		Module readyPort = parseHelper.parse(
				"package test;\n"
				+ "task Q {\n"
				+ "    in push u8 ready;\n"
				+ "    out push u8 y;\n"
				+ "    void loop() { y.write(ready.read()); }\n"
				+ "}\n");
		String qm = messagesOf(readyPort.eResource().getErrors());
		assertFalse("a port named `ready` must be refused. Actual: " + qm, qm.isEmpty());
		assertFalse("...but not as a reserved word, which it is not. Actual: " + qm,
				qm.contains("`ready` is a reserved word"));

		// `for (i in 0..n)` (bench draft 0339): `in` is not a name there either -- say what to write.
	}
}
