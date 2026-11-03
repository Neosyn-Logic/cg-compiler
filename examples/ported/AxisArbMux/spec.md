# AxisArbMux

Merge four AXI4-Stream inputs into one output, one whole frame at a time, with round-robin fairness.

## Interface
Task `AxisArbMux`, plain ports, inputs packed one lane per input (lane i = input i):
- `in u32 s_axis_tdata` (lane i in bits 8i+7..8i), `in u4 s_axis_tvalid`, `out u4 s_axis_tready`,
  `in u4 s_axis_tlast`, `in u4 s_axis_tuser`.
- Output: `out u8 m_axis_tdata`, `out bool m_axis_tvalid`, `in bool m_axis_tready`, `out bool m_axis_tlast`,
  `out bool m_axis_tuser`.

## Behaviour
- Each input has a one-beat holding register; an input is ready while its register is empty, or while its held
  beat is being forwarded.
- An arbiter grants one input at a time. The grant is kept until that input's beat with tlast has been passed to
  the output stage, so beats of different frames never interleave on the output.
- Choosing the next input: among the inputs numbered ABOVE the last winner, the lowest-numbered one with data;
  if none, the lowest-numbered input with data. Input 0 is first after reset.
- The output stage is a skid-buffer register (full throughput, every output registered, no beat lost when the
  output stalls). Each input's beats come out in order, with their tlast and tuser.
- Every output is a register; `s_axis_tready` rises in the first cycle after reset.
