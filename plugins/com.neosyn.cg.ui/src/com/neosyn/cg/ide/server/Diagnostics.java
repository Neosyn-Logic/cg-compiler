/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

/**
 * Every {@code [neosyn]} line the compiler prints goes through here (REFACTOR 2.2: seventeen
 * {@code System.err.println} sites in four handlers, each spelling the prefix itself).
 *
 * <p>The text is an INTERFACE: the CLI user, the VS Code output channel and the agent kit all read
 * stderr, and the kit parses {@code [neosyn] File.cg:line: message} and
 * {@code [neosyn] warning: ...} lines (feedback_compiler §55). Change a spelling here and the kit's
 * suite must run against the new jar.
 */
public final class Diagnostics {

    /** What starts every line. */
    public static final String PREFIX = "[neosyn] ";

    /** Lines printed so far, while {@link #printEachOnce} is on; null = print every call. */
    private static volatile java.util.Set<String> printed;

    private Diagnostics() {
    }

    /**
     * From now on print each distinct line once. For a CLI command, which is one compile: the same
     * error used to reach the reader from the IR pass AND from the command's own report (simulate
     * listed every refused error twice, REFACTOR 2.2b). Never on in the language server, whose one
     * process serves every request.
     */
    public static void printEachOnce() {
        printed = java.util.concurrent.ConcurrentHashMap.newKeySet();
    }

    /** The line for {@code message}, as {@link #print} would write it. */
    public static String line(String message) {
        return PREFIX + message;
    }

    /** One finding, normally {@code File.cg:line: message}. */
    public static void print(String message) {
        String line = line(message);
        java.util.Set<String> seen = printed;
        if (seen == null || seen.add(line)) {
            System.err.println(line);
        }
    }

    /** An advisory that does not stop the build. */
    public static void warning(String message) {
        print("warning: " + message);
    }
}
