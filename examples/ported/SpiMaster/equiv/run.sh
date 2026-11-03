#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of SpiMaster.cg against the original Verilog/source/SPI_Master.v
# (https://github.com/nandland/spi-master, commit 1ab5819). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../SpiMaster.cg.
CORE=SpiMaster
REPO=https://github.com/nandland/spi-master
COMMIT=1ab581969f8ea2f794072a144b55cd74e5a54f34
ORIG=(Verilog/source/SPI_Master.v)
TB=tb_spimaster.v
GEN=(SpiMaster_test_m0.v SpiMaster_test_m1.v SpiMaster_test_m2.v SpiMaster_test_m3.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
