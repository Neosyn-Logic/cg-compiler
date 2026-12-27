/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

/**
 * This interface defines all codes for issues.
 * 
 */
public interface IssueCodes {

	String ERR_RANGE_TARGET_COMPOUND = "errRangeTargetCompound";
	String ERR_CANNOT_ASSIGN_CONST = "errCannotAssignConstant";

	/**
	 * Two or more bundles import each other (directly or transitively), forming a
	 * dependency cycle. Such cycles cause unbounded recursion during
	 * instantiation; the instantiator breaks the recursion to avoid a
	 * StackOverflowError, and this diagnostic surfaces the underlying cause.
	 */
	String ERR_CYCLIC_IMPORT = "errCyclicImport";

	/**
	 * / and % operators are only allowed with constants that are power of two.
	 */
	String ERR_DIV_MOD_NOT_CONST_POW_Of_TWO = "errDivModByNonPowerOfTwoConstant";

	String ERR_DUPLICATE_DECLARATIONS = "errDuplicateDeclarations";

	/**
	 * Two files define the same entity (same package and name). Only one of them is used, and
	 * which one depends on load order, so an edit to the other is ignored without notice.
	 */
	String ERR_DUPLICATE_ENTITY = "errDuplicateEntity";

	/**
	 * A cast the types do not allow, such as {@code (u8) someBool}. Nothing could be built from it:
	 * generate crashed in the Verilog printer and skipped the task, so it blocks.
	 */
	String ERR_CAST_IMPOSSIBLE = "errCastImpossible";

	/**
	 * A {@code break} or {@code continue} used outside of any enclosing loop. They lower correctly
	 * inside a loop (the scheduler decomposes the loop into FSM states with the
	 * break/continue routed to the exit/header), but have no meaning otherwise.
	 */
	String ERR_LOOP_CTRL_OUTSIDE_LOOP = "errLoopControlOutsideLoop";

	String ERR_ENTRY_FUNCTION_BAD_TYPE = "errEntryFunctionBadType";

	String ERR_EXPECTED_CONST = "errExpectedConstant";

	/**
	 * {@code <<} / {@code >>} whose shift amount is not a compile-time constant. It shared
	 * ERR_EXPECTED_CONST, which does not block, so the build only WARNED at the line and then
	 * failed in the transform with no file or line -- inside a ternary as a NullPointerException.
	 * Its own code so it can block without making every ERR_EXPECTED_CONST block.
	 */
	String ERR_SHIFT_NOT_CONST = "errShiftNotConst";

	/**
	 * {@code idle(n)} whose count is not a compile-time constant (or is not positive).
	 * A run-time count was accepted without a message and the simulator and HDL both waited ONE
	 * cycle. Blocking: census 2026-11-09 found three sites, all tests, all rewritten.
	 */
	String ERR_IDLE_NOT_CONST = "errIdleNotConst";

	/**
	 * A {@code fence} in a position where it ends no cycle -- after another
	 * fence or next to {@code idle}, just before a {@code while}, last in a {@code while} body (not the
	 * sole statement: {@code while (c) { fence; }} is the wait idiom), first or last in {@code loop()}.
	 * A WARNING: the code is legal and unchanged. Measured with the fence repro on the bytecode
	 * sim, iverilog and GHDL (all agree); every other position adds at least one cycle and gets no message.
	 * Replaces ERR_ILLEGAL_FENCE, which called 54 of 57 census fences illegal, including a load-bearing one
	 * (Intel-8088 ExecutionUnit.cg, first in an else) that a user "fixing" the message would have deleted.
	 */
	String WARN_FENCE_NO_EFFECT = "warnFenceNoEffect";

	String ERR_LOCAL_NOT_INITIALIZED = "errLocalNotInitialized";

	/**
	 * When a local variable has the same name as a port, which causes the variable
	 * to shadow the port and prevents proper port writes.
	 */
	String ERR_LOCAL_SHADOWS_PORT = "errLocalShadowsPort";

	/**
	 * Multiple reads from the same port are forbidden in expressions.
	 */
	String ERR_MULTIPLE_READS = "errMultipleReads";

	String ERR_NO_SIDE_EFFECTS = "errNoSideEffects";

	String ERR_SIDE_EFFECTS_FUNCTION = "errNonVoidHasSideEffects";

	/**
	 * A struct field type must be a primitive (integer/bool). Nested structs are supported; the
	 * remaining guard is {@link #ERR_STRUCT_CYCLE}.
	 */
	String ERR_STRUCT_FIELD_TYPE_NOT_PRIMITIVE = "errStructFieldTypeNotPrimitive";

	/**
	 * A recursive struct definition: a struct contains itself directly or transitively, which
	 * would flatten infinitely.
	 */
	String ERR_STRUCT_CYCLE = "errStructCycle";

	/**
	 * Struct types are not allowed as port types.
	 */
	String ERR_STRUCT_AS_PORT_TYPE = "errStructAsPortType";

	/**
	 * Whole-struct values are not supported; access individual fields with {@code .fieldName}.
	 */
	String ERR_STRUCT_WHOLE_VALUE_USE = "errStructWholeValueUse";

	/**
	 * An enum literal's explicit value exceeds the range of the underlying type (or is negative).
	 */
	String ERR_ENUM_LITERAL_OUT_OF_RANGE = "errEnumLiteralOutOfRange";

	/**
	 * Two enum literals (in the same enum) resolve to the same effective value.
	 */
	String ERR_ENUM_LITERAL_DUPLICATE_VALUE = "errEnumLiteralDuplicateValue";

	/**
	 * A bare enum literal whose name two enums of the same task or bundle declare, e.g. {@code X}
	 * with {@code enum A { X, Y } enum B { Z, X }}. The scope took the first enum's
	 * literal silently, so {@code v == X} on a {@code B v} compared against A.X. Blocking.
	 */
	String ERR_ENUM_LITERAL_AMBIGUOUS = "errEnumLiteralAmbiguous";

	/**
	 * An instantiation argument {@code new Foo({K: v})} names a {@code K} that is not a const
	 * parameter of {@code Foo} (nor a reserved key like clock/clocks/reset). Without this error such
	 * a key was silently ignored, so a typo used the default.
	 */
	String ERR_GENERIC_ARG_UNKNOWN = "errGenericArgUnknown";

	/**
	 * An instantiation argument {@code new Foo({K: v})} names a {@code K} that exists in {@code Foo}
	 * but is not {@code const}; only const parameters can be set at instantiation.
	 */
	String ERR_GENERIC_ARG_NOT_CONST = "errGenericArgNotConst";

	/**
	 * A positional type-argument list {@code new Foo<a, b, c>()} supplies more arguments than
	 * {@code Foo} declares formal parameters. Extra arguments have no parameter to bind to.
	 */
	String ERR_GENERIC_TYPEARG_ARITY = "errGenericTypeArgArity";

	/**
	 * A network connection {@code consumer.reads(producer.port)} wires two ports whose data widths
	 * differ. The bytecode simulator and the Verilog backend would implicitly zero-extend or
	 * truncate, so a wrong width compiles to a latent miscompile. This surfaces most often with
	 * generic-width ports where an instance is specialized to the wrong width, but applies to
	 * fixed-width ports too.
	 */
	String ERR_PORT_WIDTH_MISMATCH = "errPortWidthMismatch";

	/**
	 * ERR_PORT_WIDTH_MISMATCH's case at a BUILT-IN end (a std.math.Multiply's int<64> p read
	 * as int<48>), measured on the width the instance's arguments give the port. A WARNING until that is
	 * decided; NetworkChecker.BUILTIN_WIDTH_MISMATCH_BLOCKING = true makes it the blocking error.
	 */
	String WARN_BUILTIN_PORT_WIDTH_MISMATCH = "warnBuiltinPortWidthMismatch";

	/**
	 * A port connected more than once in a network: a network output written by two
	 * instances, or an instance input fed from two sources. The generated HDL drives one net from
	 * two places (an output) or names the same port twice in one instantiation (an input). Blocking.
	 */
	String ERR_PORT_CONNECTED_TWICE = "errPortConnectedTwice";

	/**
	 * {@code .write()} on an input port, or {@code .read()} on an output port. Was a
	 * warning; writing an input emitted an assignment to a Verilog {@code input}. Blocking.
	 */
	String ERR_PORT_DIRECTION = "errPortDirection";

	/**
	 * A value DECLARED wider than its target -- a variable, port read, literal or cast -- stored
	 * without a cast (decision 11-10: "a wider value needs a cast"). The growth
	 * an operator adds ({@code u8 + 1} is u9) does not count: {@code c = c + 1} wraps, as in
	 * hardware. Blocking.
	 */
	String ERR_NARROWING = "errNarrowing";

	/**
	 * A validation phase threw, so the rest of the entity was not checked.
	 * Blocking: nothing built from an unchecked entity can be trusted.
	 */
	String ERR_CHECK_DID_NOT_FINISH = "errCheckDidNotFinish";

	String ERR_TYPE_MISMATCH = "errTypeMismatch";

	/**
	 * A compile-time constant array index outside the array: {@code arr[4]} on
	 * {@code u8 arr[4]} read {@code arr[0]} on every back end (the address is masked), silently.
	 * Blocking.
	 */
	String ERR_ARRAY_INDEX_RANGE = "errArrayIndexRange";

	/**
	 * A clock association the compiler cannot decide: an instance with M&gt;1 clocks in a
	 * network with more than M clocks and no {@code clocks} property (it took the first M, silently),
	 * too few clocks (a clock input was left unconnected), or a wrong clock name. Blocking.
	 */
	String ERR_CLOCK_ASSOCIATION = "errClockAssociation";

	String ERR_TYPE_ONE_BIT = "errTypeOneBit";

	String ERR_VAR_DECL = "errVariableDeclaration";

	String SHOULD_REPLACE_NAME = "shouldReplaceName";

	/**
	 * When deprecated interface keywords (sync, ready, ack) are used instead of new keywords (push, stream, confirm).
	 */
	String SHOULD_REPLACE_INTERFACE_KEYWORD = "shouldReplaceInterfaceKeyword";

	/**
	 * A port named with a Verilog or VHDL keyword: that backend renames it, so the
	 * generated port list no longer shows the C⏚ name, and the two HDLs may disagree.
	 */
	String WARN_PORT_HDL_KEYWORD = "portHdlKeyword";

	/**
	 * A file under {@code src/} declares a package other than its folder path: the
	 * generated HDL goes to the package's folder, not the file's, and tools that look for it next
	 * to the source do not find it.
	 */
	String WARN_PACKAGE_PATH = "packagePathMismatch";

	String SYNTAX_ERROR_ARRAY_BRACE = "syntaxErrorArrayBrace";

	String SYNTAX_ERROR_ARRAY_SIZE_AFTER_TYPE = "syntaxErrorArraySizeAfterType";

	String SYNTAX_ERROR_SINGLE_QUOTE = "syntaxErrorSingleQuote";

	/** A const/typedef/function written at file scope, after `package`. */
	String SYNTAX_ERROR_TOP_LEVEL_DECL = "syntaxErrorTopLevelDecl";

	/** `const` written AFTER the type instead of before it, e.g. `u16 const f()`. */
	String SYNTAX_ERROR_CONST_AFTER_TYPE = "syntaxErrorConstAfterType";

	/** Parameters in brackets as in other languages ({@code task D[int W : 32]}); C⏚ uses {@code <int W = 32>}. */
	String SYNTAX_ERROR_GENERIC_BRACKETS = "syntaxErrorGenericBrackets";

	/** M2: `do { ... } while (c);` -- C⏚ has no do-while. */
	String SYNTAX_ERROR_DO_WHILE = "syntaxErrorDoWhile";

	/** `if (v = 2)`: an assignment where a comparison was meant. */
	String SYNTAX_ERROR_ASSIGN_IN_CONDITION = "syntaxErrorAssignInCondition";

	/** `module X {` / `class X {`: another language's block keyword. */
	String SYNTAX_ERROR_FOREIGN_BLOCK = "syntaxErrorForeignBlock";

	/** `d = new task {...};` or `d = new Foo();` inside a TASK: only a network instantiates. */
	String SYNTAX_ERROR_TASK_CREATES_INSTANCE = "syntaxErrorTaskCreatesInstance";

	/** `sizeof(u8)` -- C's size of a type; C⏚ sizeof takes a constant. */
	String SYNTAX_ERROR_SIZEOF_TYPE = "syntaxErrorSizeofType";

	/** `switch (s) { case A: ... }` -- C⏚ has no switch; write an if / else-if chain. */
	String SYNTAX_ERROR_SWITCH = "syntaxErrorSwitch";

	/**
	 * A port declared with no type at all (`in x;`). The HDL emitter NPEs on the malformed
	 * port, so without an issue code this reported as a non-blocking `warning:` and the
	 * entity was silently skipped behind "Partial success" with exit 0 — every emitted file
	 * a std library module, none of them the user's design.
	 */
	String ERR_PORT_NO_TYPE = "errPortNoType";

	/**
	 * A task's {@code test:} vectors have a shape the test bench cannot be built from: values
	 * that are not a list, frames on a port that is not {@code framed}, frames mixed with single
	 * values, frames of lists, or {@code test} itself neither an object nor a boolean. Without
	 * a code this was a non-blocking {@code warning:}, then {@code generate} skipped the entity
	 * on a ClassCastException and {@code simulate} printed a raw Java stack.
	 */
	String ERR_TEST_VECTORS = "errTestVectors";

	/** An input port of a task has no vector in its {@code test:} block. */
	String WARN_TEST_MISSING_INPUT_VECTOR = "warnTestMissingInputVector";

	/** A push input with a test vector that the task reads in only some cycles of its loop. */
	String WARN_PUSH_INPUT_NOT_READ_EVERY_CYCLE = "pushInputNotReadEveryCycle";

	/**
	 * A network connection wires ports whose INTERFACE types differ — a bare port to a
	 * {@code sync}/{@code push} port, or either to a {@code stream}. The handshake signals the
	 * grouped side expects are simply not there, so the consumer reads a constant 0 for the whole
	 * run while the producer counts happily away, and any assert in that consumer becomes an
	 * assertion about zero. `ExplicitConnector` has always produced this message; without an issue
	 * code it was demoted to a non-blocking `warning:` and the simulator then ran the broken graph
	 * anyway and reported success.
	 */
	String ERR_PORT_INTERFACE_MISMATCH = "errPortInterfaceMismatch";

	/** `[...]` written in a declaration that does not accept array dimensions. */
	String SYNTAX_ERROR_ARRAY_DIMS_HERE = "syntaxErrorArrayDimsHere";

	/** `<>` with nothing inside: `new T<>()`, `task T<>`, `int<>`. */
	String SYNTAX_ERROR_EMPTY_ANGLE_BRACKETS = "syntaxErrorEmptyAngleBrackets";

	/** `const NAME = value;` with no type. */
	String SYNTAX_ERROR_CONST_NEEDS_TYPE = "syntaxErrorConstNeedsType";

	/** A `for`/`while`/`if`/`else` body without braces. */
	String SYNTAX_ERROR_BODY_NEEDS_BRACES = "syntaxErrorBodyNeedsBraces";

	/** A reserved word used where a name was expected (`out push bool ack;`). */
	String SYNTAX_ERROR_RESERVED_WORD = "syntaxErrorReservedWord";

	/**
	 * A {@code task Name {} } (or {@code network}, {@code bundle}) where a member was expected: the
	 * body before it has no closing brace. It used to be reported as "a reserved word ... rename it".
	 */
	String SYNTAX_ERROR_UNCLOSED_BODY = "syntaxErrorUnclosedBody";

	/** An `import` after other declarations: imports go first. */
	String SYNTAX_ERROR_IMPORT_ORDER = "syntaxErrorImportOrder";

	/** A C/Java integer suffix on a literal (`123L`): C⏚ literals take none. */
	String SYNTAX_ERROR_LITERAL_SUFFIX = "syntaxErrorLiteralSuffix";

	/** `...` written in place of code: a placeholder, not C⏚. */
	String SYNTAX_ERROR_ELLIPSIS = "syntaxErrorEllipsis";

	/** A syntax error on a later line than a `...` placeholder: most likely its cascade. */
	String SYNTAX_ERROR_AFTER_ELLIPSIS = "syntaxErrorAfterEllipsis";

	/** A statement written directly in a task or network body, outside any function. */
	String SYNTAX_ERROR_STATEMENT_OUTSIDE_FUNCTION = "syntaxErrorStatementOutsideFunction";

	/**
	 * A `,` missing between two elements of an array initialiser. The issue data holds the
	 * initialiser's first and last line, so a listing can drop the cascade inside it.
	 */
	String SYNTAX_ERROR_MISSING_COMMA = "syntaxErrorMissingComma";

	/** A later syntax error inside an initialiser that already lacks a `,`: its cascade. */
	String SYNTAX_ERROR_AFTER_MISSING_COMMA = "syntaxErrorAfterMissingComma";

	/**
	 * When an inline task accesses a state variable from a sibling instance.
	 * Cross-instance state variable access is not supported in bytecode simulation.
	 */
	String WARN_CROSS_INSTANCE_STATE_ACCESS = "warnCrossInstanceStateAccess";

	/**
	 * Design-quality hint (Plane #326): {@code a * b} of two runtime operands that does not fit one
	 * DSP48E1 multiplier (25 x 18 signed). It is one combinational multiplier over several DSPs and
	 * its path limits Fmax; use std.math.Multiply, narrow an operand, or split over cycles.
	 */
	String WARN_WIDE_MULTIPLY = "warnWideMultiply";

	/**
	 * Design-quality hint: a state array of at least 1 Kbit that a constant-bound loop writes in one
	 * cycle and that is read at a runtime index. It becomes flip-flops and a wide multiplexer, not a
	 * RAM; write one element per cycle to let it map to a RAM. Also fires when one cycle writes it twice or
	 * reads it at three different runtime indexes (more ports than a RAM has).
	 */
	String WARN_ARRAY_IN_FLIP_FLOPS = "warnArrayInFlipFlops";

	/**
	 * An unsigned value cast directly to a wider signed type and used in arithmetic or a
	 * comparison. The cast zero-extends, so a negative two's-complement value (e.g. Q16.16 on a u32 port)
	 * becomes large and positive.
	 */
	String WARN_UNSIGNED_WIDENED_TO_SIGNED = "warnUnsignedWidenedToSigned";

	/**
	 * Design-quality hint: a variable accumulated by an unrolled constant-bound loop with no fence
	 * (`for (i = 0; i < 16; i++) { sum = sum + a[i] * b[i]; }`) becomes a chain of that many
	 * dependent adders in ONE cycle; the chain sets the clock. Fence in the loop, adder tree, or
	 * pipeline.
	 */
	String WARN_LONG_ARITHMETIC_CHAIN = "warnLongArithmeticChain";

	/**
	 * A task's test output writes a new value after its vector was checked and every input vector
	 * was used. Raised by the test harness at run time, not by the validator; it is
	 * listed here so {@code // cg-allow tooManyWrites: <reason>} names a known warning.
	 */
	String WARN_TOO_MANY_WRITES = "warnTooManyWrites";

	/**
	 * A sum or product of two non-constant operands stored into a local too narrow for it: the value
	 * wraps before it is used (`u8 s = a + b + c + d; s >> 2` -- the classic broken average). Model
	 * friendliness item M1 (2026-09-30). A warning: `i = i + 1` (a constant operand) and an explicit
	 * cast are left alone, since there the wrap is the intent.
	 */
	String WARN_SUM_WRAPS = "warnSumWraps";

	/**
	 * A compare of a variable or port value with a constant whose result the declared type fixes:
	 * `u4 i; i < 16` is always true, `u8 v; v > 255` always false. Width only, no value tracking;
	 * silent when the width or the constant comes from a parameter.
	 */
	@SuppressWarnings("PMD.ConstantsInInterface") // a warning code must be a field here: WarningAllow reads them
	String WARN_ALWAYS_SAME_COMPARE = "warnAlwaysSameCompare";

	/**
	 * An UNSIGNED subtraction that can go
	 * below 0, cast to a signed type or stored into a signed variable. `(int<9>) (10 * r - 20)` with
	 * `u3 r` is 236, not -20, in every back end: the subtraction wraps at its own width and the cast
	 * only extends the wrapped bits. A warning: the semantics are kept (they match the HDL); the
	 * message says to cast an operand first.
	 */
	String WARN_UNSIGNED_SUB_WRAPS = "warnUnsignedSubWraps";

	/**
	 * More than one {@code properties} block in a single entity. The grammar allows the block
	 * anywhere among the members, so nothing stops a second one being written; but the feature
	 * is single-valued, so the LAST block silently overwrites every earlier one. Verified
	 * 2026-08-20: a first, correct {@code test:} fixture is discarded by a later block without
	 * any diagnostic — a test that appears present and is not run.
	 */
	String ERR_DUPLICATE_PROPERTIES = "errDuplicateProperties";

	/**
	 * A {@code reset:} that is neither {@code null} nor an object {@code { type, active, name }},
	 * e.g. {@code new Child({ reset: "ready" })} or {@code properties { reset: "ready" }}: the properties
	 * checkers cast the string to an object and the HDL emitter crashed, so the entity was skipped.
	 */
	String ERR_RESET_FORM = "errResetForm";

	/**
	 * A declared clock name that is not an identifier, e.g. {@code clocks: ["9clk"]}:
	 * generate said Success and the Verilog read {@code posedge 9clk}, which does not parse.
	 */
	String ERR_CLOCK_NAME = "errClockName";

	/**
	 * An operator that is undefined for its operand types, e.g. {@code bool == 1}. This is not
	 * a tolerated narrowing: {@code computeType} returned NULL for the whole expression, so the
	 * backend has no type to emit and crashes on it. Observed 2026-08-20: the error carried no
	 * issue code, so it was downgraded to a non-blocking warning, generation continued, and the
	 * Verilog backend threw {@code NullPointerException: Type.isBool() because "type" is null}
	 * and SKIPPED the entity — reported to the user as "Partial success". Blocking here turns
	 * that into one clear message.
	 */
	String ERR_OPERATOR_UNDEFINED = "errOperatorUndefined";

	/**
	 * A {@code return} that would skip work in a {@code void} function — i.e. one that is not
	 * in tail position, such as the guard {@code if (!p.available()) { return; } ...}.
	 *
	 * <p>The language has never had this: {@code return} is valid at the end of a constant
	 * function, and {@code setup}/{@code loop} are void and return implicitly. The grammar
	 * accepted it anyway, and the two backends then disagreed about what it meant. The bytecode
	 * compiler emits a real return, so the simulator honours the guard. The HDL printers emit
	 * NOTHING for a value-less return, so {@code if (cond) begin end} is followed by every
	 * statement the guard was meant to skip, running unconditionally.
	 *
	 * <p>Found live in the shipped Intel-8088 (2026-08-23): {@code SplitAddress} guards on
	 * {@code !addr.available()}, and its generated Verilog asserts {@code rf1_addr_valid} on
	 * every input change regardless. Fast Sim was right and the netlist was wrong, which is the
	 * worst direction for this project — the fast backend is the one the gates run.
	 *
	 * <p>Only a return that actually skips something is reported. One in tail position changes
	 * no behaviour on either backend and is left alone.
	 *
	 * <p><b>Blocking since 2026-09-30.</b> It was blocking briefly on 2026-08-23
	 * and withdrawn because {@code SplitAddress} depended on the drop: only the dropped-return
	 * spelling passed both back ends. The cause was that the simulator HELD a combinational
	 * task's unwritten bare output that the hardware sets to 0. With the simulator matching the
	 * hardware, {@code SplitAddress} without the guard passes on both and generates identical
	 * Verilog, so {@code generate} now refuses the construct.
	 */
	String ERR_RETURN_SKIPS_WORK = "errReturnSkipsWork";

	/**
	 * A misuse of a {@code framed} port: {@code .last} on anything but a framed input,
	 * {@code write(v, last)} on anything but a framed output, or a framed output written without its
	 * boundary.
	 */
	String ERR_FRAMED_MISUSE = "errFramedMisuse";

	/**
	 * A {@code confirm} (or deprecated {@code ack}) port: its {@code _ack} input was declared and
	 * never read, so a value the consumer was not ready for was lost. Refused (decided
	 * 2026-10-19).
	 */
	String ERR_CONFIRM_UNSUPPORTED = "errConfirmUnsupported";

	/**
	 * A state variable's initial value that does not fit its type, or an array initialiser with more
	 * values than the array has elements: the value was silently truncated, or the
	 * simulator crashed and the Verilog wrote past the array.
	 */
	String ERR_INIT_VALUE_OUT_OF_RANGE = "errInitValueOutOfRange";

	/**
	 * An initial value (reset value, #266) on a port that is not a plain scalar bare `out`: an input,
	 * a push/stream port, a combinational output, an array or struct port.
	 */
	String ERR_PORT_INIT_KIND = "errPortInitKind";

	/**
	 * A reset value (#266) on a NETWORK port: the value is written by an inner task's port and the
	 * network port is only a connection, so it would be silently ignored. Put it on the task port.
	 */
	String ERR_PORT_INIT_ON_NETWORK = "errPortInitOnNetwork";

	/** The initial value of a bare output is not a compile-time constant (#266). */
	String ERR_PORT_INIT_CONST = "errPortInitConst";

	/**
	 * <code>= file("w1.hex")</code>: the file is missing, has a bad token or an @address, a value
	 * too wide for the element, a count different from the declared size, an unknown format or is
	 * given to something that is not a one-dimensional integer array.
	 */
	String ERR_FILE_INIT_NOT_FOUND = "errFileInitNotFound";
	String ERR_FILE_INIT_BAD_TOKEN = "errFileInitBadToken";
	String ERR_FILE_INIT_ADDRESS = "errFileInitAddress";
	String ERR_FILE_INIT_TOO_WIDE = "errFileInitTooWide";
	String ERR_FILE_INIT_COUNT = "errFileInitCount";
	String ERR_FILE_INIT_FORMAT = "errFileInitFormat";
	String ERR_FILE_INIT_TYPE = "errFileInitType";

	/**
	 * Arithmetic or a shift with a {@code bool} operand, e.g. {@code 1 - rowp}. Only
	 * {@link #ERR_OPERATOR_UNDEFINED}, a warning, before: the build went on and IR generation
	 * crashed on the untyped expression (NullPointerException, entity skipped). Its own code so it
	 * can block while a comparison such as {@code bool == 1} stays supported.
	 */
	String ERR_BOOL_ARITHMETIC = "errBoolArithmetic";

	/**
	 * A bit select or slice of a {@code bool}, e.g. {@code v[3]} or {@code v[7:0]}. Only a
	 * warning about the narrowing before it: the single bit crashed the HDL emitter, the slice was
	 * emitted as {@code (w != 0) & 8'hff}.
	 */
	String ERR_BOOL_BIT_SELECT = "errBoolBitSelect";

	/**
	 * A bit select whose index is not a compile-time constant, e.g. {@code v[i]} with a {@code for}
	 * index. A type-mismatch warning only, then the simulator, the Verilog and the VHDL
	 * all read (or wrote) a fixed bit: a popcount loop gave 0 for every input.
	 */
	String ERR_NON_CONSTANT_BIT_SELECT = "errNonConstantBitSelect";

	/**
	 * A {@code push} or {@code stream} input used as a value without {@code .read()}, e.g.
	 * {@code acc + x}. No diagnostic before: the simulator treated it as a read and
	 * waited for the input, while the generated Verilog used the data wires on every clock, valid or
	 * not -- the two disagreed on any gap in the input.
	 */
	String ERR_PORT_WITHOUT_READ = "errPortWithoutRead";

	/**
	 * A {@code combinational} task assigns one of its state variables: the generated
	 * process assigns it on some paths only, so it holds its value in a latch. Was an error without a
	 * code, hence only a warning. A state variable the task only reads (a constant table) is allowed.
	 */
	String ERR_COMBINATIONAL_STATE = "errCombinationalState";

	/**
	 * Redesign #4 (11-10): a `switch` whose selector is not a plain variable, that holds no `case`,
	 * or a `break` that would leave a case from inside a nested block. Blocking.
	 */
	String ERR_SWITCH = "errSwitch";

	/**
	 * Redesign #6 (11-10): a named connection (`dut.x.reads(src.y)`) whose port the instance does not
	 * have, that is already connected, or that lists more than one source. Blocking.
	 */
	String ERR_CONNECT_PORT = "errConnectPort";

	/**
	 * A {@code combinational} task with a {@code setup} function. An error without a
	 * code, hence only a warning: generate said Success! and the setup was dropped from the HDL.
	 */
	String ERR_COMBINATIONAL_SETUP = "errCombinationalSetup";

	/**
	 * A {@code combinational} task whose {@code loop} has cycle breaks, e.g. a {@code fence}
	 *. An error without a code, hence only a warning: generate
	 * said Success! for a task that cannot be one cycle.
	 */
	String ERR_COMBINATIONAL_CYCLE_BREAK = "errCombinationalCycleBreak";

	/**
	 * A port indexed wrongly: a scalar port used with an index ({@code a[0]}), an array
	 * port with no index or more than one, or a literal index past its last element. Errors without
	 * a code, hence only warnings: the lowering then crashed (entity skipped) or, for {@code W[0][1]},
	 * generate said Success!.
	 */
	String ERR_PORT_INDEX = "errPortIndex";

	/**
	 * A port function the port does not have: {@code .available()} on an output or a
	 * bare input, {@code .ready()} on an input or a non-{@code stream} output, or any port function
	 * given arguments ({@code a.read(3)}). Errors without a code, hence only warnings, then an
	 * IndexOutOfBoundsException in the transform and the entity skipped.
	 */
	String ERR_PORT_PROPERTY = "errPortProperty";

	/**
	 * {@code .write()} on something that is not a port, e.g. a state variable. An error
	 * without a code, hence only a warning, then a ClassCastException in the transform.
	 */
	String ERR_WRITE_NOT_PORT = "errWriteNotPort";

	/**
	 * A network connection between two instances in different clock domains with no synchronizer
	 *. An error without a code, hence only a warning: generate said Success! and the
	 * HDL wired the two domains together directly.
	 */
	String ERR_CLOCK_DOMAIN_CROSSING = "errClockDomainCrossing";

	/**
	 * A network INPUT read by instances in two different clocks, directly or through combinational
	 * logic. NOT in {@link BlockingIssueCodes} on purpose (decision pending), so it
	 * prints as a warning; add it there to make it blocking.
	 */
	String ERR_CLOCK_DOMAIN_INPUT_SPLIT = "errClockDomainInputSplit";

	/**
	 * A network OUTPUT port that nothing drives. An error without a code, hence only a
	 * warning: generate said Success! with the output floating. An unconnected INPUT of an instance
	 * is ERR_INPUT_UNCONNECTED / WARN_INPUT_UNCONNECTED_IN_TEST.
	 */
	String ERR_OUTPUT_UNCONNECTED = "errOutputUnconnected";

	/**
	 * An instance INPUT port nothing connects, in a DESIGN network (no `test:` property). Blocking
	 * (decision 11-11): every backend ties it to 0, which in a design is almost always a
	 * forgotten wire. Census s215t: 30 sites, all in test networks, so 0 refused.
	 */
	String ERR_INPUT_UNCONNECTED = "errInputUnconnected";

	/**
	 * An error that blocks (decision 11-28). An instance of a test network whose module would
	 * be named {@code <Test>_tb} -- an inline task or network called {@code tb} -- collides with the
	 * generated testbench top of the same name: generate said Success!, then iverilog refused the
	 * module instantiating itself and GHDL saw the entity declared twice.
	 */
	String ERR_INSTANCE_NAME_RESERVED = "errInstanceNameReserved";

	/** The same in a TEST network: a deliberate stub, reported as a warning that says it is tied to 0. */
	String WARN_INPUT_UNCONNECTED_IN_TEST = "warnInputUnconnectedInTest";

	/**
	 * A positional {@code reads()} whose argument port names are the reader's input names in another
	 * order (decision 11-19): `q.reads(s.b, s.a)` wires s.b to a and s.a to b. Legal --
	 * positional wiring stays the rule -- but almost surely a mistake, so a warning.
	 */
	String WARN_READS_NAMES_SWAPPED = "warnReadsNamesSwapped";

	/**
	 * A {@code push} network input reaches std.math.Multiply / Divide (directly or through one
	 * task). Those take a pair only every few clocks and have no input FIFO, a push has no ready: pairs
	 * sent while the built-in is busy are lost. Declare the input `in stream`.
	 */
	String WARN_PUSH_INTO_SLOW_BUILTIN = "warnPushIntoSlowBuiltin";

	/**
	 * A value-returning function not declared {@code const}: it has no compiled body,
	 * so a call to it crashed the transform and the entity was skipped. Was an error without a code.
	 */
	String ERR_FUNCTION_NOT_CONST = "errFunctionNotConst";

	/**
	 * {@code .length} on something that is not an array. An error without a code, hence
	 * only a warning, then a NullPointerException in the HDL emitter and the entity skipped.
	 */
	String ERR_LENGTH_NOT_ARRAY = "errLengthNotArray";

	/**
	 * A port assigned with {@code =} ({@code exec_ready = true;}) or an output port used as a value
	 *. Both were errors without a code, hence warnings; the only census sites
	 * (Intel-8088 eu/Execute.cg, 4 lines) became {@code .write()} in cores 079c1c4 with byte-identical
	 * HDL, so it blocks now.
	 */
	String ERR_PORT_ASSIGNED = "errPortAssigned";

	/**
	 * More ports given to {@code inst.writes(...)} than the instance has outputs. A marker
	 * without a code, hence only a warning: the extra ports were dropped, generate said Success!.
	 */
	String ERR_CONNECT_TOO_MANY_PORTS = "errConnectTooManyPorts";

	/**
	 * More ports given to {@code inst.reads(...)} than the instance has free inputs.
	 * Only a warning before: the extra ports were dropped. The 11 census sites were redundant lines on an
	 * input-less checker task, deleted in the cores with byte-identical HDL (11-11).
	 */
	String ERR_CONNECT_NO_MORE_PORTS = "errConnectNoMorePorts";

	/**
	 * {@code sizeof(v)} of a variable. sizeof gives the bits to represent a CONSTANT: the
	 * transform crashed on a variable ("value is not an int", no line, the task skipped). Blocking.
	 */
	String ERR_SIZEOF_NOT_CONST = "errSizeofNotConst";

	/**
	 * A const, state variable, port, local or parameter of a task named like an enum literal the
	 * task sees bare: the declaration shadows the literal, so {@code case GO:} on a
	 * {@code Mode} compared with {@code const int GO = 5}, not with {@code Mode.GO}, without a word.
	 * Legal, so a warning, at the declaration.
	 */
	String WARN_SHADOWS_ENUM_LITERAL = "warnShadowsEnumLiteral";

	/**
	 * A read of a push or stream input in the right operand of {@code &&} / {@code ||} or in a branch
	 * of {@code ?:}: it is not short-circuited, it always happens and waits for a value.
	 * Decided 12-09: the behaviour stays, a warning says so.
	 */
	String WARN_READ_NOT_SHORT_CIRCUITED = "warnReadNotShortCircuited";

	/**
	 * A `~` of a narrower variable or named constant next to a wider operand under {@code &},
	 * {@code +}, {@code -} or {@code *} (decision 12-10): unlike a `~` of literals it does
	 * not take the other operand's width, so {@code u5 y; (x & ~y) == 6} compares 5 bits and
	 * {@code x + ~y} adds 0x1E7. The behaviour stays, a warning says so and how to write it:
	 * {@code ~(u8) y}. The quick fix applies that cast.
	 */
	String WARN_NOT_OF_NARROWER = "warnNotOfNarrower";

	/** A {@code // cg-allow name} pragma without a reason after the colon. See {@link WarningAllow}. */
	String WARN_ALLOW_NO_REASON = "warnAllowNoReason";

	/** A {@code // cg-allow name: ...} pragma whose name is not a known warning. See {@link WarningAllow}. */
	String WARN_ALLOW_UNKNOWN_NAME = "warnAllowUnknownName";

	/** A {@code // cg-allow name: ...} pragma that silenced no warning. See {@link WarningAllow}. */
	@SuppressWarnings("PMD.ConstantsInInterface") // every issue code is a constant of this interface
	String WARN_ALLOW_UNUSED = "warnAllowUnused";
}
