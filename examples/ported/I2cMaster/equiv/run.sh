#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of I2cMaster.cg against the original rtl/i2c_master.v
# (https://github.com/no2fpga/no2misc, commit eb5448b). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../I2cMaster.cg.
CORE=I2cMaster
REPO=https://github.com/no2fpga/no2misc
COMMIT=eb5448b60a2de550c01c6002be4531c2495af8da
ORIG=(rtl/i2c_master.v)
TB=tb_i2cmaster.v
GEN=(I2cMaster.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
