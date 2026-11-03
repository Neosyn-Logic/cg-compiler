# AxisFifo

A 16-entry first-in first-out buffer for an AXI4-Stream link carrying 8-bit data with tlast and a 1-bit tuser, with
fill-level status outputs.

## Interface
Task `AxisFifo`, every port a plain wire:
- Upstream: `in u8 s_axis_tdata`, `in bool s_axis_tvalid`, `out bool s_axis_tready`, `in bool s_axis_tlast`,
  `in bool s_axis_tuser`.
- Downstream: `out u8 m_axis_tdata`, `out bool m_axis_tvalid`, `in bool m_axis_tready`, `out bool m_axis_tlast`,
  `out bool m_axis_tuser`.
- Status: `out u5 status_depth`, `out u5 status_depth_commit`: the number of words in the storage array (written
  and not yet read into the output pipeline), registered (one cycle behind). Both are equal in this plain mode.
A beat is transferred when valid and ready are both high at a clock edge.

## Behaviour
- Beats (data, last, user) come out in the order they went in; nothing is dropped or duplicated.
- The storage array holds 16 words. `s_axis_tready` is low exactly while the array is full. Two more beats can sit
  in the read pipeline (a registered RAM read and the output register), so up to 18 beats can be inside at once.
- The read pipeline advances whenever the downstream takes the output or a stage ahead is empty, so with both sides
  always ready the FIFO passes one beat per cycle. A beat written into an empty FIFO appears on `m_axis_*` three
  cycles later.
- Every output is a register; none depends combinationally on an input.
- After reset the FIFO is empty; `s_axis_tready` rises in the first cycle after reset.
