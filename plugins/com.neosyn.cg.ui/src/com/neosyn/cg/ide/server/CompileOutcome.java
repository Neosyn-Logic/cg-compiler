/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * What {@link CompilePipeline#compile} produced: the IR it wrote and the blocking errors it found.
 * A command reads it to decide what to say; the pipeline itself refuses nothing and says nothing
 * about the errors (REFACTOR 2.3).
 */
public final class CompileOutcome {

    /** {@code <project>/.ir}, cleaned and refilled. */
    public final String irDir;
    /** Every .ir file written, over the project and its cg.deps roots. */
    public final List<String> irFiles;
    /** Every blocking error in scope, the named file's first. Empty = the build may go on. */
    public final List<String> errors;
    /** The file names those errors are in, in the order found. */
    public final Set<String> filesWithErrors;
    /** The path the caller named, as a real path. */
    public final Path target;
    /** The named FILE's URI; null when a directory was named. */
    public final String namedUri;

    CompileOutcome(String irDir, List<String> irFiles, List<String> errors, Set<String> filesWithErrors,
            Path target, String namedUri) {
        this.irDir = irDir;
        this.irFiles = irFiles;
        this.errors = errors;
        this.filesWithErrors = filesWithErrors;
        this.target = target;
        this.namedUri = namedUri;
    }

    /** True when a blocking error means nothing may be built from this IR. */
    public boolean refused() {
        return !errors.isEmpty();
    }
}
