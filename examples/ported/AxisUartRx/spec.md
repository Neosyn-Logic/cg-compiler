# AxisUartRx

A UART receiver with an AXI4-Stream style byte output.

## Interface
All ports are plain wires, sampled or updated once per clock cycle; every output is a register.
- `in bool rxd`: the serial line, high when idle.
- `out u8 m_axis_tdata`, `out bool m_axis_tvalid`, `in bool m_axis_tready`: the received byte. A byte is taken in a
  cycle where `m_axis_tvalid` and `m_axis_tready` are both high; `m_axis_tvalid` then drops on the next cycle.
- `out bool busy`: high while a frame is being received.
- `out bool overrun_error`: a one-cycle pulse when a new byte arrives while the previous one was still not taken. The
  new byte replaces the old one.
- `out bool frame_error`: a one-cycle pulse when a frame's stop bit is low. That byte is discarded.
- `in u16 prescale`: bit time. One bit lasts `prescale * 8` clock cycles.

## Behaviour
- The line is registered once before use. On a low registered line while idle, the receiver raises `busy` and waits
  `prescale * 4 - 1` cycles; if the line is then still low the start bit is accepted, otherwise it was a glitch and the
  receiver returns to idle.
- Each of the 8 data bits (LSB first) and the stop bit is then sampled once, one bit time apart.
- A high stop bit delivers the byte (`m_axis_tvalid` rises, `overrun_error` pulses if the previous byte was not taken);
  a low stop bit pulses `frame_error`.
- `busy` falls in the first idle cycle after the frame.
- After reset all outputs are 0.

The test bench must receive the walking-one bytes and 00/01/03/../FF, include a frame with a low stop bit, a short
glitch that must not produce a byte, and a consumer that stops taking for a while so that one overrun happens; it must
check the bytes delivered, the number and place of the error pulses, and `busy`.
