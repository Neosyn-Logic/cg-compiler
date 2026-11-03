# SpiMaster: origin

- **Repository:** https://github.com/nandland/spi-master
- **Commit:** `1ab581969f8ea2f794072a144b55cd74e5a54f34`
- **File ported:** `Verilog/source/SPI_Master.v` (module `SPI_Master`)
- **Original test:** `Verilog/sim/SPI_Master_TB.sv` (SystemVerilog; read). Its case (SPI_MODE 3, CLKS_PER_HALF_BIT 4,
  MOSI looped back to MISO, bytes C1, BE, EF) is replayed in `equiv/tb_spimaster.v` on all four configurations.
- **Licence:** MIT (`LICENSE`)
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright (c) 2019 russell-merrick`

## Configuration fixed by the port
`SPI_MODE` and `CLKS_PER_HALF_BIT` stay C⏚ generic parameters (defaults 0 and 2, as in the original). Checked
configurations (instances of the C⏚ test network, each against the original with the same parameters): mode 0 / 2,
mode 1 / 3, mode 2 / 2, mode 3 / 4.

## Differences
- The SCLK phase counter `r_SPI_Clk_Count` is `$clog2(2 * CLKS_PER_HALF_BIT)` bits in the original and a fixed `u8` in the
  port; it never exceeds `2 * CLKS_PER_HALF_BIT - 1`, so the values are the same.
- The run-time bit selects `r_TX_Byte[r_TX_Bit_Count]` and `o_RX_Byte[r_RX_Bit_Count] <= i_SPI_MISO` are written as
  `const` helper functions (a mux of constant selects, a one-hot mask): this compiler version generates a run-time
  bit select as a constant 0.
- Reset: both asynchronous active-low. In reset the original's `o_SPI_Clk` reads CPOL (1 in modes 2 and 3), the port's
  output registers read 0; they agree from the second cycle after release.

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
