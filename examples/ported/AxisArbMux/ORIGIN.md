# AxisArbMux: origin

- **Repository:** https://github.com/alexforencich/verilog-axis
- **Commit:** `48ff7a7e2ef782cf778d47910cf85835c64b1bce` (2025-02-27)
- **Files:** `rtl/axis_arb_mux.v` (module `axis_arb_mux`), which instantiates `rtl/arbiter.v` and
  `rtl/priority_encoder.v`. Test reference: `tb/axis_arb_mux/test_axis_arb_mux.py` (cocotb; read, not run).
- **Licence:** MIT (`COPYING`). Copyright line: `Copyright (c) 2014-2018 Alex Forencich`
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Parameters fixed by this port:** `S_COUNT=4`, `DATA_WIDTH=8`, `KEEP_ENABLE=0`, `ID_ENABLE=0`, `DEST_ENABLE=0`,
  `USER_ENABLE=1`, `USER_WIDTH=1`, `LAST_ENABLE=1`, `UPDATE_TID=0`, `ARB_TYPE_ROUND_ROBIN=1`,
  `ARB_LSB_HIGH_PRIORITY=1` (input 0 first).
- **Port mapping:** same names and packed lane layout (`s_axis_tdata` 32 bits, lane i in bits 8i+7..8i;
  `s_axis_tvalid/tready/tlast/tuser` 4 bits). `clk`/`rst` (sync, active high) → `clock`/`reset_n` (async, active low).
  The arbiter instance is inlined (lowestBit / oneHot / aboveMask const functions).
- **Known difference:** in the first cycle after reset the original's `s_axis_tready` (combinational from registers)
  is already 4'b1111; the port's is a register reset to 0, so it rises one cycle later.
- **Coding note:** lane bits are copied with set-or-clear rather than a masked merge `(x & ~bit) | (y & bit)`, which
  this compiler version generates wrongly in Verilog when `bit` is 1.
- **Equivalence:** cycle-accurate, every output on every cycle from the second cycle after reset (`equiv/`).

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
