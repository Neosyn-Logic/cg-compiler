/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.util;

import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * This class contains helper methods for Ecore models.
 * 
 * @author Herve Yviquel
 * 
 */
public final class EcoreHelper {

	private EcoreHelper() {
		// Static helpers only.
	}

	/**
	 * If object is already contained, returns a copy of it.
	 * 
	 * @param object
	 *            an object
	 * @return <code>object</code> itself, or a copy of it
	 */
	public static <T extends EObject> T copyIfNeeded(T object) {
		if (object == null || object.eContainer() == null) {
			return object;
		}
		return EcoreUtil.copy(object);
	}

	/**
	 * Returns the container of <code>ele</code> with the given type, or <code>null</code> if no
	 * such container exists. This method has been copied from the EcoreUtil2 class of Xtext.
	 * 
	 * @param <T>
	 *            type parameter
	 * @param ele
	 *            an object
	 * @param type
	 *            the type of the container
	 * @return the container of <code>ele</code> with the given type
	 */
	public static <T extends EObject> T getContainerOfType(EObject ele, Class<T> type) {
		for (EObject e = ele; e != null; e = e.eContainer()) {
			if (type.isInstance(e)) {
				return type.cast(e);
			}
		}

		return null;
	}

	/**
	 * Returns the list that contains this object, or <code>null</code>.
	 * 
	 * @param <T>
	 *            type of the objects contained in the list
	 * @param <T1>
	 *            type of the object as a specialization of <code>T</code>
	 * @param object
	 *            the object
	 * @return the list that contains this object, or <code>null</code>
	 */
	@SuppressWarnings("unchecked")
	public static <T extends EObject, T1 extends T> List<T> getContainingList(T1 object) {
		EStructuralFeature feature = object.eContainingFeature();
		if (feature == null || !feature.isMany()) {
			return null;
		}

		Object obj = object.eContainer().eGet(feature);
		return List.class.cast(obj);
	}

	/**
	 * Loads the resource that corresponds to the given file, and returns the first object in its
	 * contents that matches the given class, or <code>null</code> otherwise.
	 * 
	 * @param file
	 *            a file
	 * @param cls
	 *            expected class
	 * @return an object or <code>null</code>
	 */
	public static <T extends EObject> T getEObject(IFile file, Class<T> cls) {
		ResourceSet set = new ResourceSetImpl();
		((ResourceSetImpl) set).setURIResourceMap(new HashMap<URI, Resource>());
		return getEObject(set, file, cls);
	}

	/**
	 * Loads the resource that corresponds to the given file, and returns the first object in its
	 * contents that matches the given class, or <code>null</code> otherwise.
	 * 
	 * @param set
	 *            a resource set
	 * @param file
	 *            a file whose extension is registered within EMF
	 * @param cls
	 *            a class
	 * @return an EObject matching the given class, or <code>null</code>
	 */
	public static <T extends EObject> T getEObject(ResourceSet set, IFile file, Class<T> cls) {
		return Iterables.getFirst(getEObjects(set, file, cls), null);
	}

	/**
	 * Loads the resource that corresponds to the given file, and returns the contents that matches
	 * the given class, or <code>null</code> otherwise.
	 * 
	 * @param file
	 *            a file
	 * @param cls
	 *            expected class
	 * @return an iterable of objects (may be empty)
	 */
	public static <T extends EObject> Iterable<T> getEObjects(IFile file, Class<T> cls) {
		ResourceSet set = new ResourceSetImpl();
		((ResourceSetImpl) set).setURIResourceMap(new HashMap<URI, Resource>());
		return getEObjects(set, file, cls);
	}

	/**
	 * Loads the resource that corresponds to the given file, and returns all objects in its
	 * contents that matches the given class.
	 * 
	 * @param set
	 *            a resource set
	 * @param file
	 *            a file whose extension is registered within EMF
	 * @return a iterable of objects (may be empty)
	 */
	public static <T extends EObject> Iterable<T> getEObjects(ResourceSet set, IFile file,
			Class<T> cls) {
		String pathName = file.getFullPath().toString();
		URI uri = URI.createPlatformResourceURI(pathName, true);
		try {
			Resource resource = set.getResource(uri, true);
			return Iterables.filter(resource.getContents(), cls);
		} catch (RuntimeException e) {
			// A resource that cannot be loaded contributes no objects.
		}

		return ImmutableSet.of();
	}

	/**
	 * Returns the workspace file that holds the given object.
	 *
	 * @param object an object
	 * @return the file, or {@code null} if the object is not in a workspace file
	 */
	public static IFile getFile(EObject object) {
		Resource resource = object.eResource();
		if (resource == null) {
			return null;
		}
		return getFile(resource);
	}

	/**
	 * Returns the IFile associated with the given resource, or <code>null</code> if the information
	 * is not available (e.g. the resource plugin is not loaded).
	 * 
	 * @param resource
	 *            a resource
	 */
	public static IFile getFile(Resource resource) {
		if (ResourcesPlugin.getPlugin() == null) {
			return null;
		}

		String fullPath = resource.getURI().toPlatformString(true);
		if (fullPath == null) {
			// Resource is not from a platform URI (e.g., file:/ or synthetic URI in tests)
			return null;
		}
		IPath path = new Path(fullPath);
		IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
		return root.getFile(path);
	}

	/**
	 * Returns an Iterable that contains an iterator that filters descendants of the given object
	 * that match the given class (or one of its subclasses). The iterator does not explore the
	 * descendants of the objects of the given class (in other words, the underlying iterator is
	 * pruned everytime a candidate is found): if O of type T contain objects O1 and O2 both with
	 * the type T, only O will be returned, not O1 nor O2.
	 * 
	 * @param object
	 *            an object
	 * @param cls
	 *            class of the descendants to match
	 * @return an Iterable
	 */
	public static <T> Iterable<T> getObjects(EObject object, final Class<T> cls) {
		final TreeIterator<EObject> it = object.eAllContents();
		return new Iterable<T>() {

			@Override
			public Iterator<T> iterator() {
				return new Iterator<T>() {

					private EObject nextObject;

					@Override
					public boolean hasNext() {
						while (it.hasNext()) {
							EObject next = it.next();
							if (cls.isAssignableFrom(next.getClass())) {
								// prune after next
								it.prune();

								nextObject = next;
								return true;
							}
						}
						return false;
					}

					@Override
					@SuppressWarnings("unchecked")
					public T next() {
						return (T) nextObject;
					}

					@Override
					public void remove() {
						it.remove();
					}
				};
			}

		};
	}

	/**
	 * Creates a new resource set.
	 * 
	 * @return a resource set
	 */
	public static ResourceSet newResourceSet() {
		ResourceSetImpl set = new ResourceSetImpl();
		set.setURIResourceMap(new HashMap<URI, Resource>());
		return set;
	}

}
