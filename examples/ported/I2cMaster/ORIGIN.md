# I2cMaster: origin

- **Repository:** https://github.com/no2fpga/no2misc
- **Commit:** `eb5448b60a2de550c01c6002be4531c2495af8da`
- **File ported:** `rtl/i2c_master.v` (module `i2c_master`)
- **Original test:** none in the repository.
- **Licence:** CERN-OHL-P-2.0 (`LICENSE`; file header `SPDX-License-Identifier: CERN-OHL-P-2.0`)
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright (C) 2021  Sylvain Munaut <tnt@246tNt.com>`

## Configuration fixed by the port
The original's defaults: `DW = 3` (a phase is 9 cycles, SCL = sys_clk / 36), `TW = 0` (no timeout), `CLOCK_STRETCH = 0`.
So `scl_i` is unused in the original and the port has no `scl_i` input; `err_out` is constant 0 (kept as an output).
The output `ready` is called `rdy` (`ready` is a C⏚ keyword).

## Differences
- Reset: synchronous active-high in the original, asynchronous active-low in the port. The original resets only
  `state`, `scl_oe` and `sda_oe`; `cmd_cur`, `bit_cnt`, `data_reg` and `cyc_cnt` have no reset (X until the first
  strobe) and a strobe during reset still loads them. The port's reset clears all of them. So `data_out`/`ack_out`
  differ after a reset until the next strobe; everything else is identical, and from the next strobe on everything is.
  The equivalence bench masks exactly that (and the original's X bits).

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).

## Notices (CERN-OHL-P-2.0)
- The original's notices are kept: `Copyright (C) 2021  Sylvain Munaut <tnt@246tNt.com>`, licensed under
  CERN-OHL-P-2.0, whose full text is in `LICENSE.original`. The original is provided under that licence without any
  warranty, as its section 5 states.
- Modification notice (section 3.3 b): modified by Neosyn on 2026-11-03. The module was rewritten in C⏚ with the
  original's default parameters (`DW = 3`, `TW = 0`, `CLOCK_STRETCH = 0`): `scl_i` is dropped, `ready` is renamed
  `rdy`, and the reset is asynchronous active-low and clears every register (see Differences above).
- This re-implementation is distributed under MPL-2.0, as section 3.4 allows, with the CERN-OHL-P-2.0 text provided.
