/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The compile in front of every back end: IR for every file of the source set, then the
 * blocking-error check over the files the run would build (REFACTOR 2.3: generate, generate-ir
 * and simulate each did this their own way, and drifted -- T170, T180, T190). Generate's version
 * moved here first, unchanged; the other commands follow one per commit.
 */
public final class CompilePipeline {

    private final IrGenerationHandler irHandler;

    public CompilePipeline(IrGenerationHandler irHandler) {
        this.irHandler = irHandler;
    }

    /**
     * Compile {@code sources} into {@code <root>/.ir} and check what {@code filePath} names: a
     * directory, every .cg beneath it; a file, every .cg of its project (TRAPS T62, T170). Prints
     * the named file's warnings (a directory: every file's); prints NO error -- the caller says what
     * the errors mean for its command.
     */
    public CompileOutcome compile(CgSourceSet sources, String filePath) throws IOException {
        String projectRoot = sources.root();
        String irDir = projectRoot + File.separator + ".ir";

        // Generate IR for all .cg files — this project plus every project it
        // cross-references via cg.deps (no source copying), so a SoC can pull
        // in sibling core packages.
        List<String> allIrFiles = new ArrayList<>();
        List<String> cgUris = sources.uris();
        ServerUtils.debugLog("[HDL] Found " + cgUris.size() + " .cg files across source roots");

        // Pre-load and resolve every .cg file so cross-file proxy references
        // (e.g. a Counter task's `count_t` typedef defined in a sibling
        // Definitions bundle) are linked before per-file IR generation runs —
        // otherwise the typedef stays an unresolved proxy with no
        // eContainer/eResource and IR Vars end up with null types.
        irHandler.preloadAndResolve(cgUris);

        // `generateIRForFile` below only ever ADDS to <project>/.ir — nothing removes
        // an entry whose source has since been renamed or deleted, and
        // `loadAllIrEntities` then loads EVERY .ir in the directory. So a deleted
        // entity keeps being re-emitted as HDL, run after run, behind a "Success!"
        // banner. Measured by renaming one task: the old module reappeared in the
        // output tree with a FRESH mtime, and clearing verilog-gen did not help —
        // only deleting .ir did. See TRAPS T67.
        //
        // Cleaning first is safe because the loop below regenerates IR for EVERY .cg
        // in scope (this project plus its cg.deps roots), so nothing still reachable
        // from a source file can be lost. What it does drop is precisely the IR of a
        // file that no longer exists — the IR that must not be trusted. This mirrors
        // what the project-wide generateIR() path has always done; the per-file path
        // used here was the anomaly.
        ServerUtils.cleanDirectory(irDir);
        Files.createDirectories(Paths.get(irDir));

        // IR first and the blocking check after it -- the order is load-bearing (checking first broke
        // cross-file resolution in 8 projects, TRAPS T180) -- but a transform crash on code that check
        // then refuses (a bool added into a u4: NullPointerException) must not be printed FIRST, ahead
        // of the real errors. Its lines are held here and released below.
        irHandler.holdTransformPrints();
        for (String cgUri : cgUris) {
            try {
                List<String> irFiles = irHandler.generateIRForFile(cgUri, irDir);
                allIrFiles.addAll(irFiles);
            } catch (Exception e) {
                ServerUtils.debugLog("[HDL] Error generating IR: " + e.getMessage());
            }
        }
        // TRAPS T31: a request/reply pair's peer may be a task of a file compiled after this one
        irHandler.runRequestReplyChecks();

        ServerUtils.debugLog("[HDL] Generated " + allIrFiles.size() + " IR files");

        // Hard-fail on compile errors (syntax, linking, or a BLOCKING validation finding) in
        // any file whose HDL this run emits. A swallowed parse error silently drops a design
        // body, and a blocking finding marks code no back end builds correctly, so without this
        // the backend emits a degenerate or wrong module and still reports "Success!".
        //
        // Directory form: every .cg beneath the directory the caller named (TRAPS T62 -- the
        // check used to be skipped there). File form: every .cg of the file's PROJECT, because
        // the loop above made IR for all of them and every IR entity is emitted below. It used
        // to check the named file only, so a sibling with an impossible cast came out as
        // Verilog behind "Success!" and one with an untyped port crashed the emitter (TRAPS
        // T170) -- and `generate Top.cg` accepted what `generate .` refused. Validating the
        // whole project measured as free: UDP 2.60 s vs 2.68 s, RiscvSoC 4.02 s vs 4.09 s.
        // cg.deps roots outside the project/directory are NOT validated: a dependency is
        // another project, checked by its own build.
        // Real paths, like the URIs in cgUris: through a symlinked project the spelled path
        // matched no file, so no sibling was checked (TRAPS T190).
        Path targetPath = CgSourceSet.realPath(filePath);
        boolean targetIsDirectory = Files.isDirectory(targetPath);
        Path scope = targetIsDirectory ? targetPath : CgSourceSet.realPath(projectRoot);
        String namedUri = targetIsDirectory ? null : targetPath.toUri().toString();
        List<String> targetUris = new ArrayList<>();
        if (namedUri != null) {
            targetUris.add(namedUri);   // first, so its errors are listed first
        }
        for (String cgUri : cgUris) {
            if (CgSourceSet.isUnder(cgUri, scope) && !cgUri.equals(namedUri)) {
                targetUris.add(cgUri);
            }
        }

        List<String> targetErrors = new ArrayList<>();
        Set<String> filesWithErrors = new LinkedHashSet<>();
        for (String targetUri : targetUris) {
            ValidationHelper.ValidationResult targetValidation =
                    irHandler.validateFileResult(targetUri);
            // Non-blocking advisories (e.g. stricter-than-backend type narrowing): print them
            // but don't fail the build. File form prints the named file's only, as before --
            // the other files are checked for what BLOCKS, not re-reviewed.
            if (namedUri == null || targetUri.equals(namedUri)) {
                for (String warn : targetValidation.getWarnings()) {
                    Diagnostics.warning(warn);
                }
            }
            if (!targetValidation.getErrors().isEmpty()) {
                String errPath = ServerUtils.convertUriToPath(targetUri);
                filesWithErrors.add(errPath == null
                        ? targetUri : Paths.get(errPath).getFileName().toString());
                targetErrors.addAll(targetValidation.getErrors());
            }
        }
        // Refused: nothing is emitted, and a transform crash then is the refused code's consequence,
        // not a second error -- drop it (generate-ir skips such a file's IR altogether, T180).
        irHandler.releaseTransformPrints(targetErrors.isEmpty());
        return new CompileOutcome(irDir, allIrFiles, targetErrors, filesWithErrors, targetPath, namedUri);
    }
}
