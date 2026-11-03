# SineDds

A fixed-frequency numerically controlled oscillator (NCO): a 32-bit phase accumulator and a quadrature sine/cosine
lookup, producing one (cos, sin) sample per output.

## Interface
Task `SineDds<int STEP = 16777216, int PHASE0 = 0>`:
- generics `STEP` (the phase increment per sample, a fraction of a turn × 2^32; negative values run backwards) and
  `PHASE0` (the phase at reset);
- `out stream int<16> sampleI`: cos(phase)·32767;
- `out stream int<16> sampleQ`: sin(phase)·32767.

## Behaviour
- Each sample: look up the top 18 bits of the phase, write the pair, then phase += STEP (wrapping at 32 bits).
  Output frequency = STEP / 2^32 × sample rate.
- Lookup of an 18-bit phase p: negate = bit 17; A = bits 16..8 (coarse); B = bits 7..0 (fine).
  coarseCos[A] = round(cos(2π·A/1024)·32767), coarseSin[A] = round(sin(2π·A/1024)·32767) (512 entries each),
  fineSin[B] = round(sin(2π·(B − 128)/2^18)·32767) (256 entries, −101..100); round half away from zero, π written
  3.1415926535. cos = coarseCos[A] − ((coarseSin[A]·fineSin[B]) >> 15), sin = coarseSin[A] + ((coarseCos[A]·fineSin[B])
  >> 15), arithmetic shifts, 16-bit wrap, both negated when `negate`.
- Example: STEP = 2^24 (1/256 turn), PHASE0 = 0: (32767, −101), (32760, 703), (32733, 1507), ...
- The generator runs as fast as the consumer takes samples; no sample is skipped under back-pressure.
