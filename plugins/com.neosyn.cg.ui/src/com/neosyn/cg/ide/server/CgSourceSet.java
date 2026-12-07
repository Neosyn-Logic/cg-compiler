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
import java.nio.file.Paths;
import java.util.List;

/**
 * The .cg files a command compiles: every file of the project that owns a path, then every file
 * of the projects its {@code cg.deps} name (REFACTOR 2.1: generate and simulate each rebuilt this
 * from {@link ServerUtils#findProjectRoot} + {@link ServerUtils#resolveSourceRoots} +
 * {@link ServerUtils#collectCgUris}, and each tested "is this file in the project" its own way).
 *
 * <p>Every path it hands out or compares is a REAL path. The file list always was (the source
 * roots go through {@code toRealPath}), but the project test compared those against the root as
 * the caller spelled it -- so through a symlinked project (macOS {@code /tmp} and
 * {@code $TMPDIR} are symlinks) no sibling counted as in the project and generate built a
 * sibling's blocking error behind "Success!" (TRAPS T190).
 */
public final class CgSourceSet {

    private final String root;
    private final Path realRoot;
    private final List<String> uris;

    private CgSourceSet(String root) {
        this.root = root;
        this.realRoot = root == null ? null : realPath(root);
        this.uris = root == null ? List.of() : ServerUtils.collectCgUris(ServerUtils.resolveSourceRoots(root));
    }

    /** The source set of the project that owns {@code path} (a .cg file or a directory). */
    public static CgSourceSet forPath(String path) {
        return new CgSourceSet(ServerUtils.findProjectRoot(path));
    }

    /** The source set of the project rooted at {@code root} (already resolved). */
    public static CgSourceSet forRoot(String root) {
        return new CgSourceSet(root);
    }

    /** The project root as {@link ServerUtils#findProjectRoot} found it; outputs hang off it. */
    public String root() {
        return root;
    }

    /** Every .cg URI: the project's files first, then each cg.deps root's, no duplicates. */
    public List<String> uris() {
        return uris;
    }

    /** True when {@code uri} is a file of this project (under its root), not of a dependency. */
    public boolean inProject(String uri) {
        return realRoot != null && isUnder(uri, realRoot);
    }

    /** True when {@code uri} lies under {@code dir} (a real path, see {@link #realPath}). */
    public static boolean isUnder(String uri, Path dir) {
        String path = ServerUtils.convertUriToPath(uri);
        return path != null && realPath(path).startsWith(dir);
    }

    /** The real path when it exists, else the absolute normalised one. */
    public static Path realPath(String path) {
        Path p = Paths.get(path);
        try {
            return p.toRealPath();
        } catch (Exception e) {
            return p.toAbsolutePath().normalize();
        }
    }
}
