# CicDecimator: origin

- **Repository:** https://github.com/alexforencich/verilog-dsp
- **Commit:** `67c3ed7be5dc88c375780257caa0fffdd27a63dd` (2018-06-20)
- **File:** `rtl/cic_decimator.v` (module `cic_decimator`)
- **Licence:** MIT (`COPYING`; the same text is in the file header)
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright (c) 2015 Alex Forencich`

## Configuration fixed in the port
- `WIDTH = 16`, `RMAX = 8`, `M = 2` (differential delay), `N = 3` (stages) → `REG_WIDTH = 16 + clog2((8·2)^3) = 28`.
- `rate` stays a run-time input (4 bits, as in the original: `$clog2(RMAX+1)`).

## Interface mapping
| Original | Port |
|---|---|
| `input_tdata/tvalid/tready` (AXI-Stream) | `in stream int<16> x` |
| `output_tdata/tvalid/tready` | `out stream int<28> y` |
| `rate` | `in u4 rate` (a plain wire) |
| `rst` | the generated `reset_n` |

## Notes
- The original offers an output only together with the input sample at phase 0, and the data it offers is the comb
  register from the PREVIOUS output (a one-output pipeline per comb stage). The port keeps exactly that ordering, so
  the output sequences match from the first (zero) output on.
- `rate` 0 and 9..15 behave like 8 in the original (`rate - 1` is evaluated at 32 bits); the port reproduces it.
- Equivalence is per output transfer (the handshake timing differs), 16 segments from reset, one per rate value.

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
