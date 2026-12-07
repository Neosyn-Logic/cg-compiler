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

import org.junit.Test;

import com.google.gson.JsonObject;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.util.BuiltinPortTypeResolver;

/**
 * Guards the width resolution of parameterized built-in ports.
 *
 * Regression: SynchronizerMux/FF bake their DEFAULT const width (16) onto the
 * port instead of the -1 placeholder RAMs/FIFOs use, so an instance's explicit
 * {@code width: 3} was ignored and the connection wire came out 16 bits wide
 * (iverilog "expects 3 bits, got 16 — padding 13 high bits"). The resolver must
 * trust concrete instance arguments over a baked default.
 */
public class BuiltinPortTypeResolverTest {

	private static Type typeInt(int size) {
		TypeInt t = IrFactory.eINSTANCE.createTypeInt();
		t.setSize(size);
		t.setSigned(false);
		return t;
	}

	private static int size(Type t) {
		return ((TypeInt) t).getSize();
	}

	/** The bug: instance width must win over the baked default. */
	@Test
	public void synchronizerMuxHonoursInstanceWidthOverBakedDefault() {
		Type resolved = BuiltinPortTypeResolver.resolvePortType(
				"std.lib.SynchronizerMux", "dout", typeInt(16), -1, 3);
		assertEquals(3, size(resolved));
	}

	/** No width arg: the baked default (16) must be preserved (no regression). */
	@Test
	public void synchronizerMuxKeepsDefaultWhenNoWidthArg() {
		Type resolved = BuiltinPortTypeResolver.resolvePortType(
				"std.lib.SynchronizerMux", "dout", typeInt(16), -1, -1);
		assertEquals(16, size(resolved));
	}

	/** RAM data width still resolves from the width arg (placeholder path). */
	@Test
	public void ramDataResolvesFromWidthArgument() {
		Type resolved = BuiltinPortTypeResolver.resolvePortType(
				"std.mem.SinglePortRAM", "data", typeInt(-1), 1024, 8);
		assertEquals(8, size(resolved));
	}

	/** RAM address width is ceil(log2(size)). */
	@Test
	public void ramAddressResolvesToCeilLog2OfSize() {
		Type resolved = BuiltinPortTypeResolver.resolvePortType(
				"std.mem.SinglePortRAM", "address", typeInt(-1), 1024, 8);
		assertEquals(10, size(resolved));
	}

	/** A non-parameterized 1-bit control port keeps its width. */
	@Test
	public void nonParameterizedPortIsUnchanged() {
		Type resolved = BuiltinPortTypeResolver.resolvePortType(
				"std.fifo.SynchronousFIFO", "empty", typeInt(1), 16, 8);
		assertEquals(1, size(resolved));
	}

	/** DDR primitives' rising/falling ports are width-parameterized too. */
	@Test
	public void demuxDdrRisingFallingResolveFromWidth() {
		assertEquals(4, size(BuiltinPortTypeResolver.resolvePortType(
				"std.lib.DemuxDDR", "rising", typeInt(-1), -1, 4)));
		assertEquals(4, size(BuiltinPortTypeResolver.resolvePortType(
				"std.lib.DemuxDDR", "falling", typeInt(-1), -1, 4)));
	}

	/**
	 * Built-in width args live in instance JSON properties (not IR Arguments).
	 * The instance-based resolver must read them — this is what actually fixed
	 * the 16-bit speed-sync wire.
	 */
	@Test
	public void instanceWidthIsReadFromJsonProperties() {
		Instance inst = DpnFactory.eINSTANCE.createInstance();
		JsonObject props = new JsonObject();
		props.addProperty("entityType", "std.lib.SynchronizerMux");
		props.addProperty("width", 3);
		inst.setProperties(props);

		Port dout = DpnFactory.eINSTANCE.createPort();
		dout.setName("dout");
		dout.setType(typeInt(16)); // baked default

		assertEquals(3, size(BuiltinPortTypeResolver.resolvePortType(inst, dout)));
		assertEquals(3, BuiltinPortTypeResolver.getArgumentValue(inst, "width", -1));
	}

	// ---------------------------------------------------------------- TRAPS T316
	// The network checker now measures a built-in end of a connection with knownPortWidth, so the
	// resolver must give every built-in's port the width the HDL and Fast Sim give it -- a gap here
	// reports a CORRECT design. Math.cg: Multiply a, b = width, p = pwidth = width * 2; Divide a, b, q = width.

	private static Instance builtin(String type, Object... kv) {
		Instance inst = DpnFactory.eINSTANCE.createInstance();
		inst.setName("u");
		JsonObject props = new JsonObject();
		props.addProperty("entityType", type);
		for (int i = 0; i < kv.length; i += 2) {
			props.addProperty((String) kv[i], (Number) kv[i + 1]);
		}
		inst.setProperties(props);
		return inst;
	}

	private static Port port(String name, Type type) {
		Port p = DpnFactory.eINSTANCE.createPort();
		p.setName(name);
		p.setType(type);
		return p;
	}

	@Test
	public void multiplyProductIsTwiceTheWidth() {
		Instance m = builtin("std.math.Multiply", "width", 16);
		assertEquals(32, size(BuiltinPortTypeResolver.resolvePortType(m, port("p", typeInt(64)))));
		assertEquals(16, size(BuiltinPortTypeResolver.resolvePortType(m, port("a", typeInt(32)))));
		assertEquals(16, size(BuiltinPortTypeResolver.resolvePortType(m, port("b", typeInt(32)))));
		assertEquals(32, BuiltinPortTypeResolver.knownPortWidth(m, port("p", typeInt(64))));
	}

	@Test
	public void multiplyExplicitPwidthWins() {
		Instance m = builtin("std.math.Multiply", "width", 16, "pwidth", 20);
		assertEquals(20, BuiltinPortTypeResolver.knownPortWidth(m, port("p", typeInt(64))));
	}

	@Test
	public void multiplyDefaultIsTheBakedDeclaration() {
		Instance m = builtin("std.math.Multiply");
		assertEquals(64, BuiltinPortTypeResolver.knownPortWidth(m, port("p", typeInt(64))));
		assertEquals(32, BuiltinPortTypeResolver.knownPortWidth(m, port("a", typeInt(32))));
	}

	@Test
	public void divideAllPortsAreTheWidth() {
		Instance d = builtin("std.math.Divide", "width", 12);
		for (String name : new String[] { "a", "b", "q" }) {
			assertEquals(name, 12, BuiltinPortTypeResolver.knownPortWidth(d, port(name, typeInt(32))));
		}
		assertEquals(32, BuiltinPortTypeResolver.knownPortWidth(builtin("std.math.Divide"), port("q", typeInt(32))));
	}

	@Test
	public void fifoAndRamWidthsAndUnknowns() {
		Instance f = builtin("std.fifo.SynchronousFIFO", "size", 8, "width", 8);
		assertEquals(8, BuiltinPortTypeResolver.knownPortWidth(f, port("din", typeInt(32))));
		assertEquals(8, BuiltinPortTypeResolver.knownPortWidth(f, port("dout", typeInt(32))));
		Instance r = builtin("std.mem.DualPortRAM", "size", 32, "width", 40);
		assertEquals(5, BuiltinPortTypeResolver.knownPortWidth(r, port("address_b", typeInt(16))));
		assertEquals(40, BuiltinPortTypeResolver.knownPortWidth(r, port("q_a", typeInt(32))));
		// an explicit depth is the address width
		Instance rd = builtin("std.mem.SinglePortRAM", "size", 32, "width", 8, "depth", 7);
		assertEquals(7, BuiltinPortTypeResolver.knownPortWidth(rd, port("address", typeInt(16))));
		// no width/size on a built-in that has no default: not judged
		assertEquals(-1, BuiltinPortTypeResolver.knownPortWidth(builtin("std.fifo.SynchronousFIFO"),
				port("din", typeInt(32))));
		// MuxDDR/DemuxDDR without width: the HDL module's own default (1), as the resolver always gave
		assertEquals(1, BuiltinPortTypeResolver.knownPortWidth(builtin("std.lib.MuxDDR"),
				port("dout", typeInt(32))));
	}

	@Test
	public void synchronizersAndBool() {
		assertEquals(16, BuiltinPortTypeResolver.knownPortWidth(builtin("std.lib.SynchronizerMux"),
				port("dout", typeInt(16))));
		assertEquals(3, BuiltinPortTypeResolver.knownPortWidth(builtin("std.lib.SynchronizerMux", "width", 3),
				port("din", typeInt(16))));
		assertEquals(1, BuiltinPortTypeResolver.knownPortWidth(builtin("std.lib.SynchronizerFF"),
				port("din", IrFactory.eINSTANCE.createTypeBool())));
	}

	@Test
	public void notABuiltinOrNamelessPortIsNotJudged() {
		Instance plain = DpnFactory.eINSTANCE.createInstance();
		plain.setProperties(new JsonObject());
		assertEquals(-1, BuiltinPortTypeResolver.knownPortWidth(plain, port("x", typeInt(8))));
		assertEquals(-1, BuiltinPortTypeResolver.knownPortWidth(builtin("std.math.Multiply"), port(null, typeInt(64))));
	}
}
