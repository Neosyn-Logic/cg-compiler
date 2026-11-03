#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of AxisUartTx.cg against the original rtl/uart_tx.v
# (https://github.com/alexforencich/verilog-uart, commit 1b867e5). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../AxisUartTx.cg.
CORE=AxisUartTx
REPO=https://github.com/alexforencich/verilog-uart
COMMIT=1b867e53af738e4a8bc7c839ca2f1c07f40382dc
ORIG=(rtl/uart_tx.v)
TB=tb_axisuarttx.v
GEN=(AxisUartTx.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
