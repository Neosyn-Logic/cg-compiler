/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.core.util;

import static com.neosyn.core.ICoreConstants.FILE_EXT_IR;
import static com.neosyn.core.ICoreConstants.FOLDER_IR;
import static com.neosyn.core.IProperties.IMPL_BUILTIN;
import static com.neosyn.core.IProperties.IMPL_EXTERNAL;
import static com.neosyn.core.IProperties.PROP_DEPENDENCIES;
import static com.neosyn.core.IProperties.PROP_FILE;
import static com.neosyn.core.IProperties.PROP_IMPLEMENTATION;
import static com.neosyn.core.IProperties.PROP_TYPE;

import com.google.common.base.Function;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.neosyn.core.NeosynCore;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.util.IrUtil;
import java.nio.file.Paths;
import java.util.Arrays;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;

/**
 * This class defines utility methods to find .ir files from qualified class names (as well as the
 * other way around).
 * 
 */
public final class CoreUtil {

	private CoreUtil() {
		// Static helpers only.
	}

	/**
	 * Ensures that the file at the location given by path has the same case as represented by the
	 * underlying file system. If that's not the case, deletes the file. This avoids any exception
	 * related to "case variants" and makes sure that case remains consistent between file system
	 * representation and Eclipse representation. Necessary for case-insensitive file systems like
	 * Windows.
	 * 
	 * @param path
	 *            path to a file
	 */
	public static void ensureCaseConsistency(IPath path) {
		try {
			IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
			IFile file = root.getFile(path);
			IFileStore store = EFS.getStore(file.getLocationURI());
			String localName = store.fetchInfo().getName();
			if (!file.getName().equals(localName)) {
				// case difference: remove file with old case
				file.getParent().getFile(new Path(localName)).delete(true, null);
			}
		} catch (CoreException e) {
			NeosynCore.log(e);
		}
	}

	/**
	 * Returns the dependencies of the given entity.
	 * 
	 * @param entity
	 *            an entity
	 * @return a JSON array, empty if the entity has no dependencies
	 */
	private static JsonArray getDependencies(JsonObject implementation) {
		if (implementation != null) {
			JsonElement dependencies = implementation.get(PROP_DEPENDENCIES);
			if (dependencies != null && dependencies.isJsonArray()) {
				return dependencies.getAsJsonArray();
			}
		}
		return new JsonArray();
	}

	/**
	 * Returns the name of the given filename with ".exe" appended if we're on Windows...
	 * 
	 * @param fileName
	 *            name of an executable file
	 * @return the file name, with ".exe" appended on Windows
	 */
	public static String getExecutable(String fileName) {
		return getExecutable(fileName, ".exe");
	}

	/**
	 * Returns the name of the given filename with <code>fileExit</code> appended if we're on
	 * Windows...
	 * 
	 * @param fileName
	 *            name of an executable file
	 * @param fileExt
	 *            a Windows executable file extension like .exe or .bat
	 * @return the file name, with the extension appended on Windows
	 */
	public static String getExecutable(String fileName, String fileExt) {
		if (Platform.isRunning()) {
			if (Platform.OS_WIN32.equals(Platform.getOS())) {
				return fileName + fileExt;
			}
		} else if (System.getProperty("os.name").startsWith("Windows")) {
			return fileName + fileExt;
		}
		return fileName;
	}

	/**
	 * Returns the file in the given project, folder, with the given class name and file extension.
	 * Does not check for existence of the given file.
	 * 
	 * @param project
	 *            a project
	 * @param folder
	 *            folder in which to look for
	 * @param className
	 *            class name of the file this method will look for
	 * @param fileExt
	 *            file extension
	 * @return an {@link IFile}
	 */
	private static IFile getFile(IProject project, String folder, String className,
			String fileExt) {
		String name = IrUtil.getFile(className);
		String fileName = folder + "/" + name + "." + fileExt;
		return project.getFile(fileName);
	}

	/**
	 * Returns a list of file list for the given entity. If the entity has a built-in or external
	 * implementation, the list begins with dependencies.
	 * 
	 * @param entity
	 *            an entity
	 * @return the file names
	 */
	public static Iterable<String> getFileList(Entity entity) {
		JsonObject implementation = getImplementation(entity);
		Iterable<String> deps = Iterables.transform(getDependencies(implementation),
				new Function<JsonElement, String>() {
					@Override
					public String apply(JsonElement dependency) {
						return dependency.getAsString();
					}
				});

		if (isExternal(entity)) {
			// implementation external: expecting a "file" property
			String file = implementation.get(PROP_FILE).getAsString();
			return Iterables.concat(deps, Arrays.asList(file));
		}

		String name = entity.getName();
		if (name == null) {
			return deps;
		}
		return Iterables.concat(deps, ImmutableSet.of(name));
	}

	/**
	 * Returns the value of the 'implementation' property of the given entity as a JSON object.
	 * 
	 * @param entity
	 *            an entity
	 * @return a JSON object, or <code>null</code> if the entity has no implementation property
	 */
	public static JsonObject getImplementation(Entity entity) {
		JsonObject properties = entity.getProperties();
		if (properties == null) {
			return null;
		}
		JsonElement implementation = properties.get(PROP_IMPLEMENTATION);
		if (implementation != null && implementation.isJsonObject()) {
			return implementation.getAsJsonObject();
		}
		return null;
	}

	/**
	 * Returns the .ir file in the given project with the given class name. Does not check for
	 * existence of the given file.
	 * 
	 * @param project
	 *            a project
	 * @param className
	 *            class name of the .ir file this method will look for
	 * @return an {@link IFile}
	 */
	public static IFile getIrFile(IProject project, String className) {
		return getFile(project, FOLDER_IR, className, FILE_EXT_IR);
	}

	/**
	 * Returns a new path that is built from <code>path</code>, except that it is relative to
	 * <code>root</code>. The <code>root</code> path must be a subset of <code>path</code>.
	 * 
	 * @param root
	 *            root path
	 * @param path
	 *            file path
	 * @return a new path
	 */
	public static IPath getRelative(IPath root, IPath path) {
		int count = path.matchingFirstSegments(root);
		return path.removeFirstSegments(count);
	}

	/**
	 * Returns the relative path from <code>source</code> to <code>target</code> .
	 * 
	 * @param source
	 *            source path
	 * @param target
	 *            target path
	 * @return a path that represents the relative path from source to target
	 */
	public static IPath getRelative(IResource source, IResource target) {
		java.nio.file.Path from = Paths.get(source.getLocation().toString());
		java.nio.file.Path to = Paths.get(target.getLocation().toString());
		String path = from.relativize(to).toString();
		// make path portable so it can be used anywhere
		return new Path(path);
	}

	/**
	 * Returns <code>true</code> if the given entity has an implementation whose type is builtin.
	 * 
	 * @param entity
	 *            an entity
	 * @return a boolean
	 */
	public static boolean isBuiltin(Entity entity) {
		if (entity == null) {
			return false;
		}
		JsonObject implementation = getImplementation(entity);
		return implementation != null && IMPL_BUILTIN.equals(implementation.get(PROP_TYPE));
	}

	/**
	 * Returns <code>true</code> if the given entity has an implementation whose type is external.
	 * 
	 * @param entity
	 *            an entity
	 * @return a boolean
	 */
	public static boolean isExternal(Entity entity) {
		if (entity == null) {
			return false;
		}
		JsonObject implementation = getImplementation(entity);
		return implementation != null && IMPL_EXTERNAL.equals(implementation.get(PROP_TYPE));
	}

	/**
	 * Returns <code>true</code> if the given entity needs to be instantiated by a test DPN.
	 * 
	 * @param entity
	 *            an entity
	 * @return whether a wrapper is needed
	 */
	public static boolean needsWrapper(Entity entity) {
		return entity instanceof Actor || !entity.getInputs().isEmpty()
				|| !entity.getOutputs().isEmpty();
	}

}
