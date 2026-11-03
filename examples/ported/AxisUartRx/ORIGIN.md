# AxisUartRx: origin

- **Repository:** https://github.com/alexforencich/verilog-uart
- **Commit:** `1b867e53af738e4a8bc7c839ca2f1c07f40382dc`
- **File ported:** `rtl/uart_rx.v` (module `uart_rx`)
- **Original test:** `tb/test_uart_rx.py` (MyHDL; read, not run). Its directed cases (prescale 1, bytes
  00 01 02 04 .. 80 and 00 01 03 07 .. FF) are replayed in `equiv/tb_axisuartrx.v`.
- **Licence:** MIT (`COPYING`)
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright (c) 2014-2017 Alex Forencich`

## Configuration fixed by the port
- `DATA_WIDTH = 8`.
- `prescale` stays a run-time 16-bit input, as in the original (one bit = `prescale * 8` cycles).

## Differences
- Reset: synchronous active-high `rst` in the original, asynchronous active-low `reset_n` in the port. Every output of
  the original resets to 0, like the port's, so the two agree from the first cycle after reset release.

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
