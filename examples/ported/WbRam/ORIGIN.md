# WbRam: origin

- **Repository:** https://github.com/alexforencich/verilog-wishbone
- **Commit:** `d1fa24a0e5634160536c199eab42f1af720d14ff` (2021-06-03)
- **File:** `rtl/wb_ram.v` (module `wb_ram`). Test reference: `tb/test_wb_ram.py` + `tb/test_wb_ram.v` (MyHDL; read, not run).
- **Licence:** MIT (`COPYING`). Copyright line: `Copyright (c) 2015-2016 Alex Forencich`
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Parameters fixed by this port:** `DATA_WIDTH=32`, `ADDR_WIDTH=8` (64 words), `SELECT_WIDTH=4`.
- **Port mapping:** same names. The original has no reset input (registers and memory start at 0 from initial
  values); the port has the usual `clock`/`reset_n`, pulsed once at start in the bench. The memory is four byte-wide
  arrays (one per select lane) instead of one 32-bit array with part-select writes.
- **Equivalence:** cycle-accurate, `dat_o` and `ack_o` on every cycle (`equiv/`).

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
