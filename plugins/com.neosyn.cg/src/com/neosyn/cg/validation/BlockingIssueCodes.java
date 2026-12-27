/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import java.util.Set;

/**
 * The validator issue codes that BLOCK a build. ONE list, read by both the CLI
 * ({@code ValidationHelper}) and the editor ({@code CgResourceValidator}), so that the editor never shows as
 * a yellow warning what the CLI refuses to build (an impossible cast, an untyped port). Every validator ERROR
 * whose code is not here is reported as a warning, in both.
 */
public final class BlockingIssueCodes {

	private BlockingIssueCodes() {
	}

	/** A whole array copied, assigned or compared; arrays are used one element at a time. */
	public static final String ERR_ARRAY_WHOLE_VALUE_USE = "errArrayWholeValueUse";

	/**
	 * Issue codes whose @Check ERROR diagnostics hard-fail a CLI build
	 * ({@code generate}/{@code simulate}). Deliberately a short allowlist: the
	 * declarative validators also flag idiomatic narrowing the sim/Verilog
	 * backends handle correctly via truncation (e.g. {@code i = i + 1} on a u8,
	 * the RISC-V multiplier's u128→u64), so blocking on every @Check error would
	 * reject pervasive, valid designs. Codes listed here are genuine silent
	 * miscompiles that the backend does NOT handle. Everything else from the
	 * validators is surfaced as a non-blocking advisory warning. Extend this set
	 * as further real-miscompile checks are vetted.
	 */
	public static final Set<String> CODES = Set.of(
			// A mismatched-width network connection silently zero-extends /
			// truncates on both backends.
			IssueCodes.ERR_PORT_WIDTH_MISMATCH,
			// A bad generic/instantiation argument: a name that isn't a const
			// parameter, or a non-const value where a const is required. The
			// instance is built wrong (or with silent defaults) rather than
			// truncated, so this is a genuine error, not a tolerated narrowing.
			IssueCodes.ERR_GENERIC_ARG_UNKNOWN,
			IssueCodes.ERR_GENERIC_ARG_NOT_CONST,
			// A port with NO TYPE (`in x;`). Unlike the two judgement calls recorded below,
			// this one needs no weighing: the construct emits NOTHING today. The HDL emitter
			// NPEs on the malformed port and the entity is dropped, so `generate` produced
			// only std library modules and still exited 0 behind "Partial success".
			// No shipped design can depend on the current behaviour, because the current
			// behaviour is that the design does not build. Blocking converts a silent skip
			// into a message that names the port.
			IssueCodes.ERR_PORT_NO_TYPE,
			// idle(n) with a run-time n: accepted silently, waited ONE cycle in the sim and the HDL
			// (the check never ran before).
			IssueCodes.ERR_IDLE_NOT_CONST,
			// A `const` (or header state variable) with no initial value: `const int W; out uint<W> q;`
			// built with a warning and emitted a 1-bit port.
			IssueCodes.ERR_VAR_DECL,
			// `new Cell<4, 1, 2>()` on a 2-parameter task: the extra argument was ignored behind a
			// warning.
			IssueCodes.ERR_GENERIC_TYPEARG_ARITY,
			// Malformed `test:` vectors: the test bench generator casts them and crashes,
			// so the entity was skipped (generate) or a Java stack printed (simulate). Like
			// ERR_PORT_NO_TYPE, nothing is built from them today, so blocking can only replace a
			// crash with the message. A missing or unknown port is NOT coded: both still build.
			IssueCodes.ERR_TEST_VECTORS,
			// The same entity (package + name) defined in two files: one copy was used, by
			// load order, and an edit to the other was silently ignored. Blocking names both files.
			IssueCodes.ERR_DUPLICATE_ENTITY,
			// A cast the types do not allow, e.g. `(u8) someBool`: shown as a warning, then the
			// Verilog printer crashed on it and the task was skipped. Nothing can be built from it.
			IssueCodes.ERR_CAST_IMPOSSIBLE,
			// Arithmetic or a shift on a bool, e.g. `1 - rowp`: a warning, then IR generation
			// crashed on the untyped expression and the task was skipped. Comparisons are not this code.
			IssueCodes.ERR_BOOL_ARITHMETIC,
			// A bit select or slice of a bool: `v[3]` crashed the HDL emitter, `v[7:0]` was
			// emitted as a mask of `w != 0`. Nothing correct can be built from it.
			IssueCodes.ERR_BOOL_BIT_SELECT,
			// A bit select whose index is not a compile-time constant, e.g. `v[i]` with a `for` index
			// the lowering needs the bit number, so every back end read a fixed bit instead.
			IssueCodes.ERR_NON_CONSTANT_BIT_SELECT,
			// A constant array index past the end, e.g. `arr[4]` on `u8 arr[4]`: every back end
			// masked the address and read arr[0], with no message.
			IssueCodes.ERR_ARRAY_INDEX_RANGE,
			// A clock association the compiler would guess: more network clocks than an M>1-clock instance
			// took the first M silently; too few left a clock input unconnected with only a warning.
			IssueCodes.ERR_CLOCK_ASSOCIATION,
			// A push/stream input used without `.read()`: the simulator waited for it, the Verilog
			// read the data wires every clock without the valid guard.
			IssueCodes.ERR_PORT_WITHOUT_READ,
			// The same name declared twice in one scope: a duplicate `const` crashed the simulator
			// (ClassFormatError), a duplicate local silently kept the second; generate said Success! for both.
			IssueCodes.ERR_DUPLICATE_DECLARATIONS,
			// A combinational task that assigns a state variable: it becomes a latch in the Verilog
			// and VHDL. A state variable it only reads (a ROM table) is not this code.
			IssueCodes.ERR_COMBINATIONAL_STATE,
			// A bare enum literal two enums of one task or bundle declare: it silently took the
			// first enum's value, so a comparison against the second enum's value was wrong in sim and HDL.
			IssueCodes.ERR_ENUM_LITERAL_AMBIGUOUS,
			// A port connected more than once in a network: an output written by two instances
			// became a multi-driven net in the HDL, an input fed twice named the port twice in one
			// instantiation (illegal Verilog). Was a warning; generate said Success.
			IssueCodes.ERR_PORT_CONNECTED_TWICE,
			// .write() on an input / .read() on an output: a warning, then the Verilog assigned to
			// an `input` (illegal).
			IssueCodes.ERR_PORT_DIRECTION,
			// `Packet p = batch[i];` / `Header h = pk.hdr;` and the other whole-struct values v1 cannot lower
			// the error always meant "reject cleanly rather than miscompile", but was not blocking, so
			// the CLI demoted it and both the simulator and the Verilog used 0 for every field.
			IssueCodes.ERR_STRUCT_WHOLE_VALUE_USE,
			// `b = a;` on arrays: the compiler stopped with an internal error, or wrote broken HDL.
			ERR_ARRAY_WHOLE_VALUE_USE,
			// A second `properties` block in one entity: the last block replaced the earlier ones, so a
			// declared reset (or a test fixture) in the first was dropped from the HDL while generate said Success.
			IssueCodes.ERR_DUPLICATE_PROPERTIES,
			// A `reset: "ready"` (a string or a number, at an instance or in a declaration) crashed
			// the HDL emitter (network skipped); a clock named `9clk` built behind Success into `posedge 9clk`.
			IssueCodes.ERR_RESET_FORM,
			IssueCodes.ERR_CLOCK_NAME,
			// A network link between ports with different INTERFACE types (bare to sync/push,
			// either to stream). The handshake the grouped side expects is not there, so the
			// consumer's input never goes valid, its action can never fire, and the design
			// computes nothing while every tool reports success.
			//
			// A bare-to-sync link is never intentional: every instance of it found in the shipped designs
			// was a bug that the warning had been reporting all along.
			IssueCodes.ERR_PORT_INTERFACE_MISMATCH,
			// An early `return` in a void action: the simulator honours it, the HDL
			// printers emit nothing for it, so the "skipped" statements run in hardware.
			IssueCodes.ERR_RETURN_SKIPS_WORK,
			// A framed-stream misuse.
			IssueCodes.ERR_FRAMED_MISUSE,
			// A one-bit integer (`u1`, `i1`). It was a validator
			// error printed as a `warning:` that generate built through, and `bool` is the one-bit type.
			IssueCodes.ERR_TYPE_ONE_BIT,
			// `confirm` / `ack` (SYNC_ACK) ports: the `_ack` input is declared and never read, so a value
			// the consumer is not ready for is lost. Refused, not implemented.
			IssueCodes.ERR_CONFIRM_UNSUPPORTED,
			// A state variable's initial value that does not fit its type, or a too-long array initialiser
			// silently truncated, or a simulator crash plus Verilog writing past the array.
			IssueCodes.ERR_INIT_VALUE_OUT_OF_RANGE,
			// A reset value on a port that cannot have one / that is not a constant
			IssueCodes.ERR_PORT_INIT_KIND,
			IssueCodes.ERR_PORT_INIT_CONST,
			IssueCodes.ERR_PORT_INIT_ON_NETWORK,
			// `= file("w1.hex")` that cannot be loaded or does not fit the array.
			IssueCodes.ERR_FILE_INIT_NOT_FOUND, IssueCodes.ERR_FILE_INIT_BAD_TOKEN,
			IssueCodes.ERR_FILE_INIT_ADDRESS, IssueCodes.ERR_FILE_INIT_TOO_WIDE,
			IssueCodes.ERR_FILE_INIT_COUNT, IssueCodes.ERR_FILE_INIT_FORMAT, IssueCodes.ERR_FILE_INIT_TYPE,
			// Assigning to a `const` (or to a function parameter, which is one): as a warning the
			// build went on, the simulator crashed (IncompatibleClassChangeError on the field) and the
			// Verilog assigned to a localparam -- not legal Verilog -- behind "Success!".
			IssueCodes.ERR_CANNOT_ASSIGN_CONST,
			IssueCodes.ERR_RANGE_TARGET_COMPOUND,
			// Type errors: `bool == u2` and `o.write(w)`
			// with a wider w warned, then the HDL compared 1 bit with 2 or truncated behind "Success!".
			IssueCodes.ERR_TYPE_MISMATCH,
			IssueCodes.ERR_OPERATOR_UNDEFINED,
			IssueCodes.ERR_NARROWING,
			// A check that threw: it printed a warning, then "Success!".
			IssueCodes.ERR_CHECK_DID_NOT_FINISH,
			// A switch on a port read / a call, no case, a break out of a nested block.
			IssueCodes.ERR_SWITCH,
			// A named connection to a port that does not exist or is already wired.
			IssueCodes.ERR_CONNECT_PORT,
			// Validator errors that printed as warnings, each then crashing the transform /
			// HDL emitter (entity skipped) or building behind "Success!".
			// Errors that had no code:
			IssueCodes.ERR_COMBINATIONAL_SETUP,
			IssueCodes.ERR_COMBINATIONAL_CYCLE_BREAK,
			IssueCodes.ERR_PORT_INDEX,
			IssueCodes.ERR_PORT_PROPERTY,
			IssueCodes.ERR_WRITE_NOT_PORT,
			IssueCodes.ERR_CLOCK_DOMAIN_CROSSING,
			IssueCodes.ERR_OUTPUT_UNCONNECTED,
			// An unconnected instance input in a DESIGN network
			IssueCodes.ERR_INPUT_UNCONNECTED,
			// An instance whose module would be named <Test>_tb
			IssueCodes.ERR_INSTANCE_NAME_RESERVED,
			IssueCodes.ERR_FUNCTION_NOT_CONST,
			IssueCodes.ERR_LENGTH_NOT_ARRAY,
			// `port = v;` / an output port read as a value.
			IssueCodes.ERR_PORT_ASSIGNED,
			IssueCodes.ERR_CONNECT_TOO_MANY_PORTS,
			IssueCodes.ERR_CONNECT_NO_MORE_PORTS,
			// sizeof(v) of a variable: the transform crashed ("value is not an int", no line) and the
			// task was skipped. Nothing was built from it, so blocking only replaces the crash with the line.
			IssueCodes.ERR_SIZEOF_NOT_CONST,
			// Errors that had a code not listed here (ERR_CYCLIC_IMPORT fires only on the deliberate
			// test/cyclic fixture, which no CLI test builds):
			IssueCodes.ERR_LOOP_CTRL_OUTSIDE_LOOP,
			IssueCodes.ERR_DIV_MOD_NOT_CONST_POW_Of_TWO,
			// A variable shift amount (no variable shifter is generated) -- the twin of the
			// variable divisor above. As a warning, the transform failed later with no line.
			IssueCodes.ERR_SHIFT_NOT_CONST,
			IssueCodes.ERR_SIDE_EFFECTS_FUNCTION,
			IssueCodes.ERR_ENTRY_FUNCTION_BAD_TYPE,
			IssueCodes.ERR_STRUCT_CYCLE,
			IssueCodes.ERR_ENUM_LITERAL_OUT_OF_RANGE,
			IssueCodes.ERR_ENUM_LITERAL_DUPLICATE_VALUE,
			IssueCodes.ERR_CYCLIC_IMPORT,
			IssueCodes.ERR_LOCAL_SHADOWS_PORT,
			IssueCodes.ERR_NO_SIDE_EFFECTS);
	// Deliberately NOT blocking: ERR_EXPECTED_CONST fires on enum field initialisers;
	// ERR_LOCAL_NOT_INITIALIZED is a document-order check that also fires on a correct loop-carried
	// local (`u8 prev; for (...) { if (i > 0) { use prev } prev = v; }`); ERR_MULTIPLE_READS also fires
	// on two reads of a BARE input in one expression (`a.read() == 1 || a.read() == 2`), the same wire.
	// ERR_OPERATOR_UNDEFINED is blocking now, though the bytecode backend once accepted `bool == 1` on
	// purpose: a bool compares with a bool (`b`, `!b`, `x != 0`).
}
