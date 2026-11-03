# SineDds: origin

- **Repository:** https://github.com/alexforencich/verilog-dsp
- **Commit:** `67c3ed7be5dc88c375780257caa0fffdd27a63dd` (2018-06-20)
- **Files:** `rtl/sine_dds.v` (module `sine_dds`), `rtl/phase_accumulator.v`, `rtl/sine_dds_lut.v`
- **Licence:** MIT (`COPYING`; the same text is in the file headers)
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright (c) 2015 Alex Forencich`

## Configuration fixed in the port
- `PHASE_WIDTH = 32`, `OUTPUT_WIDTH = 16` (the LUT gets the top 18 phase bits).
- **Fixed-step configuration:** `INITIAL_PHASE` and `INITIAL_PHASE_STEP` become the generic parameters `PHASE0` and
  `STEP`; the original's run-time `input_phase` (load) and `input_phase_step` streams are left idle (tvalid = 0).
  Checked configurations: (STEP 0x01000000, PHASE0 0), (0xFFF00000, 0x40000000), (21474836, 0).

## Run-time controls
- The original's step input and phase load are run-time controls. This port fixes the step and the initial phase as
  generic parameters instead.

## Interface mapping
| Original | Port |
|---|---|
| `output_sample_i/q_tdata`, `output_sample_tvalid/tready` | `out stream int<16> sampleI`, `out stream int<16> sampleQ` |
| `INITIAL_PHASE`, `INITIAL_PHASE_STEP` | generics `PHASE0`, `STEP` |
| `input_phase_*`, `input_phase_step_*` | not ported (idle in the bench) |

## Differences (documented)
- Pipeline offset: the original's transfer k + 6 carries the sample of phase k (6 registers advanced by transfers;
  five zeros then the sample for the LUT's reset phase 0 before that); the port's transfer k is the sample of phase k.
  The bench compares with the offset and checks the fill.

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
