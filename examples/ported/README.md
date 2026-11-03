# Ported cores

Thirteen well-known, permissively licensed Verilog cores re-implemented in C⏚. Each port is checked
against the ORIGINAL Verilog by co-simulation: the Verilog that this repository's compiler generates from
the `.cg` file and the original core are driven with the same stimulus in one Icarus Verilog test bench,
and their outputs are compared.

They show what ordinary C⏚ looks like for real interfaces (AXI4-Stream, Wishbone, UART, SPI, I2C, DVI)
and for fixed-point DSP (CORDIC, FFT, CIC, DDS), and how to check a C⏚ design against an existing one.

| Core | Original project | Licence | What it does | Equivalence method | Compared |
|------|------------------|---------|--------------|--------------------|----------|
| [AxisFifo](AxisFifo/) | [alexforencich/verilog-axis](https://github.com/alexforencich/verilog-axis) `axis_fifo` | MIT | 16-entry AXI4-Stream FIFO, 8-bit data with tlast and tuser | every output, every cycle | 29,483 cycles |
| [AxisArbMux](AxisArbMux/) | [alexforencich/verilog-axis](https://github.com/alexforencich/verilog-axis) `axis_arb_mux` | MIT | 4 AXI4-Stream inputs to 1 output, whole frames, round robin | every output, every cycle | 57,689 cycles |
| [AxisUpsizer](AxisUpsizer/) | [alexforencich/verilog-axis](https://github.com/alexforencich/verilog-axis) `axis_adapter` | MIT | AXI4-Stream width adapter, 8 to 32 bits with tkeep | every output, every cycle | 29,213 cycles |
| [WbRam](WbRam/) | [alexforencich/verilog-wishbone](https://github.com/alexforencich/verilog-wishbone) `wb_ram` | MIT | 64 x 32-bit Wishbone RAM with byte selects | every output, every cycle | 42,742 cycles |
| [AxisUartTx](AxisUartTx/) | [alexforencich/verilog-uart](https://github.com/alexforencich/verilog-uart) `uart_tx` | MIT | UART transmitter, AXI4-Stream byte input, run-time prescale | every output, every cycle | 116,844 cycles |
| [AxisUartRx](AxisUartRx/) | [alexforencich/verilog-uart](https://github.com/alexforencich/verilog-uart) `uart_rx` | MIT | UART receiver with frame and overrun errors | every output, every cycle | 134,980 cycles |
| [SpiMaster](SpiMaster/) | [nandland/spi-master](https://github.com/nandland/spi-master) `SPI_Master` | MIT | SPI master, one byte per transfer, all four SPI modes | every output, every cycle, 4 configurations | 401,396 cycles |
| [I2cMaster](I2cMaster/) | [no2fpga/no2misc](https://github.com/no2fpga/no2misc) `i2c_master` | CERN-OHL-P-2.0 | I2C master with START, STOP, WRITE and READ byte commands | every output, every cycle (unreset original registers masked until loaded) | 336,852 cycles |
| [TmdsEncoder](TmdsEncoder/) | [projf/projf-explore](https://github.com/projf/projf-explore) `tmds_encoder_dvi` | MIT | DVI TMDS encoder, 8-bit data or 2-bit control to a 10-bit symbol | every output, every cycle | 159,403 cycles |
| [CordicRotate](CordicRotate/) | [GGChe/cordic](https://github.com/GGChe/cordic) `cordic` + `atan_lut` | MIT | iterative CORDIC in rotation mode, 16 iterations | per transaction, bit-exact | 6,040 transactions |
| [Fft64](Fft64/) | [nanamake/r22sdf](https://github.com/nanamake/r22sdf) `FFT64` | MIT | 64-point complex FFT, 16-bit fixed point, radix-2² | per frame, every output bit-exact | 400 frames (25,600 outputs) |
| [CicDecimator](CicDecimator/) | [alexforencich/verilog-dsp](https://github.com/alexforencich/verilog-dsp) `cic_decimator` | MIT | 3-stage CIC decimator, run-time rate 1 to 8 | per output transaction, bit-exact, all 16 rate values | 2,608 outputs |
| [SineDds](SineDds/) | [alexforencich/verilog-dsp](https://github.com/alexforencich/verilog-dsp) `sine_dds` | MIT | fixed-frequency quadrature sine/cosine NCO | per sample, bit-exact, 3 configurations | 60,000 samples |

"Every output, every cycle" means the two designs run in lock step and every output port is compared on
every clock cycle, apart from the first cycle or two after reset where `ORIGIN.md` documents a difference
(the ports use the compiler's asynchronous active-low `reset_n`; most originals use a synchronous
active-high reset). The DSP cores are compared per transaction because their handshakes differ from the
originals' (for example the FFT port computes a buffered frame in place instead of streaming through a
pipeline); every value they produce is compared, in order. The stimulus mixes the original projects' own
test cases where they have them, directed corner cases, random legal traffic with back-pressure, and
random inputs with resets.

Each core's folder holds:

- `<Core>.cg`: the design, followed by its own small C⏚ test bench (a `network` named `<Core>_test` or similar).
- `spec.md`: what the design does, its interface and behaviour.
- `ORIGIN.md`: the original repository, commit, files, licence and copyright, the configuration chosen
  (parameters fixed by the port) and every known difference from the original.
- `LICENSE.original`: the original project's licence text, copied from the pinned commit.
- `equiv/`: the wrapper test bench (`tb_*.v`) and `run.sh`.

The `.cg` files are under MPL-2.0 like the rest of this repository. Each carries the original's copyright
line and licence in its header, as those licences ask of a derived work. The original Verilog is not copied
into this repository: `run.sh` fetches it.

## Run an equivalence check

Requirements: Java 17 or later, [Icarus Verilog](https://steveicarus.github.io/iverilog/) (tested with 12.0),
git, network access to GitHub, and the compiler jar built from this repository (see the top-level
[README](../../README.md#build-from-source)).

```bash
examples/ported/AxisFifo/equiv/run.sh
```

`run.sh`:

1. fetches the original project at the pinned commit into a temporary directory (or uses
   `ORIGINAL_SRC=<dir>`, a checkout you already have);
2. generates Verilog from the `.cg` file with the jar, in a fresh temporary project;
3. compiles the wrapper test bench, the original sources and the generated Verilog with Icarus Verilog
   and runs the simulation;
4. prints a summary and `EQUIV PASS` (exit 0), or the first mismatches and `EQUIV FAIL` (exit 1).

Environment variables:

| Variable | Meaning | Default |
|----------|---------|---------|
| `CG_JAR` | the compiler jar | `releng/lsp-server/target/cg-language-server.jar` |
| `JAVA` | the Java binary | `java` |
| `IVERILOG`, `VVP` | the Icarus Verilog binaries | `iverilog`, `vvp` |
| `ORIGINAL_SRC` | a local checkout of the original at the pinned commit | fetched with git |
| `CG` | check another copy of the design, for example one you changed | `<Core>/<Core>.cg` |
| `KEEP` | keep the temporary directory (generated Verilog, logs) | removed |

To see that a bench detects a difference, change one operator in a copy of a design and pass it with `CG`:

```bash
sed 's/if (cyc \&\& stb \&\& !ackReg) {/if (cyc \&\& stb) {/' examples/ported/WbRam/WbRam.cg > /tmp/WbRam.cg
CG=/tmp/WbRam.cg examples/ported/WbRam/equiv/run.sh     # prints MISMATCH lines and EQUIV FAIL
```

[VERIFY.md](VERIFY.md) records one such run of every core, with a changed copy of each design.

The original sources are only compiled and simulated by Icarus Verilog; `run.sh` executes nothing from
the fetched repository. Some originals are SystemVerilog (`.sv`); iverilog 12 prints
`sorry: constant selects in always_* processes` for them, which only widens a sensitivity list, and
`run.sh` hides that line.

## Generating a core

```bash
java -jar releng/lsp-server/target/cg-language-server.jar generate examples/ported/SpiMaster/SpiMaster.cg --output "$PWD/out"
```

This writes the Verilog of the design and of the modules of its C⏚ test bench under
`out/verilog-gen/examples/ported/spimaster/`, and a Verilog test bench for the C⏚ test under
`out/testbench/`. (A relative `--output` is resolved against the project of the `.cg` file, so give an
absolute path.) This open compiler has no simulator of its own; the generated test bench runs in Icarus
Verilog:

```bash
GEN=out/verilog-gen/examples/ported/spimaster
STD=fragments/com.neosyn.ide.libraries/lib/verilog/src/std
iverilog -g2012 -o spimaster.vvp -I $GEN -y $GEN -y $STD/lib -y $STD/mem -y $STD/fifo \
    out/testbench/examples/ported/spimaster/SpiMaster_test.tb.v
vvp -n spimaster.vvp     # prints a [check] line per assertion that passed, then [terminate]
```

The generated test bench also writes a waveform, `SpiMaster_test.vcd`, in the current directory.

A failing assertion prints `Assertion failed:` with the `.cg` line and stops the simulation. The C⏚
test benches are small self-checks of each design; the equivalence check above is the comparison with
the original.

## Notes

- A port fixes the original's parameters to one configuration (listed in `ORIGIN.md`). Where a parameter
  stays a C⏚ generic (SpiMaster, SineDds), the configurations checked are the instances of the C⏚ test
  bench, each against the original with the same parameters.
- A few ports are written around current compiler limitations (a run-time bit select, an early `return`
  in a `const` function, a signed compare of a narrowed value, a masked bit merge). `ORIGIN.md` and a
  comment in the `.cg` say where.
