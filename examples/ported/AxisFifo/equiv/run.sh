#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of AxisFifo.cg against the original rtl/axis_fifo.v
# (https://github.com/alexforencich/verilog-axis, commit 48ff7a7). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../AxisFifo.cg.
CORE=AxisFifo
REPO=https://github.com/alexforencich/verilog-axis
COMMIT=48ff7a7e2ef782cf778d47910cf85835c64b1bce
ORIG=(rtl/axis_fifo.v)
TB=tb_axis_fifo.v
GEN=(AxisFifo.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
