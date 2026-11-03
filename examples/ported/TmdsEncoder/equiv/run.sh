#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Equivalence check of TmdsEncoder.cg against the original lib/display/tmds_encoder_dvi.sv
# (https://github.com/projf/projf-explore, commit dd212c2). See ../ORIGIN.md and ../../README.md.
#
# Needs: Java 17 or later, Icarus Verilog, git, and the compiler jar of this repository
# (CG_JAR, default releng/lsp-server/target/cg-language-server.jar).
# ORIGINAL_SRC=<dir> uses a local checkout of the original instead of fetching it.
# CG=<file> checks another copy of the design instead of ../TmdsEncoder.cg.
CORE=TmdsEncoder
REPO=https://github.com/projf/projf-explore
COMMIT=dd212c2e5e0e0d8bdcf93ba077630dbfd49ae708
ORIG=(lib/display/tmds_encoder_dvi.sv)
TB=tb_tmdsencoder.v
GEN=(TmdsEncoder.v)
source "$(dirname "${BASH_SOURCE[0]}")/../../equiv.sh"
