#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of Fft64.cg against the original verilog/FFT64.v, verilog/SdfUnit.v, verilog/Butterfly.v, verilog/DelayBuffer.v, verilog/Multiply.v, verilog/Twiddle64.v
# (https://github.com/nanamake/r22sdf, commit f7dca6e). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../Fft64.cg.
CORE=Fft64
REPO=https://github.com/nanamake/r22sdf
COMMIT=f7dca6e548e1370b69a09382d30609ee14ba4a57
ORIG=(verilog/FFT64.v verilog/SdfUnit.v verilog/Butterfly.v verilog/DelayBuffer.v verilog/Multiply.v verilog/Twiddle64.v)
TB=tb_fft64.v
GEN=(Fft64.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
