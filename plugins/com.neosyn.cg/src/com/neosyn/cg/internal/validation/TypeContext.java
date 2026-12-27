/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.Type;
import java.util.function.Supplier;
import org.eclipse.emf.ecore.EObject;

/**
 * The instantiator and the entity the type checker is currently looking at. The entity changes when the
 * checker enters an instance, so every helper of the checker reads it from here and sees the same one.
 */
final class TypeContext {

	private final IInstantiator instantiator;

	private Entity entity;

	TypeContext(IInstantiator instantiator, Entity entity) {
		this.instantiator = instantiator;
		this.entity = entity;
	}

	IInstantiator instantiator() {
		return instantiator;
	}

	Entity entity() {
		return entity;
	}

	/** Makes {@code newEntity} the entity types and constants are computed in, and returns the one it replaces. */
	Entity enter(Entity newEntity) {
		Entity previous = entity;
		entity = newEntity;
		return previous;
	}

	/** The type of {@code object} in the current entity; null when it does not type. */
	Type typeOf(EObject object) {
		return instantiator.computeType(entity, object);
	}

	/** The compile-time value of {@code object} in the current entity; null when it is not constant. */
	Object evaluate(EObject object) {
		return instantiator.evaluate(entity, object);
	}

	/** Like {@link #evaluate}, but null when evaluating throws: such an expression is not a constant. */
	Object tryEvaluate(EObject object) {
		return attempt(() -> evaluate(object));
	}

	/** Like {@link #typeOf}, but null when computing the type throws. */
	Type tryTypeOf(EObject object) {
		return attempt(() -> typeOf(object));
	}

	/** Runs a computation that throws on anything the instantiator cannot evaluate; null stands for "unknown". */
	private static <T> T attempt(Supplier<T> computation) {
		try {
			return computation.get();
		} catch (RuntimeException e) {
			return null;
		}
	}
}
