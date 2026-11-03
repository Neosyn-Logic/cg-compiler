# AxisUartTx: origin

- **Repository:** https://github.com/alexforencich/verilog-uart
- **Commit:** `1b867e53af738e4a8bc7c839ca2f1c07f40382dc`
- **File ported:** `rtl/uart_tx.v` (module `uart_tx`)
- **Original test:** `tb/test_uart_tx.py` (MyHDL; read, not run). Its directed cases (prescale 1, bytes
  00 01 02 04 .. 80 and 00 01 03 07 .. FF) are replayed in `equiv/tb_axisuarttx.v`.
- **Licence:** MIT (`COPYING`)
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright (c) 2014-2017 Alex Forencich`

## Configuration fixed by the port
- `DATA_WIDTH = 8`.
- `prescale` stays a run-time 16-bit input, as in the original (one bit = `prescale * 8` cycles).

## Differences
- Reset: the original has a synchronous active-high `rst`; the C⏚ port has the compiler's asynchronous active-low
  `reset_n`. During reset, and for the first cycle after it, the port's outputs read 0 (the original's `txd` reads 1).
  From the second cycle after reset release the two are identical cycle for cycle.
- `prescale = 0` behaves the same in both (a bit lasts 2^19 - 1 cycles) but is not exercised by the equivalence bench.

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
