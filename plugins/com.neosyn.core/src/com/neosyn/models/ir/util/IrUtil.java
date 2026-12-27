/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.util.EcoreHelper;
import java.util.Collection;
import java.util.List;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.EcoreUtil.Copier;

/**
 * This class contains several methods to help the manipulation of EMF models.
 * 
 * @author Herve Yviquel
 * 
 */
public final class IrUtil {

	private IrUtil() {
		// Static helpers only.
	}

	/**
	 * Returns a JSON array that holds the given objects.
	 *
	 * @param objects the objects to put in the array
	 * @return a JSON array
	 */
	public static JsonArray array(Iterable<?> objects) {
		JsonArray array = new JsonArray();
		for (Object obj : objects) {
			array.add(json(obj));
		}
		return array;
	}

	/**
	 * Returns a JSON array that holds the given objects.
	 *
	 * @param objects the objects to put in the array
	 * @return a JSON array
	 */
	public static JsonArray array(Object... objects) {
		JsonArray array = new JsonArray();
		for (Object obj : objects) {
			array.add(json(obj));
		}
		return array;
	}

	/**
	 * Returns a deep copy of the given objects, and updates def/use chains.
	 * 
	 * @param elements
	 *            A Collection of objects
	 * @return a deep copy of the given objects with def/use chains correctly updated
	 */
	public static <T extends EObject> Collection<T> copy(Collection<T> elements) {
		return copy(new Copier(), elements, true);
	}

	/**
	 * Returns a deep copy of the given objects, using the given Copier instance and updates def/use
	 * chains. If <i>copyReferences</i> is set to true, referenced objects will be duplicated in the
	 * same time their referrer will be.
	 * 
	 * @param copier
	 *            A Copier instance
	 * @param elements
	 *            A Collection of objects
	 * @param copyReferences
	 *            Flag to control if references must be copied
	 * @return a deep copy of the given objects with def/use chains correctly updated
	 */
	public static <T extends EObject> Collection<T> copy(Copier copier, Collection<T> elements,
			boolean copyReferences) {
		Collection<T> result = copier.copyAll(elements);
		if (copyReferences) {
			copier.copyReferences();
		}

		TreeIterator<EObject> it = EcoreUtil.getAllContents(elements);
		while (it.hasNext()) {
			EObject object = it.next();

			if (object instanceof Def) {
				Def def = (Def) object;
				Def copyDef = (Def) copier.get(def);
				if (copyDef.getVariable() == null) {
					copyDef.setVariable(def.getVariable());
				}
			} else if (object instanceof Use) {
				Use use = (Use) object;
				Use copyUse = (Use) copier.get(use);
				if (copyUse.getVariable() == null) {
					copyUse.setVariable(use.getVariable());
				}
			}
		}

		return result;
	}

	/**
	 * Returns a deep copy of the given object, using the given Copier instance and updates def/use
	 * chains.
	 * 
	 * @param copier
	 *            A Copier instance
	 * @param element
	 *            The EObject to copy
	 * @return a deep copy of the given object with uses correctly updated
	 */
	public static <T extends EObject> T copy(Copier copier, T element) {
		return copy(copier, element, true);
	}

	/**
	 * Returns a deep copy of the given object, using the given Copier instance and updates def/use
	 * chains. If <i>copyReferences</i> is set to true, referenced objects will be duplicated in the
	 * same time their referrer will be.
	 * 
	 * @param copier
	 *            A Copier instance
	 * @param element
	 *            The EObject to copy
	 * @param copyReferences
	 *            Flag to control if references must be copied
	 * @return a deep copy of the given object with uses correctly updated
	 */
	public static <T extends EObject> T copy(Copier copier, T element, boolean copyReferences) {
		@SuppressWarnings("unchecked")
		T result = (T) copier.copy(element);
		if (copyReferences) {
			copier.copyReferences();
		}

		TreeIterator<EObject> it = EcoreUtil.getAllContents(element, true);
		while (it.hasNext()) {
			EObject object = it.next();

			if (object instanceof Def) {
				Def def = (Def) object;
				Def copyDef = (Def) copier.get(def);
				if (copyDef.getVariable() == null) {
					copyDef.setVariable(def.getVariable());
				}
			} else if (object instanceof Use) {
				Use use = (Use) object;
				Use copyUse = (Use) copier.get(use);
				if (copyUse.getVariable() == null) {
					copyUse.setVariable(use.getVariable());
				}
			}
		}

		return result;
	}

	/**
	 * Returns a deep copy of the given object, and updates def/use chains.
	 * 
	 * @param element
	 *            The EObject to copy
	 * @return a deep copy of the given object with uses correctly updated
	 */
	public static <T extends EObject> T copy(T element) {
		return copy(new Copier(), element);
	}

	/**
	 * Returns a deep copy of the given object, and updates def/use chains. If <i>copyReferences</i>
	 * is set to true, referenced objects will be duplicated in the same time their referrer will
	 * be.
	 * 
	 * @param element
	 *            The EObject to copy
	 * @param copyReferences
	 *            Flag to control if references must be copied
	 * @return a deep copy of the given object with uses correctly updated
	 */
	public static <T extends EObject> T copy(T element, boolean copyReferences) {
		return copy(new Copier(), element, copyReferences);
	}

	/**
	 * Removes the def/use chains of the given object, and then removes the object itself from its
	 * container.
	 * 
	 * @param element
	 *            an EObject
	 */
	public static void delete(EObject element) {
		removeUses(element);
		removeDefs(element);
		EcoreUtil.remove(element);
	}

	/**
	 * Deletes the given objects, and updates the def/use chains.
	 * 
	 * @param elements
	 *            a list of objects
	 */
	public static void delete(List<? extends EObject> elements) {
		while (!elements.isEmpty()) {
			delete(elements.get(0));
		}
	}

	/**
	 * Returns a file name from the given qualified name. Equivalent to
	 * <code>name.replace('.', '/');</code>
	 * 
	 * @param name
	 *            a qualified name (identifiers separated with dots)
	 * @return a file name
	 */
	public static String getFile(String name) {
		return name.replace('.', '/');
	}

	/**
	 * Returns the first block in the given list of blocks. A new block is created if there is no
	 * block in the given block list.
	 * 
	 * @param blocks
	 *            a list of blocks
	 * @return a block
	 */
	public static BlockBasic getFirst(List<Block> blocks) {
		BlockBasic block;
		if (blocks.isEmpty()) {
			block = IrFactory.eINSTANCE.createBlockBasic();
			blocks.add(block);
		} else {
			Block firstBlock = blocks.get(0);
			if (firstBlock.isBlockBasic()) {
				block = (BlockBasic) firstBlock;
			} else {
				block = IrFactory.eINSTANCE.createBlockBasic();
				blocks.add(0, block);
			}
		}

		return block;
	}

	/**
	 * Returns the last block in the given list of blocks. A new block is created if there is no
	 * block in the given block list.
	 * 
	 * @param blocks
	 *            a list of blocks
	 * @return a block
	 */
	public static BlockBasic getLast(List<Block> blocks) {
		BlockBasic block;
		if (blocks.isEmpty()) {
			block = IrFactory.eINSTANCE.createBlockBasic();
			blocks.add(block);
		} else {
			Block lastBlock = blocks.get(blocks.size() - 1);
			if (lastBlock.isBlockBasic()) {
				block = (BlockBasic) lastBlock;
			} else {
				block = IrFactory.eINSTANCE.createBlockBasic();
				blocks.add(block);
			}
		}

		return block;
	}

	/**
	 * Returns the name of the given local variable when using SSA.
	 * 
	 * @param local
	 *            local variable
	 * @return the local name
	 */
	public static String getNameSSA(Var local) {
		if (local.getIndex() == 0) {
			return local.getName();
		} else {
			return local.getName() + "_" + local.getIndex();
		}
	}

	/**
	 * Returns the package of the given name, which is composed of all the components but the last
	 * one.
	 * 
	 * @param name
	 *            a qualified name
	 * @return the package of the given name
	 */
	public static String getPackage(String name) {
		int index = name.lastIndexOf('.');
		if (index == -1) {
			return "";
		} else {
			return name.substring(0, index);
		}
	}

	/**
	 * Returns the last component of the given qualified name.
	 * 
	 * @param name
	 *            a qualified name
	 * @return the last component of the given qualified name.
	 */
	public static String getSimpleName(String name) {
		int index = name.lastIndexOf('.');
		if (index != -1) {
			name = name.substring(index + 1);
		}
		return name;
	}

	private static JsonElement json(Object obj) {
		if (obj instanceof JsonElement) {
			return (JsonElement) obj;
		} else if (obj instanceof Boolean) {
			return new JsonPrimitive((Boolean) obj);
		} else if (obj instanceof Number) {
			return new JsonPrimitive((Number) obj);
		} else {
			return new JsonPrimitive(obj.toString());
		}
	}

	/**
	 * Returns a JSON object built from alternating keys and values.
	 *
	 * @param args key, value, key, value, ...
	 * @return a JSON object
	 */
	public static JsonObject obj(Object... args) {
		JsonObject object = new JsonObject();
		for (int i = 0; i < args.length - 1; i += 2) {
			object.add((String) args[i], json(args[i + 1]));
		}
		return object;
	}

	/**
	 * Removes the defs present in the given object.
	 * 
	 * @param element
	 *            an EObject
	 */
	public static void removeDefs(EObject element) {
		for (Def def : EcoreHelper.getObjects(element, Def.class)) {
			def.setVariable(null);
		}
	}

	/**
	 * Removes the uses present in the given object.
	 * 
	 * @param element
	 *            an EObject
	 */
	public static void removeUses(EObject element) {
		for (Use use : EcoreHelper.getObjects(element, Use.class)) {
			use.setVariable(null);
		}
	}

}
