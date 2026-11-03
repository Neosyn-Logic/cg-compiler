# Fft64: origin

- **Repository:** https://github.com/nanamake/r22sdf
- **Commit:** `f7dca6e548e1370b69a09382d30609ee14ba4a57`
- **Files:** `verilog/FFT64.v` (module `FFT`), `verilog/SdfUnit.v`, `verilog/Butterfly.v`, `verilog/DelayBuffer.v`,
  `verilog/Multiply.v`, `verilog/Twiddle64.v`; test vectors `sim/fft_64/input4.txt`, `input5.txt`, `output4.txt`,
  `output5.txt` (from the project's ModelSim bench `sim/fft_64/TB64.v`)
- **Licence:** MIT (`LICENSE`)
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright (c) 2017 Nanamaru Namake`

## Configuration fixed in the port
- The 64-point configuration (`FFT64.v`): `WIDTH = 16`, three `SdfUnit`s with `M = 64, 16, 4`; `Butterfly` RH = 0 in
  the first and RH = 1 in the second butterfly of each unit; `Twiddle64` (entries 0..47 used; the table's `x` entries
  are never addressed).

## Interface mapping
| Original | Port |
|---|---|
| `di_en`, `di_re`, `di_im` (64 consecutive samples per frame) | `in stream int<16> re`, `in stream int<16> im` (64 per frame, any pacing) |
| `do_en`, `do_re`, `do_im` (bit-reversed order) | `out stream int<16> outRe`, `out stream int<16> outIm` (the same order) |
| `reset` (active high, asynchronous) | `reset_n` |

## Structural difference (documented)
- The original is a radix-2² single-path delay-feedback PIPELINE: one sample per clock, delay lines of 32/16/8/4/2/1,
  latency 71 cycles. The port computes the SAME dataflow graph on a frame buffer, in place, one butterfly or one
  complex multiply per clock cycle (much lower throughput, no delay lines). Every arithmetic operation is the
  original's: (a ± b + RH) >>> 1 in 18 bits truncated to 16, the −j swap with a 16-bit negation, products >>> 15
  truncated to 16 bits before the add/subtract, and the twiddle address n·s with the original's selection bits.
  Equivalence is therefore per frame, output by output, in output order.
- An integer model written from the RTL reproduces the repo's `output4.txt` and `output5.txt` exactly; the C⏚ test
  bench's first frame is `input4.txt` with `output4.txt` as the expected values.

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
