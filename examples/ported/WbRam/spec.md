# WbRam

A 64-word × 32-bit RAM with a classic Wishbone slave interface and byte-write enables.

## Interface
Task `WbRam`, plain ports: `in u8 adr_i` (byte address), `in u32 dat_i`, `out u32 dat_o`, `in bool we_i`,
`in u4 sel_i`, `in bool stb_i`, `out bool ack_o`, `in bool cyc_i`.

## Behaviour
- An access happens at a clock edge where `cyc_i` and `stb_i` are high and `ack_o` is low. The word is chosen by
  `adr_i` bits 7..2 (bits 1..0 are ignored).
- On an access, `ack_o` goes high for exactly one clock, and `dat_o` is loaded with the word as it was BEFORE this
  access. If `we_i` is high, each byte lane i (bits 8i+7..8i) whose `sel_i` bit is set is written with the same
  lane of `dat_i`; other lanes keep their value.
- Because `ack_o` is high in the clock after an access, a master that still holds `stb_i` in that clock does not
  cause a second access; a new access can start the clock after.
- `dat_o` keeps its value between accesses. The memory starts all zero.
