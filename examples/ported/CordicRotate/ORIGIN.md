# CordicRotate: origin

- **Repository:** https://github.com/GGChe/cordic
- **Commit:** `243d9f90e767dfedd1fdf82dd1c8e68ad15786d3`
- **Files:** `src/cordic.v` (module `cordic`), `src/atan_lut.v` (module `atan_lut`), `src/cordic_top.v` (the wrapper
  that connects them; used as the reference in the equivalence bench)
- **Licence:** MIT (`LICENSE`; file headers: "License: MIT")
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright (c) 2026 Gabriel Galeote Checa`

## Configuration fixed in the port
- The defaults: `inout_width = 16`, `phase_width = 18`, `cordic_niter = 16`, `cordic_niter_width = 4`,
  `guard_bits = 4`, `phase_guard_bits = 4`, `phase_output = 1`.
- The arctangent table is the `atan_lut` at `PHASE_WIDTH = 22`, `N_ENTRIES = 16`, computed with the original's own
  rounding (`(MASTER + 2^(SHIFT-1)) >> SHIFT`, SHIFT = 41) from its 62-bit master table:
  524288, 309505, 163534, 83012, 41667, 20854, 10430, 5215, 2608, 1304, 652, 326, 163, 81, 41, 20.

## Interface mapping
| Original | Port |
|---|---|
| `s_axis_x/y/phase_*` (fire together) | `in stream int<16> x`, `in stream int<16> y`, `in stream int<18> phase` |
| `m_axis_x/y/phase_*` (independent handshakes) | `out stream int<16> xr`, `out stream int<16> yr`, `out stream int<18> residual` |
| `atan_lut_address/data` (external ROM) | an internal 16-entry table |
| `resetn` | `reset_n` |

## Notes
- The variable shift `x >>> iteration` is a barrel shifter of literal shifts in the port (C⏚ refuses a variable
  shift).
- The original recomputes the last micro-rotation from registers (`x_last`) for timing; it equals the 16th
  iteration, which is what the port computes.
- The `roundSat` helper has a single `return` at its end: with early `return`s this compiler version generates
  Verilog that returns 0x7fff for every input. The equivalence bench detects that version (5963 of 6040 mismatches).

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
