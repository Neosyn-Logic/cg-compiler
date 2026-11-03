# CordicRotate

A sequential CORDIC that rotates a 2-D vector by an angle (rotation mode), for sine/cosine generation and phase
rotation without multipliers.

## Interface
Task `CordicRotate`, all ports `stream` (valid/ready):
- `in int<16> x`, `in int<16> y`: the vector, Q1.15.
- `in int<18> phase`: the angle; π = 2^17, so the range [−π, π) is the whole 18-bit range.
- `out int<16> xr`, `out int<16> yr`: the rotated vector, Q1.15, including the CORDIC gain K ≈ 1.6468:
  xr = K(x cos φ − y sin φ), yr = K(y cos φ + x sin φ). With x = 19898 (1/K) and y = 0 they are cos φ and sin φ.
- `out int<18> residual`: the angle left after the last micro-rotation (near 0), same format as `phase`.

## Behaviour
- Internal format: x and y get 2 extra integer bits (the gain growth) and 4 guard fraction bits (22 bits); the angle
  gets 4 guard bits (22 bits).
- For |φ| ≥ 90° (the two top bits of the phase differ) first rotate by π: negate x and y and flip the angle's top bit.
- Then 16 micro-rotations, one per clock cycle: for i = 0..15, d = sign of the remaining angle; x' = x − d·(y >> i),
  y' = y + d·(x >> i), z' = z − d·atan(2^−i). Arithmetic shifts. The elementary angles are round(atan(2^−i)/π·2^21).
- Outputs: x and y rounded half-up at the guard bits and saturated to [−32768, 32767]; the residual angle truncated
  (guard bits dropped).
- One output triple per input triple, in order; no value lost under back-pressure.
