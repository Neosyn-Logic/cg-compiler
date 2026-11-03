# SpiMaster

An SPI master that transfers one byte at a time, MSB first, in any of the four SPI modes. Chip select is left to the
surrounding logic.

## Interface
Generic parameters: `SPI_MODE` (0..3: CPOL = mode 2 or 3, CPHA = mode 1 or 3; default 0) and `CLKS_PER_HALF_BIT`
(system clocks per SCLK half period, at least 2; default 2). Plain wires, one value per clock; outputs are registers.
- `in u8 i_TX_Byte`, `in bool i_TX_DV`: a one-cycle pulse on `i_TX_DV` starts a transfer of `i_TX_Byte`.
- `out bool o_TX_Ready`: high when idle (no SCLK edges pending).
- `out bool o_RX_DV`, `out u8 o_RX_Byte`: `o_RX_DV` pulses for one cycle when the 8th MISO bit has been sampled; the
  byte stays on `o_RX_Byte` until the next transfer changes it.
- `out bool o_SPI_Clk`, `out bool o_SPI_MOSI`, `in bool i_SPI_MISO`: the SPI bus. SCLK idles at CPOL.

## Behaviour
- A start pulse makes exactly 16 SCLK edges (8 periods); one edge every `CLKS_PER_HALF_BIT` cycles. A pulse during a
  transfer restarts the edge count.
- CPHA = 0: MOSI shows bit 7 one cycle after the start pulse; each further bit changes on a trailing edge; MISO is
  sampled on leading edges. CPHA = 1: MOSI changes on leading edges, MISO is sampled on trailing edges.
- SCLK leaves through one more register than the internal edge flags, so MOSI changes line up with the external edge.
- `o_TX_Ready` drops the cycle after a start pulse and rises again after the last edge.

The test bench must drive one master per mode, act as an SPI slave in the same mode (shift a byte out on MISO, sample
MOSI), and check over several transfers that both sides receive the other's byte, that SCLK idles at CPOL, and that
each transfer completes.
