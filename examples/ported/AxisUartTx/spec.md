# AxisUartTx

A UART transmitter with an AXI4-Stream style byte input.

## Interface
All ports are plain wires (no handshake qualifier), sampled or updated once per clock cycle. Every output is a register.
- `in u8 s_axis_tdata`, `in bool s_axis_tvalid`, `out bool s_axis_tready`: the byte input. A byte is transferred in a
  cycle where both `s_axis_tvalid` and `s_axis_tready` are high.
- `out bool txd`: the serial line, high when idle.
- `out bool busy`: high while a frame is being sent.
- `in u16 prescale`: bit time. One bit lasts `prescale * 8` clock cycles.

## Frame
8N1: a start bit (low), 8 data bits least-significant first, one stop bit (high). The stop bit lasts one clock
cycle longer than the other bits, so frames sent back to back start `80 * prescale + 1` cycles apart.

## Behaviour
- While idle the transmitter watches `s_axis_tvalid`. In the first idle cycle where it is high, the transmitter latches
  `s_axis_tdata`, drives the start bit and raises `busy`; it never waits for `s_axis_tready` to latch.
- `s_axis_tready` is low while a frame is in progress. In an idle cycle it goes high when no byte is offered; when a
  byte is offered it toggles, so a byte offered while ready was low is accepted (handshaken) on the following cycle,
  and a byte offered while ready was high is handshaken immediately. Either way exactly one handshake happens per
  frame for a source that obeys the AXI rule (hold valid and data until the handshake).
- `busy` drops in the first idle cycle after the stop bit.
- After reset the line is high, `busy` and `s_axis_tready` are low.

The test bench must send at least the walking-one bytes and 00/01/03/../FF, check every bit of every frame on the
line, check that `busy` covers the whole frame, check the spacing of back-to-back frames, and include pauses longer
than a frame so that bytes are also offered to an idle transmitter.
