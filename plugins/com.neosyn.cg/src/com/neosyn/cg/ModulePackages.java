/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg;

import com.neosyn.cg.cg.Module;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.emf.common.util.URI;

/**
 * Finds the package of a C⏚ file that declares none. {@code package} is optional in a file, and models often
 * leave it out; every reader of a module's package goes through {@link CgUtil#packageOf(Module)}, never
 * {@link Module#getPackage()} (which is the parsed text, null when absent).
 */
final class ModulePackages {

	private static final Pattern PACKAGE_LINE = Pattern.compile(
			"^\\s*package\\s+([A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*)\\s*;", Pattern.MULTILINE);

	private static final String DEFAULT_PACKAGE = "main";

	private ModulePackages() {
	}

	/**
	 * The package a module declares or, failing that, the one {@link #fromPath} gives.
	 *
	 * @see CgUtil#packageOf(Module)
	 */
	static String of(Module module) {
		String declared = module.getPackage();
		if (declared != null && !declared.isEmpty()) {
			return declared;
		}
		return module.eResource() == null ? DEFAULT_PACKAGE : fromPath(module.eResource().getURI());
	}

	/**
	 * The package a file gets when it declares none: the one the OTHER files of its folder declare, so a file a
	 * model adds to an existing project joins it (the most common one if they disagree, then the first by name).
	 * When none of them declares one, the one its PATH gives: the folders below the nearest {@code src} folder,
	 * as in Java; a file directly in {@code src}, or under no {@code src}, takes the name of the folder holding it
	 * ({@code src}'s parent for the former). Two files of one folder thus always share a package and see each
	 * other.
	 */
	static String fromPath(URI uri) {
		String mates = declaredByFolderMates(uri);
		if (mates != null) {
			return mates;
		}

		List<String> folders = new ArrayList<>(uri.segmentsList());
		if (!folders.isEmpty()) {
			// The last segment is the file itself.
			folders.remove(folders.size() - 1);
		}

		StringBuilder pkg = new StringBuilder();
		for (String segment : packageSegments(folders)) {
			if (pkg.length() > 0) {
				pkg.append('.');
			}
			pkg.append(identifierOf(segment));
		}
		return pkg.length() == 0 ? DEFAULT_PACKAGE : pkg.toString();
	}

	/** The folders that name the package: those below the last {@code src}, else the one holding the file. */
	private static List<String> packageSegments(List<String> folders) {
		int src = folders.lastIndexOf("src");
		if (src >= 0 && src < folders.size() - 1) {
			return folders.subList(src + 1, folders.size());
		}
		if (src >= 0) {
			return src > 0 ? folders.subList(src - 1, src) : List.of();
		}
		return folders.isEmpty() ? List.of() : folders.subList(folders.size() - 1, folders.size());
	}

	/** A folder name as a Java identifier: other characters become underscores, a leading digit gets one. */
	private static String identifierOf(String segment) {
		String id = URI.decode(segment).replaceAll("[^A-Za-z0-9_]", "_");
		if (id.isEmpty() || Character.isDigit(id.charAt(0))) {
			id = "_" + id;
		}
		return id;
	}

	/**
	 * The package the other .cg files of {@code uri}'s folder declare, read from DISK (so the answer does not
	 * depend on which files a build happens to have loaded yet), or null.
	 */
	private static String declaredByFolderMates(URI uri) {
		if (!uri.isFile()) {
			return null;
		}

		File self = new File(uri.toFileString());
		File folder = self.getAbsoluteFile().getParentFile();
		File[] mates = folder == null ? null : folder.listFiles(
				file -> file.isFile() && file.getName().endsWith(".cg") && !file.getName().equals(self.getName()));
		if (mates == null) {
			return null;
		}

		// A sorted list makes a tie go to the first file by name.
		Arrays.sort(mates);
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (File mate : mates) {
			String declared = packageDeclaredBy(mate);
			if (declared != null) {
				counts.merge(declared, 1, Integer::sum);
			}
		}
		return mostCommon(counts);
	}

	/** The package of {@code file}, or null when it declares none or cannot be read. */
	private static String packageDeclaredBy(File file) {
		try {
			String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
			Matcher matcher = PACKAGE_LINE.matcher(withoutComments(text));
			return matcher.find() ? matcher.group(1) : null;
		} catch (IOException | RuntimeException e) {
			// Unreadable: it declares nothing we can see.
			return null;
		}
	}

	private static String mostCommon(Map<String, Integer> counts) {
		String best = null;
		for (Map.Entry<String, Integer> entry : counts.entrySet()) {
			if (best == null || entry.getValue() > counts.get(best)) {
				best = entry.getKey();
			}
		}
		return best;
	}

	/** {@code text} with its comments blanked, so `// package x;` in a header is not read. */
	private static String withoutComments(String text) {
		return text.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", "");
	}
}
