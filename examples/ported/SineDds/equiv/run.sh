#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of SineDds.cg against the original rtl/sine_dds.v, rtl/phase_accumulator.v, rtl/sine_dds_lut.v
# (https://github.com/alexforencich/verilog-dsp, commit 67c3ed7). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../SineDds.cg.
CORE=SineDds
REPO=https://github.com/alexforencich/verilog-dsp
COMMIT=67c3ed7be5dc88c375780257caa0fffdd27a63dd
ORIG=(rtl/sine_dds.v rtl/phase_accumulator.v rtl/sine_dds_lut.v)
TB=tb_sinedds.v
GEN=(SineDds_test_up.v SineDds_test_down.v SineDds_test_odd.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
