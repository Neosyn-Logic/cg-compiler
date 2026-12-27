/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.io.FileWriter;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.resource.XtextResourceSet;

import com.google.inject.Provider;

/**
 * Shared utility methods for the Cx Language Server.
 *
 * Contains debug logging, path manipulation, and resource loading utilities.
 */
public final class ServerUtils {

    /** Enable verbose IR debug logging. Set -Dneosyn.debug.ir=true to enable. */
    private static final boolean DEBUG_ENABLED = Boolean.parseBoolean(
            System.getProperty("neosyn.debug.ir", "false"));

    private static final String LOG_FILE = System.getProperty("user.home") + "/neosyn-ir-debug.log";

    private ServerUtils() {
        // Utility class - no instantiation
    }

    /**
     * Log a debug message to the debug log file.
     * Thread-safe file writing with timestamps.
     */
    public static synchronized void debugLog(String message) {
        if (!DEBUG_ENABLED) return;
        try (PrintWriter pw = new PrintWriter(new FileWriter(LOG_FILE, true))) {
            pw.println("[" + LocalDateTime.now() + "] " + message);
        } catch (Exception e) {
            // Ignore logging failures
        }
    }

    /**
     * Find the project root directory from a file path.
     * Looks for .project file or src/ directory marker; failing those, derives
     * the package root from the file's own {@code package} declaration so that
     * cross-directory imports resolve (see {@link #findPackageRoot}).
     *
     * @param filePath Path to a file within the project
     * @return Project root path, or null if not found
     */
    public static String findProjectRoot(String filePath) {
        Path path = Paths.get(filePath);

        // Starting at getParent() is right for a FILE (.../A/src/pkg/Foo.cg begins the
        // walk at .../A/src/pkg) but wrong for a DIRECTORY: `generate <proj>` began the
        // walk one level ABOVE the project and resolved the root to its PARENT, so the
        // CLI compiled every SIBLING project it found there and wrote the whole lot to
        // <parent>/verilog-gen — outside the project the caller named. Measured: pointing
        // it at one project pulled in a sibling repo's sources and wrote 1658 files into
        // the directory above both. See TRAPS T63.
        boolean givenDirectory = Files.isDirectory(path);
        Path current = givenDirectory ? path : path.getParent();

        while (current != null) {
            Path projectFile = current.resolve(".project");
            if (Files.exists(projectFile)) {
                return current.toString();
            }

            // A directory CONTAINING src/ is a project root. Applied only when the caller
            // handed us a directory, so every file-path caller keeps its exact previous
            // resolution — IrGenerationHandler and SimulationHandler both pass files, and
            // ProjectRootResolutionTest pins that behaviour.
            // TRAPS T296: only the directory named counts, not its ancestors. A marker-less folder
            // (vscode-cg/examples/sha256) resolved to the first ANCESTOR holding a src/ (vscode-cg, whose
            // src/ is TypeScript), so generate compiled every .cg below that ancestor into it.
            if (givenDirectory && current.equals(path) && Files.isDirectory(current.resolve("src"))) {
                return current.toString();
            }

            // Check for src/ as marker if no .project
            if (current.getFileName() != null && "src".equals(current.getFileName().toString())) {
                return current.getParent().toString();
            }

            current = current.getParent();
        }

        // TRAPS T296: a directory with no marker at or above it is its own root (as T63 meant: the
        // folder named), never its parent or a root guessed from a directory "package".
        if (givenDirectory) {
            return path.toString();
        }

        // No .project / src marker: derive the root from the package declaration.
        // When directory names mirror the trailing package segments (e.g.
        // .../sha256/step1/Foo.cg with package com.neosyn.sha256.step1), the true
        // root is the parent-package directory (.../sha256/) — otherwise a sibling
        // bundle there (com.neosyn.sha256.SHACommon in .../sha256/SHACommon.cg) is
        // never loaded into the resource set and its imported symbols stay
        // unresolved proxies (null Variable → NPE in the transform).
        Path packageRoot = findPackageRoot(path);
        if (packageRoot != null) {
            return packageRoot.toString();
        }

        // Fallback: use parent of file directory
        return path.getParent() != null ? path.getParent().toString() : null;
    }

    /** Name of the per-project dependency manifest (one dependency root path per line). */
    public static final String DEPS_MANIFEST = "cg.deps";

    /**
     * Resolve the full set of source roots to compile for a project: the primary
     * root plus every project listed (transitively) in {@code cg.deps} manifests.
     *
     * <p>This is how a project cross-references another without copying sources.
     * A {@code cg.deps} file at a project root lists one dependency project root
     * per line (path relative to that manifest, or absolute; blank lines and
     * {@code #} comments ignored). Each referenced root's {@code .cg} files are
     * then loaded into the same resource set, so an {@code import} of a package
     * defined in a sibling project resolves exactly like an intra-project import.
     * Transitive and cycle-safe; the primary root is always first.
     */
    public static List<String> resolveSourceRoots(String primaryRoot) {
        List<String> roots = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(primaryRoot);
        while (!queue.isEmpty()) {
            String root = queue.poll();
            if (root == null) {
                continue;
            }
            Path rp;
            try {
                rp = Paths.get(root).toRealPath();
            } catch (Exception e) {
                rp = Paths.get(root).toAbsolutePath().normalize();
            }
            if (!visited.add(rp.toString())) {
                continue;
            }
            roots.add(rp.toString());

            Path manifest = rp.resolve(DEPS_MANIFEST);
            if (Files.isRegularFile(manifest)) {
                try {
                    for (String line : Files.readAllLines(manifest)) {
                        String entry = line.trim();
                        if (entry.isEmpty() || entry.startsWith("#")) {
                            continue;
                        }
                        Path dep = Paths.get(entry);
                        if (!dep.isAbsolute()) {
                            dep = rp.resolve(entry);
                        }
                        queue.add(dep.normalize().toString());
                    }
                } catch (Exception e) {
                    debugLog("[ROOT] Failed to read " + manifest + ": " + e.getMessage());
                }
            }
        }
        return roots;
    }

    /**
     * Collect the URIs of every {@code .cg} file under the given source roots
     * (hidden directories excluded), de-duplicated and order-preserving. Used to
     * build the compile set spanning a project and its {@code cg.deps}
     * dependencies.
     */
    public static List<String> collectCgUris(List<String> roots) {
        Set<String> uris = new LinkedHashSet<>();
        for (String root : roots) {
            Path rp = Paths.get(root);
            if (!Files.isDirectory(rp)) {
                continue;
            }
            try {
                uris.addAll(walkCgUris(rp));
            } catch (Exception e) {
                debugLog("[ROOT] Failed to walk source root " + root + ": " + e.getMessage());
            }
        }
        return new ArrayList<>(uris);
    }

    /**
     * The URIs of every {@code .cg} file under {@code root}, in walk order, skipping files inside a
     * hidden directory (and hidden files) BELOW {@code root}. The one walk generate, generate-ir and
     * simulate share. It used to test the ABSOLUTE path for a {@code "/."}, so a project anywhere
     * under a hidden directory ({@code ~/.local/...}, a dotted workspace folder) found no files at all
     * and every command failed with "No .cg files found" (TRAPS T189).
     */
    public static List<String> walkCgUris(Path root) throws java.io.IOException {
        // The REAL path: Files.walk does not enter a symlinked start directory, so a project
        // reached through a link found no files (TRAPS T190).
        Path base = CgSourceSet.realPath(root.toString());
        // A LOOSE-FILES folder (outside any project, holding .cg files of its own) does not own the
        // projects below it: walking into them made a loose file report, and refuse on, another
        // project's errors (TRAPS T193). A folder of projects only (T191) or any project is walked whole.
        boolean skipProjects = isLooseFolder(base);
        // TRAPS T297: a project marked by src/ ALONE (no .project) compiles only <root>/src/. Walking the
        // whole root compiled stale copies under build/ (a Maven-style src/main/cg app: duplicate
        // definitions; the cores' git-ignored RISC-V/build/**/*.cg broke RISC-V + RiscvSoC). A root marked
        // by .project (the test plugin: fixtures in tests/ beside a Java src/) is still walked whole.
        Path srcOnly = isSrcOnlyRoot(base) ? base.resolve("src") : null;
        // Plane #250 step 2: the same rule for a src-only project NESTED in a folder of projects (VS Code
        // opened on cg-ip-cores/): it contributes only its src/. Walked whole, RISC-V/build/**/*.cg made the
        // editor report "also defined" on 3 copies and their 3 originals. Only directories outside every
        // src/ tree qualify -- a folder inside src/ that happens to hold a src/ is source, not a project.
        Set<Path> nestedSrcOnly = new java.util.HashSet<>();
        int[] skipped = {0};
        String[] firstSkipped = {null};
        List<String> uris = new ArrayList<>();
        // Hidden directories are PRUNED, not entered and filtered: another command (or a parallel
        // build of a project that lists this one in cg.deps) may be rewriting this root's .ir, and
        // a directory vanishing mid-walk made Files.walk throw -- collectCgUris swallowed it and
        // the whole dependency root went missing ("Couldn't resolve reference", T190 harness).
        Files.walkFileTree(base, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path dir,
                    java.nio.file.attribute.BasicFileAttributes attrs) {
                boolean skip = !dir.equals(base) && (isHidden(dir) || (skipProjects && isProjectRoot(dir)));
                if (skip) {
                    return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                }
                if (nestedSrcOnly.contains(dir.getParent()) && !"src".equals(dir.getFileName().toString())) {
                    if (skipped[0]++ == 0) {
                        firstSkipped[0] = base.relativize(dir).toString() + "/";
                    }
                    return java.nio.file.FileVisitResult.SKIP_SUBTREE;   // a nested project's build/, docs/...
                }
                if (srcOnly == null && !dir.equals(base) && !underSrc(base, dir) && isSrcOnlyRoot(dir)) {
                    nestedSrcOnly.add(dir);
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path file,
                    java.nio.file.attribute.BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && file.toString().endsWith(".cg") && !isHidden(file)) {
                    if ((srcOnly != null && !file.startsWith(srcOnly)) || nestedSrcOnly.contains(file.getParent())) {
                        if (skipped[0]++ == 0) {
                            firstSkipped[0] = base.relativize(file).toString();
                        }
                    } else {
                        uris.add(file.toUri().toString());
                    }
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFileFailed(Path file, java.io.IOException e) {
                return java.nio.file.FileVisitResult.CONTINUE;   // vanished or unreadable: not ours to stop on
            }
        });
        if (skipped[0] > 0 && srcOnly == null && NOTED_SKIPS.add(base.toString())) {
            System.err.println("[neosyn] note: " + skipped[0] + " folder(s) or file(s) of the projects below " + base
                + " lie outside their src/ and are not compiled (e.g. " + firstSkipped[0] + "): a project marked by"
                + " src/ compiles only its src/ folder.");
        } else if (skipped[0] > 0 && NOTED_SKIPS.add(base.toString())) {
            System.err.println("[neosyn] note: " + skipped[0] + " .cg file(s) outside " + base.resolve("src")
                + " are not compiled (e.g. " + firstSkipped[0] + "): a project marked by src/ compiles only"
                + " its src/ folder. Move a file into src/ to include it.");
        }
        return uris;
    }

    /** Roots already given the T297 note, so a command that walks a root several times prints it once. */
    private static final Set<String> NOTED_SKIPS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * True when {@link #walkCgUris walkCgUris(root)} would include {@code file}: the same rules, asked of one
     * file instead of walking the whole root. A file not below {@code root} is not judged (true).
     *
     * <p>The editor needs it for a file the CLI never compiles but the user OPENED -- a stale copy under a
     * src-only project's build/, or one in a hidden folder. Xtext indexes every open document of the
     * workspace, so such a copy was compared with the real sources and reported "also defined" on the copy
     * AND on the original the CLI compiles cleanly (VS Code's Network View opened every .cg file of
     * cg-ip-cores, RISC-V/build/rv32im/synth/ included).
     */
    public static boolean isCompiledBelow(Path root, Path file) {
        Path base = CgSourceSet.realPath(root.toString());
        Path f = CgSourceSet.realPath(file.toString());
        Path parent = f.getParent();
        if (parent == null || !f.startsWith(base) || f.equals(base)) {
            return true;
        }
        if (isHidden(f)) {
            return false;
        }
        Path srcOnly = isSrcOnlyRoot(base) ? base.resolve("src") : null;
        if (srcOnly != null) {
            if (!f.startsWith(srcOnly)) {
                return false;
            }
        }
        boolean skipProjects = isLooseFolder(base);
        // The nested src-only project the walk last entered: only its src/ is entered further.
        Path nested = null;
        Path dir = base;
        if (!parent.equals(base)) {
            for (Path seg : base.relativize(parent)) {
                Path child = dir.resolve(seg);
                if (isHidden(child) || (skipProjects && isProjectRoot(child))) {
                    return false;
                }
                if (dir.equals(nested) && !"src".equals(seg.toString())) {
                    return false;
                }
                if (srcOnly == null && !underSrc(base, child) && isSrcOnlyRoot(child)) {
                    nested = child;
                }
                dir = child;
            }
        }
        return !parent.equals(nested);
    }

    /** True when some directory between {@code base} (excluded) and {@code dir} (included) is named {@code src}. */
    private static boolean underSrc(Path base, Path dir) {
        for (Path p : base.relativize(dir)) {
            if ("src".equals(p.toString())) {
                return true;
            }
        }
        return false;
    }

    /** True when {@code dir} is a project root marked by {@code src/} alone (no {@code .project}): TRAPS T297. */
    static boolean isSrcOnlyRoot(Path dir) {
        return Files.isDirectory(dir.resolve("src")) && !Files.exists(dir.resolve(".project"));
    }

    /** True when {@code dir} is a project root (marked by {@code .project} or a {@code src/}). */
    public static boolean isProjectRoot(Path dir) {
        return Files.exists(dir.resolve(".project")) || Files.isDirectory(dir.resolve("src"));
    }

    /** True when {@code dir} is a project root, or lies inside one or inside a {@code src/}. */
    public static boolean inProject(Path dir) {
        for (Path p = dir.toAbsolutePath().normalize(); p != null; p = p.getParent()) {
            if (isProjectRoot(p) || (p.getFileName() != null && "src".equals(p.getFileName().toString()))) {
                return true;
            }
        }
        return false;
    }

    /** The distinct marked project roots that own {@code uris}, sorted. */
    public static List<String> projectRootsOf(List<String> uris) {
        Set<String> roots = new java.util.TreeSet<>();
        for (String uri : uris) {
            String path = convertUriToPath(uri);
            String root = path == null ? null : findProjectRoot(path);
            if (root != null && isProjectRoot(Paths.get(root))) {
                roots.add(root);
            }
        }
        return new ArrayList<>(roots);
    }

    /** True when {@code dir} is outside any project and holds .cg files directly. */
    static boolean isLooseFolder(Path dir) {
        if (inProject(dir)) {
            return false;
        }
        try (java.util.stream.Stream<Path> children = Files.list(dir)) {
            return children.anyMatch(f -> f.toString().endsWith(".cg") && Files.isRegularFile(f) && !isHidden(f));
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static boolean isHidden(Path p) {
        return p.getFileName() != null && p.getFileName().toString().startsWith(".");
    }

    /**
     * Derives the package root directory for a {@code .cg} file by walking up
     * from the file's directory while each directory's name equals the
     * corresponding trailing segment of the file's {@code package} declaration.
     *
     * <p>For {@code .../sha256/step1/Foo.cg} declaring
     * {@code package com.neosyn.sha256.step1}, the {@code step1} and {@code sha256}
     * directories match the two trailing segments, so the root is {@code .../sha256/}.
     * When the immediate directory name does not match the last package segment
     * (no directory/package mirroring), this returns the file's own directory —
     * identical to the previous fallback, so unrelated layouts are unaffected.
     *
     * @param file path to a .cg file
     * @return the package root directory, or the file's directory if no package
     *         declaration is found
     */
    private static Path findPackageRoot(Path file) {
        Path dir = file.getParent();
        if (dir == null) {
            return null;
        }
        String pkg = readPackageName(file);
        if (pkg == null || pkg.isEmpty()) {
            // no `package` line: the package the compiler derives from the path (CgUtil.packageOf)
            pkg = com.neosyn.cg.CgUtil.packageFromPath(
                    org.eclipse.emf.common.util.URI.createFileURI(file.toAbsolutePath().toString()));
        }
        String[] segments = pkg.split("\\.");
        Path root = dir;
        Path cursor = dir;
        for (int i = segments.length - 1; i >= 0; i--) {
            if (cursor == null || cursor.getFileName() == null
                    || !cursor.getFileName().toString().equals(segments[i])) {
                break;
            }
            root = cursor;
            cursor = cursor.getParent();
        }
        return root;
    }

    /**
     * Reads the {@code package} declaration from a {@code .cg} file (the first
     * line beginning with {@code "package "}). Returns null if none is found.
     */
    private static String readPackageName(Path file) {
        try {
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.trim();
                if (trimmed.startsWith("package ")) {
                    String rest = trimmed.substring("package ".length()).trim();
                    int semi = rest.indexOf(';');
                    if (semi >= 0) {
                        rest = rest.substring(0, semi);
                    }
                    return rest.trim();
                }
            }
        } catch (Exception e) {
            debugLog("[ROOT] Failed to read package from " + file + ": " + e.getMessage());
        }
        return null;
    }

    /**
     * Clean a directory by deleting all files recursively.
     */
    public static void cleanDirectory(String dirPath) {
        Path dir = Paths.get(dirPath);
        if (!Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.compareTo(a)) // Reverse order to delete files before dirs
                .forEach(p -> {
                    try {
                        Files.delete(p);
                    } catch (Exception e) {
                        debugLog("[CLEAN] Failed to delete: " + p + " - " + e.getMessage());
                    }
                });
        } catch (Exception e) {
            debugLog("[CLEAN] Failed to clean directory: " + dirPath + " - " + e.getMessage());
        }
    }

    /**
     * Convert a URI string to a filesystem path.
     * Handles both file:// URIs and regular paths.
     */
    public static String convertUriToPath(String uriString) {
        if (uriString == null) {
            return null;
        }
        if (uriString.startsWith("file:")) {
            try {
                return Paths.get(java.net.URI.create(uriString)).toString();
            } catch (Exception e) {
                debugLog("[URI] Failed to convert URI: " + uriString + " - " + e.getMessage());
                // Strip file:// or file:/ prefix as fallback
                if (uriString.startsWith("file://")) {
                    return uriString.substring(7);
                }
                return uriString.substring(5);
            }
        }
        return uriString;
    }

    /**
     * Get an XtextResource from the given URI using the provided resource set.
     *
     * @param uri URI of the resource
     * @param resourceSetProvider Provider for XtextResourceSet
     * @return The loaded XtextResource, or null if not found
     */
    public static XtextResource getResource(URI uri, Provider<XtextResourceSet> resourceSetProvider) {
        try {
            XtextResourceSet resourceSet = resourceSetProvider.get();
            resourceSet.addLoadOption(XtextResource.OPTION_RESOLVE_ALL, Boolean.TRUE);
            return (XtextResource) resourceSet.getResource(uri, true);
        } catch (Exception e) {
            debugLog("[RESOURCE] Failed to load: " + uri + " - " + e.getMessage());
            return null;
        }
    }
}
