#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of CicDecimator.cg against the original rtl/cic_decimator.v
# (https://github.com/alexforencich/verilog-dsp, commit 67c3ed7). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../CicDecimator.cg.
CORE=CicDecimator
REPO=https://github.com/alexforencich/verilog-dsp
COMMIT=67c3ed7be5dc88c375780257caa0fffdd27a63dd
ORIG=(rtl/cic_decimator.v)
TB=tb_cicdecimator.v
GEN=(CicDecimator.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
