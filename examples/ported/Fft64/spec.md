# Fft64

A 64-point complex FFT on 16-bit fixed-point samples, bit-exact with a radix-2² decimation-in-frequency pipeline
design.

## Interface
Task `Fft64`, all ports `stream` (valid/ready):
- `in int<16> re`, `in int<16> im`: 64 samples per frame, in natural time order.
- `out int<16> outRe`, `out int<16> outIm`: 64 results per frame, X[k]/64, in bit-reversed k order (output n is
  bin bitreverse6(n)).

## Behaviour
- Three units with spans m = 64, 16, 4. In each unit, on the frame held in place (index k = 0..63):
  1. Butterfly 1: for every k whose bit m/2 is clear, with a = x[k], b = x[k + m/2]:
     x[k] = (a + b) >> 1, x[k + m/2] = (a − b) >> 1 (arithmetic shift, floor). If bit m/4 of k is set, the second
     result is multiplied by −j: (re, im) → (im, −re), the negation wrapping at 16 bits.
  2. Butterfly 2: for every k whose bit m/4 is clear, with a = x[k], b = x[k + m/4]:
     x[k] = (a + b + 1) >> 1, x[k + m/4] = (a − b + 1) >> 1 (rounds half up).
  3. Twiddle (units m = 64 and 16 only): s = 0, 2, 1, 3 for the four quarters of each block of m (s = 2·bit(m/4) +
     bit(m/2) of k); n = k mod 16 for m = 64, (k mod 4)·4 for m = 16; address = n·s (6 bits). If the address is not 0,
     multiply by W = exp(−2πj·address/64) in Q1.15 (cos/sin rounded, e.g. W^1 = 32610 − 3212j). Each of the four
     products is a 32-bit product shifted right by 15 and truncated to 16 bits; then re = rr − ii, im = ri + ir,
     wrapping at 16 bits.
- The output is the frame after the third unit, in index order (which is bit-reversed frequency order).
- Frames follow each other; no sample is lost under back-pressure.
- Example: a cosine of amplitude 1.0 at bin 1 (the original project's input4) gives 0x3fff at output positions 32
  and 1 (bins 1 and 63) and near-zero elsewhere.
