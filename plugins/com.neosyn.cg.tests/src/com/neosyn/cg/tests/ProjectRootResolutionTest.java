/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.neosyn.cg.ide.server.CgSourceFolder;
import com.neosyn.cg.ide.server.CgSourceSet;
import com.neosyn.cg.ide.server.ServerUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Guards {@link ServerUtils#findProjectRoot}, which drives the cross-file
 * resource walk for the LSP/CLI generate, IR and simulate paths.
 *
 * <p>Regression for the SHA-256 step1/step2 cross-directory import bug: a
 * {@code .cg} file in a sub-package directory (e.g. {@code .../sha256/step1/}
 * declaring {@code package com.neosyn.sha256.step1}) imports a bundle in the
 * parent-package directory ({@code com.neosyn.sha256.SHACommon} in
 * {@code .../sha256/}). The root must resolve to the parent-package directory
 * so the sibling bundle is loaded — otherwise its symbols stay unresolved
 * proxies and the transform NPEs ({@code Variable.eContainer()} on null).
 */
public class ProjectRootResolutionTest {

	private Path tmp;

	/** Creates the scratch directory each test builds its project tree in. */
	@Before
	public void setUp() throws IOException {
		tmp = Files.createTempDirectory("cg-root-test");
	}

	/** Removes the scratch tree so the tests leave nothing behind. */
	@After
	public void tearDown() throws IOException {
		if (tmp != null && Files.exists(tmp)) {
			Files.walk(tmp).sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.delete(p);
				} catch (IOException ignored) {
					// best-effort cleanup
				}
			});
		}
	}

	private Path writeCg(Path dir, String name, String pkg) throws IOException {
		Files.createDirectories(dir);
		Path file = dir.resolve(name);
		Files.write(file, ("package " + pkg + ";\n\ntask " + name.replace(".cg", "") + " {}\n").getBytes());
		return file;
	}

	/**
	 * A file in a sub-package directory must root at the parent-package
	 * directory so a sibling bundle there is co-loaded.
	 */
	@Test
	public void subdirectoryImportResolvesToPackageRoot() throws IOException {
		Path sha256 = tmp.resolve("sha256");
		writeCg(sha256, "SHACommon.cg", "com.neosyn.sha256");
		Path step1 = writeCg(sha256.resolve("step1"), "SHA256_step1.cg", "com.neosyn.sha256.step1");

		assertEquals(sha256.toString(), ServerUtils.findProjectRoot(step1.toString()));
	}

	/**
	 * The parent-package file itself stays anchored at the package root
	 * (unchanged from the previous behaviour).
	 */
	@Test
	public void siblingFileStaysAtPackageRoot() throws IOException {
		Path sha256 = tmp.resolve("sha256");
		Path common = writeCg(sha256, "SHACommon.cg", "com.neosyn.sha256");

		assertEquals(sha256.toString(), ServerUtils.findProjectRoot(common.toString()));
	}

	/**
	 * A two-level-deep sub-package directory walks all the way up to the
	 * common package-prefix directory.
	 */
	@Test
	public void deepSubdirectoryResolvesToTopMatchingDirectory() throws IOException {
		Path sha256 = tmp.resolve("sha256");
		Path leaf = writeCg(sha256.resolve("step2").resolve("inner"), "Deep.cg",
				"com.neosyn.sha256.step2.inner");

		assertEquals(sha256.toString(), ServerUtils.findProjectRoot(leaf.toString()));
	}

	/**
	 * When the directory name does not mirror the trailing package segment,
	 * the file's own directory is used — identical to the previous fallback,
	 * so unrelated layouts are unaffected.
	 */
	@Test
	public void nonMirroringLayoutUsesFileDirectory() throws IOException {
		Path dir = tmp.resolve("examples");
		Path file = writeCg(dir, "Foo.cg", "com.example.foo");

		assertEquals(dir.toString(), ServerUtils.findProjectRoot(file.toString()));
	}

	/** A {@code .project} marker takes precedence over package-based resolution. */
	@Test
	public void projectFileMarkerTakesPrecedence() throws IOException {
		Path proj = tmp.resolve("proj");
		Files.createDirectories(proj);
		Files.write(proj.resolve(".project"), "<projectDescription/>".getBytes());
		Path file = writeCg(proj.resolve("sha256").resolve("step1"), "X.cg",
				"com.neosyn.sha256.step1");

		assertEquals(proj.toString(), ServerUtils.findProjectRoot(file.toString()));
	}

	/** A {@code src/} marker takes precedence and roots at its parent. */
	@Test
	public void srcMarkerTakesPrecedence() throws IOException {
		Path proj = tmp.resolve("proj");
		Path file = writeCg(proj.resolve("src").resolve("com").resolve("neosyn"), "X.cg",
				"com.neosyn");

		assertEquals(proj.toString(), ServerUtils.findProjectRoot(file.toString()));
	}

	/**
	 * A DIRECTORY argument roots at that directory, not its parent.
	 * Before this, `generate <proj>` began the walk one level above the project and
	 * resolved to the parent, so the CLI compiled sibling projects and wrote output
	 * outside the project it was given.
	 */
	@Test
	public void directoryArgumentRootsAtItselfNotParent() throws IOException {
		Path parent = tmp.resolve("workspace");
		Path proj = parent.resolve("A");
		writeCg(proj.resolve("src").resolve("pa"), "Alpha.cg", "pa");
		// a sibling project that must NOT capture the root
		writeCg(parent.resolve("B").resolve("src").resolve("pb"), "Beta.cg", "pb");

		assertEquals(proj.toString(), ServerUtils.findProjectRoot(proj.toString()));
	}

	/**
	 * A marker-less DIRECTORY roots at itself, even when an ANCESTOR holds a src/ (here a
	 * TypeScript one, as vscode-cg/src). It resolved to that ancestor, so `generate examples/sha256`
	 * compiled every .cg below vscode-cg -- builtin-cg/Fifo.cg, examples/test.cg -- into sha256's output.
	 */
	@Test
	public void markerlessDirectoryIgnoresAnAncestorsSrc() throws IOException {
		Path ext = tmp.resolve("vscode-cg");
		Files.createDirectories(ext.resolve("src"));
		Files.write(ext.resolve("src").resolve("extension.ts"), "export {};\n".getBytes());
		writeCg(ext.resolve("builtin-cg"), "Fifo.cg", "std.fifo");
		writeCg(ext.resolve("examples"), "Other.cg", "com.example.test");
		Path sha256 = ext.resolve("examples").resolve("sha256");
		writeCg(sha256, "SHACommon.cg", "com.neosyn.sha256");
		writeCg(sha256.resolve("step1"), "SHA256_step1.cg", "com.neosyn.sha256.step1");

		assertEquals(sha256.toString(), ServerUtils.findProjectRoot(sha256.toString()));
		List<String> uris = CgSourceSet.forPath(sha256.toString()).uris();
		assertEquals(2, uris.size());
		assertTrue(uris.stream().allMatch(u -> u.contains("/sha256/")));
		// the ancestor named itself still roots there (its own src/ marker)
		assertEquals(ext.toString(), ServerUtils.findProjectRoot(ext.toString()));
	}

	/**
	 * A project marked by src/ alone compiles only its src/. a Maven-style app
	 * (`generate src/main/cg`) rooted at the app folder and compiled the stale copies under build/
	 * too (duplicate definitions). The root itself is unchanged: outputs and imports still hang off it.
	 * A root marked by .project keeps the whole-root walk (the test plugin's tests/ beside a Java src/).
	 */
	@Test
	public void srcMarkedProjectCompilesOnlyItsSrc() throws IOException {
		Path app = tmp.resolve("rgmiiMac");
		Path mac = writeCg(app.resolve("src").resolve("main").resolve("cg").resolve("mac"), "MacRx.cg", "mac");
		Path macDir = app.resolve("build").resolve("repro").resolve("src").resolve("main").resolve("cg").resolve("mac");
		writeCg(macDir, "MacRx.cg", "mac");
		writeCg(app, "Stray.cg", "stray");

		Path asked = app.resolve("src").resolve("main").resolve("cg");
		assertEquals(app.toString(), ServerUtils.findProjectRoot(asked.toString()));
		assertEquals(List.of(mac.toUri().toString()), CgSourceSet.forPath(asked.toString()).uris());
		assertEquals(List.of(mac.toUri().toString()), ServerUtils.walkCgUris(app));

		// the same layout marked by .project: walked whole, as before
		Path eclipse = tmp.resolve("plugin");
		writeCg(eclipse.resolve("src"), "Main.cg", "m");
		writeCg(eclipse.resolve("tests"), "Fixture.cg", "f");
		Files.write(eclipse.resolve(".project"), "<projectDescription/>\n".getBytes());
		assertEquals(2, ServerUtils.walkCgUris(eclipse).size());
	}

	/**
	 * The EDITOR indexes the files the CLI compiles. A {@code src/}-marked root's stale
	 * {@code build/} copy and a hidden folder are left out of {@link CgSourceFolder}, so the editor no
	 * longer reports "also defined" on the copy and its original; and the URIs keep the workspace
	 * folder's spelling (its trailing '/' once gave .../app//src/..., a second resource per file).
	 */
	@Test
	public void editorSourceFolderIndexesTheCliFileSet() throws IOException {
		Path app = tmp.resolve("rv");
		Path cpu = writeCg(app.resolve("src").resolve("core"), "Cpu.cg", "core");
		writeCg(app.resolve("build").resolve("synth"), "Cpu.cg", "core");
		writeCg(app.resolve(".trap").resolve("core"), "Draft.cg", "core");

		// the project as VS Code's workspace folder hands it over: a URI ending in '/'
		org.eclipse.emf.common.util.URI folderUri = org.eclipse.emf.common.util.URI
				.createURI(app.toUri().toString());
		assertTrue(folderUri.hasTrailingPathSeparator());
		org.eclipse.xtext.workspace.FileProjectConfig project = new org.eclipse.xtext.workspace.FileProjectConfig(
				folderUri, "rv");
		CgSourceFolder folder = new CgSourceFolder(project, ".");
		List<org.eclipse.emf.common.util.URI> all = folder.getAllResources(null);
		assertEquals(1, all.size());
		assertEquals(org.eclipse.emf.common.util.URI.createURI(cpu.toUri().toString()), all.get(0));
		assertEquals(ServerUtils.walkCgUris(app), List.of(all.get(0).toString()));
	}

	/**
	 * VS Code opened on a FOLDER OF PROJECTS (cg-ip-cores/). A src-only project nested in
	 * it contributes only its src/: RISC-V/build/rv32im/synth/*.cg made the editor report "also defined" on
	 * 3 copies and their 3 originals. A .project-marked sibling is still walked whole, and a folder INSIDE a
	 * src/ tree that holds its own src/ is source, not a project: nothing in it is dropped.
	 */
	@Test
	public void nestedSrcOnlyProjectsContributeOnlyTheirSrc() throws IOException {
		Path cores = tmp.resolve("cores");
		Path cpu = writeCg(cores.resolve("RISC-V").resolve("src").resolve("core"), "Cpu.cg", "core");
		writeCg(cores.resolve("RISC-V").resolve("build").resolve("synth"), "Cpu.cg", "core");
		writeCg(cores.resolve("RISC-V"), "Stray.cg", "stray");
		writeCg(cores.resolve(".trap"), "Draft.cg", "core");
		Path deepDir = cores.resolve("UART").resolve("src").resolve("gen").resolve("src").resolve("x");
		Path deep = writeCg(deepDir, "Deep.cg", "x");
		Path deepSibling = writeCg(cores.resolve("UART").resolve("src").resolve("gen").resolve("other"), "Sib.cg", "x");
		Path plugin = cores.resolve("plugin");
		Path main = writeCg(plugin.resolve("src"), "Main.cg", "m");
		Path fixture = writeCg(plugin.resolve("tests"), "Fixture.cg", "f");
		Files.write(plugin.resolve(".project"), "<projectDescription/>\n".getBytes());

		java.util.Set<String> got = new java.util.HashSet<>(ServerUtils.walkCgUris(cores));
		java.util.Set<String> want = new java.util.HashSet<>();
		for (Path p : List.of(cpu, deep, deepSibling, main, fixture)) {
			want.add(p.toUri().toString());
		}
		assertEquals(want, got);

		// Control: the nested project opened ON ITS OWN still gives the same single file
		assertEquals(List.of(cpu.toUri().toString()), ServerUtils.walkCgUris(cores.resolve("RISC-V")));
	}

	/** The src/ directory itself still roots at its parent when passed directly. */
	@Test
	public void srcDirectoryArgumentRootsAtParent() throws IOException {
		Path proj = tmp.resolve("proj2");
		Path src = proj.resolve("src");
		writeCg(src.resolve("pa"), "Alpha.cg", "pa");

		assertEquals(proj.toString(), ServerUtils.findProjectRoot(src.toString()));
	}

	/**
	 * A project UNDER a hidden directory (~/.local/..., a dotted workspace folder) finds its
	 * files. The walk tested the absolute path for "/.", so it found none and generate, generate-ir
	 * and simulate all failed with "No .cg files found".
	 */
	@Test
	public void projectUnderHiddenDirectoryFindsItsFiles() throws IOException {
		Path proj = tmp.resolve(".hidden").resolve("proj");
		Path alpha = writeCg(proj.resolve("src").resolve("pa"), "Alpha.cg", "pa");

		List<String> uris = ServerUtils.walkCgUris(proj);
		assertEquals(List.of(alpha.toUri().toString()), uris);
		assertEquals(uris, ServerUtils.collectCgUris(List.of(proj.toString())));
	}

	/** Hidden directories and files BELOW the root stay excluded (.ir, .git, editor backups). */
	@Test
	public void hiddenEntriesBelowTheRootAreSkipped() throws IOException {
		Path proj = tmp.resolve("proj3");
		Path alpha = writeCg(proj.resolve("src").resolve("pa"), "Alpha.cg", "pa");
		writeCg(proj.resolve(".ir").resolve("pa"), "Stale.cg", "pa");
		writeCg(proj.resolve("src").resolve(".git"), "Obj.cg", "pa");
		writeCg(proj.resolve("src").resolve("pa"), ".Alpha.cg", "pa");

		List<String> uris = ServerUtils.walkCgUris(proj);
		assertEquals(List.of(alpha.toUri().toString()), uris);
		assertTrue(uris.stream().noneMatch(u -> u.contains("/.")));
	}

	/**
	 * A folder of LOOSE files (no .project, no src/) does not own a project below it -- a loose
	 * file reported, and refused on, that project's errors. A folder holding only projects (the shape of a
	 * folder of projects) is still walked into every one of them.
	 */
	@Test
	public void looseFolderSkipsTheProjectsBelowIt() throws IOException {
		Path loose = tmp.resolve("loose");
		Path scratch = writeCg(loose, "Scratch.cg", "s");
		writeCg(loose.resolve("helpers"), "Helper.cg", "s.helpers");
		Path sub = loose.resolve("Sub");
		writeCg(sub.resolve("src").resolve("pb"), "Broken.cg", "pb");
		Files.createFile(sub.resolve(".project"));
		List<String> uris = ServerUtils.walkCgUris(loose);
		assertEquals(2, uris.size());
		assertTrue(uris.contains(scratch.toUri().toString()));
		assertTrue(uris.stream().noneMatch(u -> u.contains("/Sub/")));

		Path ws = tmp.resolve("ws");
		writeCg(ws.resolve("A").resolve("src").resolve("pa"), "A.cg", "pa");
		writeCg(ws.resolve("B").resolve("src").resolve("pb"), "B.cg", "pb");
		assertEquals(2, ServerUtils.walkCgUris(ws).size());
	}

	/**
	 * A project reached through a SYMLINK (macOS /tmp and $TMPDIR are links) finds its files,
	 * and its siblings count as in the project. Files.walk did not enter the linked start directory
	 * (simulate, generate-ir: "No .cg files found"), and generate compared the real file paths with
	 * the root as spelled, so no sibling was checked and a blocking error was built behind "Success!".
	 */
	@Test
	public void projectThroughASymlinkFindsAndOwnsItsFiles() throws IOException {
		Path real = tmp.resolve("real");
		writeCg(real.resolve("src").resolve("pa"), "Alpha.cg", "pa");
		writeCg(real.resolve("src").resolve("pa"), "Beta.cg", "pa");
		Files.createFile(real.resolve(".project"));
		Path link = Files.createSymbolicLink(tmp.resolve("link"), real);

		assertEquals(2, ServerUtils.walkCgUris(link).size());
		CgSourceSet set = CgSourceSet.forPath(link.resolve("src").resolve("pa").resolve("Alpha.cg").toString());
		assertEquals(2, set.uris().size());
		assertTrue(set.uris().stream().allMatch(set::inProject));
	}
}
