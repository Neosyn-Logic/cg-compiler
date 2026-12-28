# Changelog

All notable changes to the open-source C⏚ Verilog compiler.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/). From 3.5.1 the
version is the one of the Neosyn C⏚ release the compiler comes from: `cg-language-server.jar
--version` reports the same number as the commercial distribution's compiler.

## [Unreleased]

## [3.7.1] - 2026-12-28 — "Steady"

Brings the compiler up to date with the Neosyn C⏚ 3.7.1 release. Editing while the language server generates is now
safe. The Verilog that the command line writes is unchanged.

### Fixed

- **Language server: an edit made while Verilog is generated can no longer change the result.** It could make the run
  fail with compile errors that do not exist, leave the server failing until it was restarted, or report success with
  some files missing. **If you generated from an editor while typing, generate again.** The requests of an editor now
  work on the documents as they were when they arrived.
- **Language server: closing and reopening a file gives the right warnings and errors.** After a test bench or a network
  was deleted, renamed or moved, a task could lose a warning or keep an error that was no longer true.
- **Naming a variable of another instance (`c.count`) is one clear error.** Only the ports of another instance can be
  used. Before, it gave "Unresolved reference" late in the build, or "Internal compiler error". The `cg-allow` name
  `crossInstanceStateAccess`, which never silenced anything, is gone.

## [3.7.0] - 2026-12-28 — "Faithful"

Brings the compiler up to date with the Neosyn C⏚ 3.7.0 release. It fixes three cases where 3.6.0 and older
generate wrong hardware with no message, and makes the generated Verilog much easier to read. **We advise every
user to update and regenerate their Verilog.** The main changes are below.

### Check your designs

**Wrong hardware in 3.6.0, now fixed.** Regenerate a design that does one of these:

- It updates a struct state variable and sends the whole struct in the same clock (`s.x = n; out.write(s);`): the
  values went out one step late.
- It compares a signed value with an unsigned one, or with a constant that does not fit the signed type
  (`i4 w; w < 8`): one side was read with the wrong sign.
- It stores a signed value that wrapped, and that the compiler knows at compile time, in a wider variable
  (`i8 g = 127; g++;` stored in an `i32`): it gave 128 instead of -128.

**Same source, different result, on purpose:**

- `x == -1` on an unsigned `x` is now always false, because the two numbers are compared. Write `0xFF` in the width
  of `x`, or `~0`. To get the same result from older versions too, write `0xFF`.
- `~` of a narrower value stored in a wider variable widens first, then inverts, as in C, also inside `?:`: with a
  `u8 m` of 255, `u16 q = c ? ~m : 1;` gives 65280.
- `~` of a literal, of an expression of literals, or a negative literal under `&`, `|` or `^`, takes the width of
  the value next to it: with `u8 x`, `(x & ~030) == 6` no longer matches 0xFE.

**Now an error:** copying or comparing a whole array (`b = a;`), a bit range outside its variable, and a ring of
`stream` links that would hang in hardware.

### Added

- **Reset value of a bare output**: `out bool txd = true;` holds that value from reset until the first write.
- **Constant arrays from a file**: `i32 data[25088] = file("w1.hex");` in a `bundle`; the file is read when the
  design is checked and copied next to the generated `.v` for `$readmemh`.
- **`// cg-allow <name>: <reason>`** silences one warning in one place. It works on every warning, never on an error,
  and one that silences nothing is reported.
- **New warnings**: a compare the type can never (or always) satisfy (`u4 i; i < 16`), an unsigned value cast to a
  wider signed type inside arithmetic, a port read in the right side of `&&` / `||` or in a branch of `?:`, a `~` of
  a narrower variable next to a wider operand, a `test:` value that does not fit its port, a `push` input that the
  task cannot read every cycle or that feeds `std.math.Multiply` / `Divide`, a variable or constant that hides an
  enum literal.
- **Design-quality hints**: a multiply too wide for one DSP, an array that becomes flip-flops instead of a RAM, a
  long adder chain made by an unrolled loop.
- **Language server**: signature help on function calls; a same-cycle request and reply is shown on the `read` line,
  with a quick fix.
- **Command line**: `--version` also lists the language features of the jar.
- Trailing comma in an array initializer.

### Fixed — generated Verilog that computed the wrong result

- A whole struct read in the clock that wrote it could send the values from before the write; a struct read from a
  port and kept across a clock step was read from the port again.
- A signed value the compiler knows at compile time now keeps its sign (wrapped sums and shifts, narrowing casts,
  `-g` of -128).
- Compares between signed and unsigned values compare the two numbers.
- A variable assigned a `~`, and a constant built with `~` of a literal, read the same value everywhere.
- A function called twice in one cycle ran only once.
- A `return` inside a loop that stays a loop did not leave the function.
- A narrow value under `-` or `~`, a `const` function reading a variable assigned earlier in the same clock, a
  stream input whose read condition reads a state array, and some casts folded to a constant.
- A bit-range assignment (`w[7:4] = v;`) changes only those bits.
- A test bench with a `setup()` starts its input vectors when `setup()` is done.

### Fixed — refusals, crashes and messages

- A task that writes a `stream` request and reads the answer in a later clock step is no longer refused. Every ring
  that does hang, also two rings through one task, is refused, and so is a same-cycle request to
  `std.math.Multiply` / `Divide`.
- `++`, `--`, `+=` and the other compound assignments work on a struct field, and a `const` function can read a
  struct state variable.
- A `bool` initialised with `0` or `1` no longer crashes `generate`.
- Ports and names that collide with a testbench or state name, or with a VHDL-2008 reserved word, are renamed.
- A `test:` block that checks no output now ends with a failure and says so; a test that waits forever for an output
  stops with a message naming the port.
- `generate-ir <folder>` checks types like a single file; `generate --top` no longer keeps a file because a comment
  names it.

### Changed — generated Verilog

The Verilog reads much closer to hand-written RTL: fewer temporaries (the names of your variables are kept), `case`
for an `if` / `else if` chain on one variable, `? :` kept as in the source, concatenations instead of shifts and
ORs, plain constant array indexes, fewer parentheses, and comments that point at your source lines. Apart from the
fixes above, what it computes does not change, but the text of most files does.

## [3.6.0] - 2026-12-06

Brings the compiler up to date with the Neosyn C⏚ 3.6.0 release (and 3.5.2 and 3.5.3 before it).
Every change since 3.5.1 that concerns the language, the generated Verilog, the command line or the
language server is in this release; the main ones are below.

### Changed — designs that may need an edit (breaking)

- **Type errors stop the build.** `bool == u2` (or `b == 1` on a `bool`) is an error: write `b`,
  `!b` or `(x != 0)`. Storing a value declared wider than its target (`u8 t = w` with a `u16 w`) is
  an error that spells out the cast, `(u8) w`. Arithmetic still wraps at the target width, as in
  hardware: `c = c + 1` on a `u8` is unchanged.
- **An instance input left unconnected is an error in a design** (it was tied to 0 without a word).
  The message names the instance and shows the `.reads(...)` to add. In a test network it stays a
  warning.
- **A `push` or `stream` input used by its bare name, never `.read()`**, is an error: the Verilog
  ignored its `valid` and added whatever was on the wires.
- **A bit select with a run-time index** (`v[i]` with a loop index) is an error; the message shows the
  mask-and-shift fix. Constant indexes are unchanged. **A constant array index past the end**
  (`arr[4]` on `u8 arr[4]`) is an error; it read `arr[0]`.
- **An instance with several clocks** in a network with more clocks, and no `clocks` property, is an
  error that shows the `clocks: { ... }` to write (a dual-clock RAM could end up on the wrong clock).
  Too few network clocks, or an unknown clock name, also stop the build.
- **Two tasks that ask and answer each other in the same cycle** over held stream links (a
  combinational `ready` loop that never runs in a simulator and that synthesis rejects) are refused,
  with the line to add `fence;` after. Request and reply on bare ports are still accepted.
- **More mistakes stop the build** instead of warning: a name declared twice, a second `properties`
  block, a port connected twice, `write()` on an input or `read()` on an output, a bare enum literal
  two enums declare, a `const` with no value, too many type arguments, `idle(n)` with a run-time `n`,
  a test instance whose module would be named `<Test>_tb`, a clock-domain crossing through a
  combinational task, and about 20 errors that used to print as warnings.
- **A project with a `src/` folder compiles only the files inside `src/`** (stale copies under
  `build/` gave duplicate definitions). A project marked by `.project` is compiled whole, as before.
- **`generate --output` with a relative folder writes under the current directory**, like other
  command-line tools; it used to write under the project folder.
- **A failed `assert` ends a generated testbench with `$fatal(1)`**, not `$stop`, so `vvp -n` exits 1
  and a script that checks the exit status sees the failure.

### Added

- **`switch` / `case`.** A case never falls through (as in a Verilog `case`); `break;` is optional and
  stacked labels share one body.
- **C habits**: one-statement bodies without braces (`if (v > 100) v = 100;`), `};` after an `enum` or
  `struct`, a trailing `,` in an enum, a `u` suffix on an integer.
- **The `package` line is optional**: a file joins the package of its folder, or the one its path
  below `src/` gives. File-scope `const`, `typedef`, `struct` and `enum` may come in any order.
- **`=` writes a bare output** (`sum = acc;` is `sum.write(acc);`). `in`, `out`, `sync`, `ack` and
  `ready` may be used as names.
- **Named per-port wiring** in a network, and **`terminate:` can wait for several monitors**
  (`a.done && b.done`). A bundle's enum literals can be written bare through `import Bundle.*`.
- **A timing constraints file beside each design top**: `<Top>.sdc` (`<Top>.xdc` with
  `--target-vendor amd`), one `create_clock` per clock port, periods from `--clock-period
  <clock>=<ns>`. Each crossing through `std.lib.SynchronizerFF`, `std.lib.SynchronizerMux` or
  `std.fifo.AsynchronousFIFO` gets a `set_max_delay -datapath_only` (active in the `.xdc`, commented
  out in the `.sdc`).
- **`--target-vendor generic|amd|intel|lattice`**: with a vendor, each design root gets a reset release
  synchronizer per clock domain (asynchronous assertion, synchronous release). `generic` keeps the
  previous Verilog.
- **Asserts for a formal tool**: each `assert` is also an immediate `assert (...)` inside
  `` `ifdef FORMAL `` (SymbiYosys `read -formal`); simulation and synthesis are unchanged.
- **`--timeout <minutes>`** on `generate`, `generate-ir`, `fsm` and `graph`, and `<command> --help`
  for one command's options. An unknown flag is reported instead of ignored.
- **`generate` ends with a note** when the Verilog needs something from the tool that reads it (the
  `-I` folders of the constants files it `` `include ``s), and lists every file it writes.
- **Warnings** for a port named with an HDL keyword, a file whose `package` differs from its folder
  under `src/`, an unsigned subtraction that can go below 0, a bare port read twice in one pass of
  `loop()`, a positional `reads()` in another order than the reader's ports, a `push` input that can
  be missed, a `fence;` that does nothing, and a built-in's port joined to a port of another width.
- **Messages that show the fix**: a port method that does not exist suggests the nearest one,
  `if (v = 2)`, `module X {`, `...` written in place of code, a statement directly in a task body, a
  missing `,` in an array initialiser (one error naming every place).
- **Language server**: completion after a `.` lists the members of what is left of it (ports and their
  methods, struct fields, enum literals), as snippets; the editor no longer shows errors in files the
  build does not compile; every command waits for the build in progress.
- **`examples/ported/`**: 13 well-known open-source cores re-implemented in C⏚, each checked against
  the original.

### Fixed — generated Verilog that computed the wrong result

- A narrowed signed value compared as unsigned (`b[4 : 0] < 5'sh0` was never true); a signed `>>>`
  inside a larger sum shifted logically; an assignment to a narrower local did not wrap; `~` of a
  constant local was one bit wide.
- An early `return` in a function did not leave it; a function called inside an `if` or a loop could be
  skipped; a call right after an `if` holding a `fence;` on some paths took the previous argument.
- A port write after a multi-state `if` was lost; a local lost its value across a conditional `fence`;
  a value read inside a nested `if` could be lost; an `if` was tested after its own branch had run; a
  `while` with a `break` read the wrong items from a stream.
- A stream read gated by a bare input could take the same value twice; a design's own stream ports lost
  data under back-pressure; `out.ready` on a stream output deadlocked; a task that never reads its
  stream input left `ready` unknown; a `stream` input's `ready` did not wait for every output its
  action writes.
- A decision that read an array element written earlier in the same cycle saw the old value; a state
  variable set through a cast started at 0; a struct or array port passed to a positional `.reads(...)`
  was connected to the wrong ports; a task whose outputs come at different rates failed its own `test:`
  vectors.
- With a target vendor, a sub-design spanning several clock domains left its reset unsynchronized.

### Fixed — Verilog that did not compile, crashes and messages

- A `/*` or `*/` in a source comment ended the generated header comment; a function named with a
  Verilog keyword broke the module; a test instance named `tb` did not elaborate.
- `&& false` in a condition, `sizeof` of a variable, an instance `reset:` given as a string and a
  stream read guarded by a state test crashed `generate`; a broken file no longer hides its syntax
  errors behind a crash, and a check that could not finish is an error instead of a warning followed
  by "Success!".
- A function may assign its own parameter again (3.5.1 refused it; the assignment changes the local
  copy). An enum declared in a network resolves in its inline tasks.
- `generate` and `generate-ir` on a folder of projects build each project into its own output; loose
  files beside a project, a project reached through a symbolic link and a project inside a hidden folder
  are handled; each compiler error is printed once.

### Improved — smaller and faster generated Verilog

- Fewer duplicated branches: `if (x.available()) { ... x.read() ... }`, an `if` that only writes
  `push` outputs or only touches bare ports, and an `if` the action's guard already decides no longer
  multiply the HDL. Code that can never run is not printed.
- More arrays become RAM: one read after its write in the same cycle, one written on both arms of an
  `if`, one read at a constant index. A read keeps the write-port bypass only where a write can be
  pending.
- A loop re-entered from its own end no longer spends a clock on its initialisation; a task waiting on
  a stream output keeps taking its inputs; a task that writes a stream straight to another task makes
  less logic; a signed 16x16 multiply widened to 32 bits maps to one DSP again.
- A state the task ends in says `// done` instead of an empty `begin end`; `print` shows integers in
  signed decimal at their declared width.

### Changed

- **The standard library's terms say what this repository promises.** Its files said they could
  not be used without a commercial licence. They are now free to use, including commercially, as
  part of designs generated by the C⏚ compiler -- this one or the commercial distribution -- and
  are still © Neosyn and not MPL-2.0 (see NOTICE). The code is unchanged.

### Removed

- **Test fixtures that were not ours to publish.** `tests/com/neosyn/test/bytecode/` (70 `.cg`
  files) drove Neosyn's simulator, which this repository does not contain, so nothing here ran
  them; 11 of them, and `pass/FileScope.cg`, carried a proprietary header that contradicts this
  repository's MPL-2.0. No test or CI step used any of them.

### Standard library

Regenerated from the 3.6.0 library, in the same non-readable form, and checked equivalent to its
source by co-simulation as before. `std.fifo.AsynchronousFIFO` is the textbook dual-clock FIFO (it
could hang, lose a value or repeat one) on a simple dual-port RAM. `std.fifo.SynchronousFIFO` runs
faster when deep (its flags come from registers; same behaviour, cycle for cycle).
`std.lib.SynchronizerMux` no longer loses values when the destination clock is slower, and defaults
to its declared 16 bits. `std.lib.SynchronizerFF` marks its flip-flops `ASYNC_REG`. `std.math.Divide`
reaches about twice the clock for 3 more clocks per quotient. `std.mem.DualPortRAM` elaborates at its
default size.

## [3.5.1] - 2026-10-29

Brings the compiler up to date with the Neosyn C⏚ 3.5.1 release. Every change between 2.6.9 and
3.5.1 that concerns the language or the generated Verilog is in this release; the main ones are
below.

### Changed — designs that may need an edit (breaking)

- **A one-bit integer is an error.** `u1`, `i1`, `uint<1>`, `int<1>` -- any spelling with a literal
  width of 1 -- stops `generate`. Use `bool`. A width set by a generic parameter is still accepted.
- **`confirm` ports (and the old `sync ack`) are refused.** The generated Verilog declared the
  acknowledge input and never read it, so a value the consumer was not ready for was lost. Use
  `stream`.
- **Arithmetic on a `bool` is an error** (`1 - flag`, `flag + 1`, also inside an array index).
  Write `flag ? 1 : 0`. Comparing a `bool` with a number is unchanged.
- **A `combinational` task that assigns one of its own variables is an error.** The variable was
  held in a latch. Remove `combinational` to make it a register, or compute it from the inputs every
  cycle. A table the task only reads is still accepted.
- **An initial value that does not fit its variable is an error** (`u2 w = 50;` was stored as 2),
  and **assigning to a `const`** or to a function parameter is an error, not a warning.
- **An early `return;` in `loop()` or `setup()` that skips statements is an error.**
- **Two entities with the same name** -- in two packages, or the same package in two files -- stop
  the build, and the message names the other file.
- **`generate` on a directory** fails if any source under it has a compile error, and no longer
  compiles neighbouring projects.
- **A declaration at the top of a file is private to that file**, as documented.

### Added

- **`framed` streams** carry a frame boundary: `in framed u8 din;` / `out framed u8 dout;`,
  `dout.write(v, isLast)`, and `din.last` read in the same cycle as `din.read()` (AXI-Stream
  `TLAST`).
- **Range bit-slices** `v[high:low]` and **array ports** `in u8 W[4]`.
- **`generate --top <entity>`** emits only that entity, what it uses, and its testbench.
- **`std.math.Divide` and `std.math.Multiply`**: a divider (sequential, or `use_hard = 1` for a
  native one) and a registered multiplier, both `stream`. A `/` or `%` by a power-of-two or other
  constant compiles; by a variable it still needs `Divide`.
- **`std.fifo.SynchronousFIFO` has an `almost_full` output.**
- **A generated FSM with spare encodings has a safe state**: an unused state code returns to the
  initial state.
- **The generated Verilog is meant to be read**: one port per line, temporaries named after what
  they hold, a header that takes its author and copyright from the source and nothing from the
  machine, no constant `if`s or empty blocks.
- **Generated `assert`s say when they run.** A failing one prints the source text, the file and
  line, and the value of each side of a comparison; a passing one prints `[check] ... first passed
  at <time>` once, so a run whose asserts never executed no longer looks like a pass.
- **Warnings** for a sum or product that wraps before it is used, a `combinational` task that
  forwards a stream input without checking it, `sync` ports, and a misused `din.last`.

### Fixed — generated Verilog that computed the wrong result

- A multi-dimensional array whose inner size is not a power of two (`u8 a[3][5]`) addressed the
  wrong element.
- The `else` of an `if` whose first branch reads a port ran even when the condition held.
- A stream output could lose a value when its consumer was not ready; a stream link through a
  network boundary lost its handshake; `p.write(x); p.write(q.read())` took `q`'s value a cycle
  early.
- `std.fifo.SynchronousFIFO` now holds its output until it is read (first-word fall-through).
- A task that paused inside its read block could stop for good; an `if` after a pause that only
  some paths take was dropped; a port read inside a cast in a constant `for` loop was not waited
  for.
- A signed value with its high bit set was miscompiled by a constant division (a Verilog
  concatenation is always unsigned).
- A local variable written one bit at a time read as undefined; combinational temporaries inferred
  latches; an input a network left unconnected floated.
- An `assert` passed when its condition was unknown (X), and an `assert` inside a guarded branch ran
  every cycle.
- `generate .` built different hardware from `generate <full path>`.

### Fixed — Verilog that did not compile, crashes and messages

- A port named with a Verilog keyword, a state variable named like a handshake signal, and two
  entities with the same name in different packages produced Verilog that did not compile.
- A source with an error is reported by the front end, with its file and line, and no longer
  followed by an internal crash. Only the first error is reported on a line the parser could not
  read.
- Common mistakes name their fix: `switch`, do-while, C-style generic brackets `task D[int W : 32]`,
  `new T<>()`, a Java-style literal suffix `100L`, an `import` after `properties`.
- Generated output contains only the standard-library files the design uses.

### Standard library

The standard-library Verilog (FIFOs, RAMs, synchronizers, DDR mux/demux, `Divide`, `Multiply`) is
© Neosyn and ships in this repository in a non-readable form that keeps every module's name,
parameters and ports. This release regenerates it from the 3.5.1 library, which fixes the FIFO
behaviour above and adds `almost_full`; each module was checked equivalent to its source by
co-simulation (two parameter sets, 4,000 random cycles, every output compared bit for bit).

## [2.6.9] - 2026-06-29

First tagged release of the open-source compiler.
