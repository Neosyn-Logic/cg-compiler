#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of CordicRotate.cg against the original src/cordic_top.v, src/cordic.v, src/atan_lut.v
# (https://github.com/GGChe/cordic, commit 243d9f9). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../CordicRotate.cg.
CORE=CordicRotate
REPO=https://github.com/GGChe/cordic
COMMIT=243d9f90e767dfedd1fdf82dd1c8e68ad15786d3
ORIG=(src/cordic_top.v src/cordic.v src/atan_lut.v)
TB=tb_cordicrotate.v
GEN=(CordicRotate.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
