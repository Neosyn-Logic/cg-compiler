# TmdsEncoder: origin

- **Repository:** https://github.com/projf/projf-explore
- **Commit:** `dd212c2e5e0e0d8bdcf93ba077630dbfd49ae708`
- **File ported:** `lib/display/tmds_encoder_dvi.sv` (module `tmds_encoder_dvi`)
- **Original test:** none (it is used by `lib/display/{xc7,ecp5}/dvi_generator.sv`).
- **Licence:** MIT (`LICENSE`: "MIT License, Copyright (c) 2023 Will Green, Project F"; file header "Open source hardware
  released under the MIT License")
- **Licence text:** copied unchanged from the pinned commit into `LICENSE.original`.
- **Copyright:** `Copyright Will Green` (file header); `Copyright (c) 2023 Will Green, Project F` (LICENSE)

## Configuration fixed by the port
None: the module has no parameters.

## Differences
- Reset: synchronous active-high `rst_pix` in the original, asynchronous active-low `reset_n` in the port. In reset the
  original's `tmds` register holds the ctrl-00 symbol, the port's reads 0; they agree from the second cycle after release.
- The XOR/XNOR chain and the two popcounts are written as constant-trip `for` loops over shift registers rather than
  `v[i]` (this compiler version generates a bit select by a loop index as a constant 0).
- The sign tests on `balance` use the unsigned count `ones` (`balance > 0` is `ones > 4`): comparing the narrowed signed
  `balance` directly is emitted as an unsigned compare in Verilog by this compiler version. A port written that way
  fails the equivalence bench on 48,292 of 159,403 cycles.

## Note on running the original under iverilog
iverilog 12 prints `sorry: constant selects in always_* processes are not currently supported (all bits will be
included)` for the original's `always_comb` blocks. It only widens their sensitivity lists; the original encodes
correctly (checked by hand on bytes 00..04, e.g. 0x00 after blanking gives `0100000000`).

## Equivalence check
`equiv/run.sh` fetches the original at the commit above, generates Verilog from the C⏚ design with this
repository's compiler and runs both side by side under Icarus Verilog (see `../README.md`).
