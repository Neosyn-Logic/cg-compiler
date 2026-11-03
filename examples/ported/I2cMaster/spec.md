# I2cMaster

An I2C bus master driven by byte-level commands: START, STOP, WRITE a byte (and read the acknowledge), READ a byte
(and send an acknowledge).

## Interface
Plain wires, one value per clock; outputs are registers.
- `out bool scl_oe`, `out bool sda_oe`: open-drain drivers, 1 = pull the line low, 0 = release it.
- `in bool sda_i`: the SDA line as seen on the pin.
- `in u2 cmd` (0 START, 1 STOP, 2 WRITE, 3 READ), `in u8 data_in` (WRITE), `in bool ack_in` (READ: 0 = ACK, 1 = NACK),
  `in bool stb`: a one-cycle strobe starts the command; strobe only while `rdy` is high.
- `out u8 data_out` (READ result), `out bool ack_out` (WRITE: the slave's acknowledge, 0 = ACK).
- `out bool err_out`: always 0 (no timeout in this configuration).
- `out bool rdy`: idle, ready for a command; it drops two cycles after a strobe.

## Behaviour
- Every bit has four phases of 9 cycles: SCL low (SDA is set up), SCL released, SCL high (SDA sampled at its end), SCL
  pulled low. SCL is assumed to follow its driver (no clock stretching).
- START: SDA released in the low phase, pulled low while SCL is high; the master then pulls SCL low. STOP: SDA pulled
  low in the low phase, released while SCL is high; the master leaves SCL released and is idle at once.
- WRITE: 8 data bits MSB first, then a 9th bit with SDA released; the 9 sampled values are shifted into a 9-bit register,
  so `data_out` shows the 8 bits read back from the bus and `ack_out` the 9th.
- READ: SDA released for 8 bits, then `ack_in` driven on the 9th; `data_out` is the byte received.
- After reset: idle, both lines released.

The test bench must run the master against an I2C slave model on an open-drain bus: write bytes to the slave's address
(checking the ACKs and what the slave received), read two bytes with ACK then NACK (checking data and what the slave saw),
address an absent slave (NACK), count START/STOP conditions, and check the bus is released at the end.
