/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.util;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.Switch;

/**
 * This class defines utility stuff for EMF-switch based code transformations.
 * 
 */
public final class SwitchUtil {

	private SwitchUtil() {
		// Static helpers only.
	}

	/**
	 * To use in cascading switch.
	 */
	public static final Void CASCADE = null;

	/**
	 * To use for non-cascading switch.
	 */
	public static final Void DONE = new Void();

	/**
	 * Checks the given objects with the given EMF switch, and returns <code>true</code> as soon as
	 * the {@link Switch#doSwitch(EObject)} method returns true. Otherwise returns false. If an
	 * object is null, returns false.
	 * 
	 * @param emfSwitch
	 *            an EMF switch
	 * @param objects
	 *            a varargs array of objects
	 * @return a boolean
	 */
	public static boolean check(Switch<Boolean> emfSwitch, EObject... objects) {
		for (EObject object : objects) {
			if (doSwitchBoolean(emfSwitch, object)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Checks the given objects with the given EMF switch, and returns <code>true</code> as soon as
	 * the {@link Switch#doSwitch(EObject)} method returns true. Otherwise returns false. If an
	 * object is null, returns false.
	 * 
	 * @param emfSwitch
	 *            an EMF switch
	 * @param objects
	 *            an iterable of objects
	 * @return a boolean
	 */
	public static boolean check(Switch<Boolean> emfSwitch, Iterable<? extends EObject> objects) {
		for (EObject object : objects) {
			if (doSwitchBoolean(emfSwitch, object)) {
				return true;
			}
		}
		return false;
	}

	private static boolean doSwitchBoolean(Switch<Boolean> emfSwitch, EObject object) {
		return object != null && emfSwitch.doSwitch(object);
	}

	/**
	 * Applies the switch to each of the given objects.
	 *
	 * @param emfSwitch the switch to apply
	 * @param objects the objects to visit
	 * @return {@code null}
	 */
	public static Void visit(Switch<Void> emfSwitch, EObject... objects) {
		for (EObject object : objects) {
			if (object != null) {
				emfSwitch.doSwitch(object);
			}
		}
		return DONE;
	}

	/**
	 * Applies the switch to each of the given objects.
	 *
	 * @param emfSwitch the switch to apply
	 * @param objects the objects to visit
	 * @return {@code null}
	 */
	public static Void visit(Switch<Void> emfSwitch, Iterable<? extends EObject> objects) {
		for (EObject object : objects) {
			if (object != null) {
				emfSwitch.doSwitch(object);
			}
		}
		return DONE;
	}

}
