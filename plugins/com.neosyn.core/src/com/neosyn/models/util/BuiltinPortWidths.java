/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.util;

/**
 * Port widths of the std library's built-in entities, by entity family and port name.
 */
final class BuiltinPortWidths {

	private BuiltinPortWidths() {
		// Static lookup only.
	}

	/**
	 * Returns the width of a port of a built-in entity.
	 *
	 * @param simpleName simple name of the built-in entity (e.g. "SinglePortRAM")
	 * @param portName the port name
	 * @param depth the address width of a RAM, already derived from the size when not explicit
	 * @param width the 'width' argument, or -1
	 * @param pwidthArg the explicit product width of a Multiply, or -1
	 * @return the width in bits, or 0 if unknown
	 */
	static int widthOf(String simpleName, String portName, int depth, int width, int pwidthArg) {
		switch (simpleName) {
			case "SinglePortRAM":
			case "DualPortRAM":
			case "PseudoDualPortRAM":
				return ramPortWidth(portName, depth, width);
			case "SynchronousFIFO":
			case "AsynchronousFIFO":
				return fifoPortWidth(portName, width);
			case "SynchronizerMux":
			case "SynchronizerFF":
				return synchronizerPortWidth(portName, width);
			case "Multiply":
				return multiplyPortWidth(portName, width, pwidthArg);
			case "Divide":
				return dividePortWidth(portName, width);
			case "MuxDDR":
			case "DemuxDDR":
				return ddrPortWidth(portName, width);
			default:
				return 0;
		}
	}

	/**
	 * Width of a RAM port. The names must match the built-in Verilog/VHDL modules exactly: the dual-port RAMs
	 * declare {@code address_a/data_a/q_a} (and {@code _b}) and the pseudo dual-port RAM
	 * {@code rd_address/wr_address}; a name that matches nothing resolves to 0 and the port keeps its 32-bit
	 * placeholder, which silently truncates data wider than 32 bits. The camelCase spellings are kept for
	 * backends that use them.
	 */
	private static int ramPortWidth(String portName, int depth, int width) {
		switch (portName) {
			case "address":
			case "address_a":
			case "address_b":
			case "rd_address":
			case "wr_address":
			case "addressA":
			case "addressB":
				return depth;
			case "data":
			case "data_a":
			case "data_b":
			case "dataA":
			case "dataB":
			case "q":
			case "q_a":
			case "q_b":
			case "qA":
			case "qB":
				return width;
			case "data_valid":
			case "data_a_valid":
			case "data_b_valid":
			case "write_enable":
			case "clock_enable":
				return 1;
			default:
				return 0;
		}
	}

	private static int fifoPortWidth(String portName, int width) {
		switch (portName) {
			case "din":
			case "dout":
				return width;
			case "full":
			case "empty":
			case "almost_full":
			case "almost_empty":
			case "read":
			case "write":
			case "valid":
				return 1;
			default:
				return 0;
		}
	}

	private static int synchronizerPortWidth(String portName, int width) {
		switch (portName) {
			case "din":
			case "dout":
				return width > 0 ? width : 1;
			default:
				return 0;
		}
	}

	/** Width of a Multiply port (Math.cg): {@code in int<width> a, b; out int<pwidth> p}, pwidth = 2 * width. */
	private static int multiplyPortWidth(String portName, int width, int pwidthArg) {
		switch (portName) {
			case "a":
			case "b":
				return width > 0 ? width : 0;
			case "p":
				return productWidth(width, pwidthArg);
			default:
				return 0;
		}
	}

	private static int productWidth(int width, int pwidthArg) {
		if (pwidthArg > 0) {
			return pwidthArg;
		}
		return width > 0 ? 2 * width : 0;
	}

	/** Width of a std.math.Divide port (Math.cg): {@code in int<width> a, b; out int<width> q}. */
	private static int dividePortWidth(String portName, int width) {
		switch (portName) {
			case "a":
			case "b":
			case "q":
				return width > 0 ? width : 0;
			default:
				return 0;
		}
	}

	private static int ddrPortWidth(String portName, int width) {
		switch (portName) {
			case "din":
			case "dout":
			case "rising":
			case "falling":
				return width > 0 ? width : 1;
			default:
				return 0;
		}
	}
}
