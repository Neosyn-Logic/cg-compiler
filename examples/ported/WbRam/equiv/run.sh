#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of WbRam.cg against the original rtl/wb_ram.v
# (https://github.com/alexforencich/verilog-wishbone, commit d1fa24a). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../WbRam.cg.
CORE=WbRam
REPO=https://github.com/alexforencich/verilog-wishbone
COMMIT=d1fa24a0e5634160536c199eab42f1af720d14ff
ORIG=(rtl/wb_ram.v)
TB=tb_wb_ram.v
GEN=(WbRam.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
