# TmdsEncoder

A TMDS encoder for one DVI channel: an 8-bit colour value or a 2-bit control code per pixel clock, to a 10-bit symbol.

## Interface
Plain wires, one pixel per clock cycle.
- `in u8 data_in`: colour data.
- `in u2 ctrl_in`: control data (on the blue channel: {vsync, hsync}).
- `in bool de`: data enable: 1 = send `data_in`, 0 = blanking, send `ctrl_in`.
- `out u10 tmds`: the encoded symbol, a register (the symbol for an input appears one clock later). Bit 0 is sent first.

## Behaviour
- Blanking: `tmds` is the control symbol 1101010100 (ctrl 00), 0010101011 (01), 0101010100 (10) or 1010101011 (11), and
  the running bias is cleared.
- Data, stage 1 (transition minimising): q[0] = d[0]; each next bit q[i] = q[i-1] XOR d[i], or XNOR when the byte has
  more than four ones, or exactly four ones and bit 0 clear. q[8] = 1 for XOR, 0 for XNOR.
- Data, stage 2 (DC balancing), with balance = (ones in q[7:0]) - (zeros in q[7:0]) and a signed running bias:
  - bias 0 or balance 0: send {~q[8], q[8], q[8] ? q[7:0] : ~q[7:0]}; the bias moves by +balance (q[8] = 1) or -balance.
  - bias and balance of the same sign: send {1, q[8], ~q[7:0]}; bias += 2*q[8] - balance.
  - otherwise: send {0, q[8], q[7:0]}; bias += balance - 2*(1 - q[8]).
  The bias always equals the running (ones - zeros) of the symbols sent since the last blanking.
- After reset the output is the ctrl-00 symbol and the bias is 0.

The test bench must send all four control codes, fixed and pseudo-random pixel runs separated by blanking, decode
every data symbol back to its byte, check bit 8 against the XNOR rule and bit 9 against the DC rule, and check that the
running disparity stays small.
