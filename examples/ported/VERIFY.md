# Verification record

Every core in this folder was checked with the open compiler built from this repository, without any
licence file (each run had an empty `HOME`) and without any developer variable set.

- Compiler: `cg-language-server.jar`, `--version` prints `Neosyn C⏚ Language Server v3.5.1`, built from
  commit `d8eb0e7` of this repository (`cd releng && mvn clean install -DskipTests`, then
  `cd lsp-server && mvn clean package`), JDK 21 (OpenJDK 21.0.12.1), Maven 3.9.14.
- Simulator: Icarus Verilog 12.0 (stable).
- Date: 2026-11-03.

For each core:

1. `examples/ported/<Core>/equiv/run.sh` with no other setting: it fetched the original at the pinned
   commit from GitHub, generated the `.cg`, and printed `EQUIV PASS`.
2. The same `run.sh` with `CG=<a copy of the .cg with one change>`: it printed `EQUIV FAIL`, which shows
   that the bench detects a difference from the original. The change made is listed under each core.
3. `generate` of the `.cg`, then its generated C⏚ test bench (`out/testbench/.../*.tb.v`) run in Icarus
   Verilog as described in [README.md](README.md#generating-a-core): no assertion failed and the test
   bench reached its `terminate` condition.

| Core | `run.sh` | Changed copy | C⏚ test bench |
|------|----------|--------------|---------------|
| [AxisFifo](AxisFifo/) | EQUIV PASS | EQUIV FAIL | passed, 553 assertion sites |
| [AxisArbMux](AxisArbMux/) | EQUIV PASS | EQUIV FAIL | passed, 200 assertion sites |
| [AxisUpsizer](AxisUpsizer/) | EQUIV PASS | EQUIV FAIL | passed, 240 assertion sites |
| [WbRam](WbRam/) | EQUIV PASS | EQUIV FAIL | passed, 58 assertion sites |
| [AxisUartTx](AxisUartTx/) | EQUIV PASS | EQUIV FAIL | passed, 6 assertion sites |
| [AxisUartRx](AxisUartRx/) | EQUIV PASS | EQUIV FAIL | passed, 10 assertion sites |
| [SpiMaster](SpiMaster/) | EQUIV PASS | EQUIV FAIL | passed, 24 assertion sites |
| [I2cMaster](I2cMaster/) | EQUIV PASS | EQUIV FAIL | passed, 11 assertion sites |
| [TmdsEncoder](TmdsEncoder/) | EQUIV PASS | EQUIV FAIL | passed, 11 assertion sites |
| [CordicRotate](CordicRotate/) | EQUIV PASS | EQUIV FAIL | passed, 3 assertion sites |
| [Fft64](Fft64/) | EQUIV PASS | EQUIV FAIL | passed, 2 assertion sites |
| [CicDecimator](CicDecimator/) | EQUIV PASS | EQUIV FAIL | passed, 1 assertion sites |
| [SineDds](SineDds/) | EQUIV PASS | EQUIV FAIL | passed, 6 assertion sites |

The `run.sh` summary lines below are the test benches' own output (`cycles compared`, transactions or
frames compared, mismatches). The changed copies were run with `ORIGINAL_SRC` pointing at a checkout of
the same pinned commit. The C⏚ test bench column counts the assertion sites that reported a pass.

## Per core

### AxisFifo

```
$ examples/ported/AxisFifo/equiv/run.sh
cycles_compared=29483 mismatches=0 legal_in_beats=13150 (all) out_beats=13136 scoreboard_errors=0
EQUIV PASS
```

Changed copy: `if (mr || !(valid0 && valid1)) {` replaced by `if (mr || !valid0) {`.

```
$ CG=AxisFifo-changed.cg examples/ported/AxisFifo/equiv/run.sh
cycles_compared=29483 mismatches=738 legal_in_beats=13150 (all) out_beats=13136 scoreboard_errors=0
EQUIV FAIL
```

### AxisArbMux

```
$ examples/ported/AxisArbMux/equiv/run.sh
cycles_compared=57689 mismatches=0 legal_in_beats=22783 (all) out_beats=22778 scoreboard_errors=0
EQUIV PASS
```

Changed copy: `maskN = aboveMask(idx);` replaced by `maskN = 0;`.

```
$ CG=AxisArbMux-changed.cg examples/ported/AxisArbMux/equiv/run.sh
cycles_compared=57689 mismatches=22527 legal_in_beats=22783 (all) out_beats=22778 scoreboard_errors=0
EQUIV FAIL
```

### AxisUpsizer

```
$ examples/ported/AxisUpsizer/equiv/run.sh
cycles_compared=29213 mismatches=0 legal_in_beats=12495 (all) out_beats=5739 scoreboard_errors=0
EQUIV PASS
```

Changed copy: `if (bl || seg == 3) {` replaced by `if (seg == 3) {`.

```
$ CG=AxisUpsizer-changed.cg examples/ported/AxisUpsizer/equiv/run.sh
cycles_compared=29213 mismatches=24413 legal_in_beats=12495 (all) out_beats=5739 scoreboard_errors=0
EQUIV FAIL
```

### WbRam

```
$ examples/ported/WbRam/equiv/run.sh
cycles_compared=42742 mismatches=0 accesses=5135 readback_errors=0
EQUIV PASS
```

Changed copy: `if (cyc && stb && !ackReg) {` replaced by `if (cyc && stb) {`.

```
$ CG=WbRam-changed.cg examples/ported/WbRam/equiv/run.sh
cycles_compared=42742 mismatches=21208 accesses=5135 readback_errors=0
EQUIV FAIL
```

### AxisUartTx

```
$ examples/ported/AxisUartTx/equiv/run.sh
cycles compared: 116844  handshakes: 622  frames started: 736  mismatches: 0
EQUIV PASS
```

Changed copy: `pre = period;` replaced by `pre = (u19) (period - 1);`.

```
$ CG=AxisUartTx-changed.cg examples/ported/AxisUartTx/equiv/run.sh
cycles compared: 116844  handshakes: 622  frames started: 736  mismatches: 51066
EQUIV FAIL
```

### AxisUartRx

```
$ examples/ported/AxisUartRx/equiv/run.sh
cycles compared: 134980  bytes taken: 616  frame errors: 306  overruns: 12  mismatches: 0
EQUIV PASS
```

Changed copy: `overrun_r = had;` replaced by `overrun_r = false;`.

```
$ CG=AxisUartRx-changed.cg examples/ported/AxisUartRx/equiv/run.sh
cycles compared: 134980  bytes taken: 616  frame errors: 306  overruns: 12  mismatches: 12
EQUIV FAIL
```

### SpiMaster

```
$ examples/ported/SpiMaster/equiv/run.sh
cycles compared: 401396 (4 configurations summed)  bytes received: 7160  resets: 18  mismatches: 0
EQUIV PASS
```

Changed copy: `edges = 16;` replaced by `edges = 14;`.

```
$ CG=SpiMaster-changed.cg examples/ported/SpiMaster/equiv/run.sh
cycles compared: 401396 (4 configurations summed)  bytes received: 7160  resets: 18  mismatches: 255241
EQUIV FAIL
```

### I2cMaster

```
$ examples/ported/I2cMaster/equiv/run.sh
cycles compared: 336852  commands (protocol phase): 1513  resets: 8  mismatches: 0
EQUIV PASS
```

Changed copy: `(dr << 1) | (sda ? (u9) 1 : (u9) 0)` replaced by `(dr << 1) | (sda ? (u9) 0 : (u9) 1)`.

```
$ CG=I2cMaster-changed.cg examples/ported/I2cMaster/equiv/run.sh
cycles compared: 336852  commands (protocol phase): 1513  resets: 8  mismatches: 271007
EQUIV FAIL
```

### TmdsEncoder

```
$ examples/ported/TmdsEncoder/equiv/run.sh
cycles compared: 159403  data symbols: 136032  resets: 9  mismatches: 0
EQUIV PASS
```

Changed copy: `else if (c == 2) { sym = 0x154; }` replaced by `else if (c == 2) { sym = 0x2AB; }`.

```
$ CG=TmdsEncoder-changed.cg examples/ported/TmdsEncoder/equiv/run.sh
cycles compared: 159403  data symbols: 136032  resets: 9  mismatches: 6144
EQUIV FAIL
```

### CordicRotate

```
$ examples/ported/CordicRotate/equiv/run.sh
PASS: 6040 transactions bit-exact on all three outputs (40 corner + 6000 random)
EQUIV PASS
```

Changed copy: `zc = (int<22>) (zc - 2097152);` replaced by `zc = (int<22>) (zc - 2097151);`.

```
$ CG=CordicRotate-changed.cg examples/ported/CordicRotate/equiv/run.sh
FAIL: 58 of 6040 transactions differ
EQUIV FAIL
```

### Fft64

```
$ examples/ported/Fft64/equiv/run.sh
PASS: 400 frames (25600 complex outputs) bit-exact, incl. the original project's input4/input5 vectors
EQUIV PASS
```

Changed copy: `xi[k] = half((int<18>) (ai + bi), 1);` replaced by `xi[k] = half((int<18>) (ai + bi), 0);`.

```
$ CG=Fft64-changed.cg examples/ported/Fft64/equiv/run.sh
FAIL: 7567 mismatches
EQUIV FAIL
```

### CicDecimator

```
$ examples/ported/CicDecimator/equiv/run.sh
PASS: 2608 output transactions bit-exact over 16 rate segments (11200 input samples)
EQUIV PASS
```

Changed copy: `if (phase < 7 &&` replaced by `if (phase < 6 &&`.

```
$ CG=CicDecimator-changed.cg examples/ported/CicDecimator/equiv/run.sh
FAIL: 765 mismatches
EQUIV FAIL
```

### SineDds

```
$ examples/ported/SineDds/equiv/run.sh
PASS: 3 configurations x 20000 samples bit-exact (step 2^24 from 0, -2^20 from 2^30, 21474836 from 0), pipeline fill checked
EQUIV PASS
```

Changed copy: `phase = (u32) (phase + (u32) STEP);` replaced by `phase = (u32) (phase + (u32) STEP + 1);`.

```
$ CG=SineDds-changed.cg examples/ported/SineDds/equiv/run.sh
FAIL: 15749 mismatches
EQUIV FAIL
```

