# AxisUpsizer

Convert an 8-bit AXI4-Stream into a 32-bit AXI4-Stream with byte-enables (tkeep).

## Interface
Task `AxisUpsizer`, plain ports:
- Input: `in u8 s_axis_tdata`, `in bool s_axis_tvalid`, `out bool s_axis_tready`, `in bool s_axis_tlast`,
  `in bool s_axis_tuser`.
- Output: `out u32 m_axis_tdata`, `out u4 m_axis_tkeep`, `out bool m_axis_tvalid`, `in bool m_axis_tready`,
  `out bool m_axis_tlast`, `out bool m_axis_tuser`.

## Behaviour
- Consecutive input bytes are packed into 32-bit words, the first byte in bits 7..0, the next in 15..8 and so on.
- A word is sent when it holds four bytes or when it ends a frame (an input byte with tlast). `m_axis_tkeep` marks
  the lanes that hold bytes of this word: 1111 for a full word, 0001 / 0011 / 0111 for a short last word.
- tlast and tuser of a word are those of its last byte.
- While a finished word waits for the downstream, one more input byte is accepted into a holding register; then
  `s_axis_tready` goes low until the word is taken.
- Every output is a register. Lanes not marked in tkeep carry whatever was last written there (don't care).
- After reset nothing is valid and `s_axis_tready` rises in the first cycle.
