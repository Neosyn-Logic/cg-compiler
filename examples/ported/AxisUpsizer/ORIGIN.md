# AxisUpsizer: origin

- **Repository:** https://github.com/alexforencich/verilog-axis
- **Commit:** `48ff7a7e2ef782cf778d47910cf85835c64b1bce` (2025-02-27)
- **File:** `rtl/axis_adapter.v` (module `axis_adapter`, its `upsize` generate branch). Test reference:
  `tb/axis_adapter/test_axis_adapter.py` (cocotb; read, not run).
- **Licence:** MIT (`COPYING`). Copyright line: `Copyright (c) 2014-2023 Alex Forencich`
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Parameters fixed by this port:** `S_DATA_WIDTH=8`, `S_KEEP_ENABLE=0` (default for 8 bits), `M_DATA_WIDTH=32`,
  `M_KEEP_ENABLE=1`, `M_KEEP_WIDTH=4`, `ID_ENABLE=0`, `DEST_ENABLE=0`, `USER_ENABLE=1`, `USER_WIDTH=1`. The 32 → 8
  direction of the same module is ported separately as `AxisDownsizer`.
- **Port mapping:** same names (`s_axis_tkeep` is not a port: with `S_KEEP_ENABLE=0` the original ignores it).
  `clk`/`rst` (sync, active high) → `clock`/`reset_n` (async, active low).
- **Known differences, first cycle after reset only:** the original's `s_axis_tready` (= `!s_axis_tvalid_reg`) is
  already 1 while the port's register rises a cycle later; the original's data-path registers keep loading during
  its synchronous reset. From the second cycle on all outputs are identical.
- **Equivalence:** cycle-accurate (`equiv/`).

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
