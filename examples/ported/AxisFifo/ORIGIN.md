# AxisFifo: origin

- **Repository:** https://github.com/alexforencich/verilog-axis
- **Commit:** `48ff7a7e2ef782cf778d47910cf85835c64b1bce` (2025-02-27)
- **File:** `rtl/axis_fifo.v` (module `axis_fifo`). Test reference: `tb/axis_fifo/test_axis_fifo.py` (cocotb; read, not run).
- **Licence:** MIT (`COPYING`). Copyright line: `Copyright (c) 2013-2023 Alex Forencich` (file header); `COPYING`: `Copyright (c) 2014-2018 Alex Forencich`
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Parameters fixed by this port:** `DEPTH=16`, `DATA_WIDTH=8`, `KEEP_ENABLE=0`, `LAST_ENABLE=1`, `ID_ENABLE=0`,
  `DEST_ENABLE=0`, `USER_ENABLE=1`, `USER_WIDTH=1`, `RAM_PIPELINE=1`, `OUTPUT_FIFO_ENABLE=0`, `FRAME_FIFO=0`
  (so no drop/mark modes), `PAUSE_ENABLE=0`. In this configuration `status_overflow`, `status_bad_frame`,
  `status_good_frame` and `pause_ack` are constant 0 and are not ported (the equivalence bench checks the original's
  are 0 throughout).
- **Port mapping:** same signal names; `clk`/`rst` (sync, active high) → `clock`/`reset_n` (async, active low).
- **Known difference:** in the first cycle after reset the original's `s_axis_tready` (= `!full`, combinational) is
  already 1; the port's is a register reset to 0, so it rises one cycle later. Everything else is identical.
- **Equivalence:** cycle-accurate, every output on every cycle from the second cycle after reset (`equiv/`).

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
