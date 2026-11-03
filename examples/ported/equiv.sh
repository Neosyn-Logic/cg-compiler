#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Copyright (c) Neosyn
#
# Shared driver of the equivalence checks in examples/ported/<Core>/equiv/run.sh.
# Each run.sh sets the variables below and sources this file:
#
#   CORE      the C⏚ design (examples/ported/$CORE/$CORE.cg)
#   REPO      git URL of the original project
#   COMMIT    the pinned commit (full SHA)
#   ORIG      array of original source files, relative to the original repository root
#   TB        the wrapper test bench in equiv/
#   GEN       array of generated module files (basenames) the test bench instantiates
#   IVFLAGS   optional array of extra iverilog flags (each run.sh may add defines)
#
# What it does:
#   1. Gets the ORIGINAL sources: $ORIGINAL_SRC if set (a checkout of $REPO at $COMMIT),
#      otherwise a shallow git fetch of $COMMIT into a temporary directory.
#   2. Generates Verilog from the C⏚ file with the open compiler, in a fresh temporary
#      project. No licence is needed.
#   3. Compiles the test bench, the original sources and the generated Verilog with
#      Icarus Verilog and runs it. The test bench drives both designs with the same
#      stimulus and compares their outputs.
#   4. Prints "EQUIV PASS" and exits 0, or prints "EQUIV FAIL" and exits 1.
#
# Environment:
#   CG_JAR        the compiler jar (default: releng/lsp-server/target/cg-language-server.jar)
#   JAVA          the java binary (default: java on PATH; Java 17 or later)
#   IVERILOG/VVP  the Icarus Verilog binaries (default: iverilog and vvp on PATH)
#   ORIGINAL_SRC  a local checkout of the original project at the pinned commit
#   CG            another copy of the .cg to check instead (for example a deliberately
#                 broken one, to see that the bench detects the difference)
#   KEEP          if set, the temporary directory is kept and its path printed
#
# The original sources are only compiled and simulated by Icarus Verilog; nothing
# from them is executed otherwise.
set -euo pipefail

EQUIV_DIR=$(cd "$(dirname "${BASH_SOURCE[1]}")" && pwd)
CORE_DIR=$(dirname "$EQUIV_DIR")
REPO_ROOT=$(cd "$CORE_DIR/../../.." && pwd)

JAVA=${JAVA:-java}
IVERILOG=${IVERILOG:-iverilog}
VVP=${VVP:-vvp}
CG_FILE=$(readlink -f "${CG:-$CORE_DIR/$CORE.cg}")
IVFLAGS=("${IVFLAGS[@]+"${IVFLAGS[@]}"}")

if [ -z "${CG_JAR:-}" ]; then
  CG_JAR=$REPO_ROOT/releng/lsp-server/target/cg-language-server.jar
fi
[ -f "$CG_JAR" ] || { echo "error: compiler jar not found: $CG_JAR (build it, or set CG_JAR)" >&2; exit 2; }
command -v "$JAVA" >/dev/null || { echo "error: java not found (set JAVA)" >&2; exit 2; }
command -v "$IVERILOG" >/dev/null || { echo "error: iverilog not found (set IVERILOG)" >&2; exit 2; }

W=$(mktemp -d "${TMPDIR:-/tmp}/cg-equiv-$CORE.XXXXXX")
if [ -n "${KEEP:-}" ]; then echo "work directory: $W"; else trap 'rm -rf "$W"' EXIT; fi

# 1. The original sources.
if [ -n "${ORIGINAL_SRC:-}" ]; then
  SRC=$(cd "$ORIGINAL_SRC" && pwd)
  if head=$(git -C "$SRC" rev-parse HEAD 2>/dev/null) && [ "$head" != "$COMMIT" ]; then
    echo "warning: $SRC is at $head, not at the pinned commit $COMMIT" >&2
  fi
else
  SRC=$W/original
  echo "fetching $REPO at ${COMMIT:0:7}"
  git init -q "$SRC"
  git -C "$SRC" fetch -q --depth 1 "$REPO" "$COMMIT"
  git -C "$SRC" -c advice.detachedHead=false checkout -q FETCH_HEAD
fi
ORIG_FILES=()
for f in "${ORIG[@]}"; do
  [ -f "$SRC/$f" ] || { echo "error: original source missing: $SRC/$f" >&2; exit 2; }
  ORIG_FILES+=("$SRC/$f")
done

# 2. Generate Verilog from the C⏚ design in a fresh project.
mkdir -p "$W/project"
echo '<projectDescription><name>equiv</name></projectDescription>' > "$W/project/.project"
cp "$CG_FILE" "$W/project/$CORE.cg"
if ! (cd "$W/project" && "$JAVA" -jar "$CG_JAR" generate "$CORE.cg" --output "$W/gen" \
        </dev/null >"$W/generate.log" 2>&1); then
  cat "$W/generate.log"; echo "EQUIV FAIL (generate failed)"; exit 1
fi
GEN_FILES=(); GEN_INC=()
for g in "${GEN[@]}"; do
  f=$(find "$W/gen" -name "$g" | head -1)
  [ -n "$f" ] || { cat "$W/generate.log"; echo "EQUIV FAIL (generated file $g not found)"; exit 1; }
  GEN_FILES+=("$f"); GEN_INC+=("-I$(dirname "$f")")   # generated modules may `include a <Module>_pkg.v
done

# 3. Compile and run the wrapper test bench.
cp "$EQUIV_DIR/$TB" "$W/$TB"
# ORIGINAL_SRC is passed as a define for benches that read the original project's own vectors.
if ! "$IVERILOG" -g2012 -s tb "-DORIGINAL_SRC=\"$SRC\"" "${GEN_INC[@]}" "${IVFLAGS[@]+"${IVFLAGS[@]}"}" -o "$W/sim.vvp" \
        "$W/$TB" "${ORIG_FILES[@]}" "${GEN_FILES[@]}" >"$W/iverilog.log" 2>&1; then
  cat "$W/iverilog.log"; echo "EQUIV FAIL (iverilog failed)"; exit 1
fi
# iverilog 12 prints "sorry: constant selects in always_* processes" for some originals;
# it only widens a sensitivity list. Anything else it printed is shown.
grep -v 'sorry: constant selects' "$W/iverilog.log" || true
(cd "$W" && "$VVP" -n sim.vvp) | grep -v '\$finish called' | tee "$W/sim.log"

# 4. Verdict: the test bench prints PASS only when every compared output matched.
if grep -qE '^(EQUIV PASS|PASS:)' "$W/sim.log" && ! grep -qE '^(EQUIV FAIL|FAIL|MISMATCH|TIMEOUT)' "$W/sim.log"; then
  grep -q '^EQUIV PASS' "$W/sim.log" || echo "EQUIV PASS"
  exit 0
fi
grep -q '^EQUIV FAIL' "$W/sim.log" || echo "EQUIV FAIL"
exit 1
