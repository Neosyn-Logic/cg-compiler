# CicDecimator

A 3-stage CIC (cascaded integrator-comb) decimator for 16-bit signed samples, with a decimation ratio chosen at
run time.

## Interface
Task `CicDecimator`:
- `in stream int<16> x`: input samples (valid/ready).
- `in u4 rate`: decimation ratio R, a plain input: 1..8; 0 and 9..15 mean 8.
- `out stream int<28> y`: output samples (valid/ready), one per R inputs.

## Behaviour
- Three integrators run at the input rate; then decimation by R; then three comb stages with a differential delay
  M = 2 at the output rate. The DC gain is (R·M)^3 (216 for R = 3), so registers are 28 bits wide and wrap in two's
  complement; the wrap-around cancels in the combs, so the output is exact as long as it fits 28 bits.
- A phase counter counts input samples 0..R−1. On the sample where it is 0, one output is produced; that output is the
  value of the last comb stage BEFORE this update, so the output stream starts with four zeros while the pipeline
  fills.
- Every stage updates from the values its neighbours held before the current sample (registered pipeline): the first
  integrator adds the new sample, each later integrator adds the previous stage's old value; the first comb takes the
  last integrator's old value.
- No sample may be lost under output back-pressure: the input is not taken on a phase-0 sample until the output can
  be written.
- From reset all registers are 0.
