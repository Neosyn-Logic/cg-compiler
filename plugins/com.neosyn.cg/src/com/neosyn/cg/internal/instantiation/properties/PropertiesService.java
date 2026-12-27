/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation.properties;

import static org.eclipse.xtext.EcoreUtil2.getContainerOfType;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Obj;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.ErrorMarker;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeInt;
import java.util.List;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * Translates the properties of entities and instances from the source syntax to JSON, checks them, and updates
 * them to a normal form.
 */
public class PropertiesService implements IJsonErrorHandler {

	/** The marker to use when no specific marker information is available. */
	private ErrorMarker defaultMarker;

	private List<ErrorMarker> errors;

	private final IInstantiator instantiator;

	private JsonMaker maker;

	/**
	 * Creates the service.
	 *
	 * @param instantiator
	 *            evaluates the expressions that properties contain
	 */
	public PropertiesService(IInstantiator instantiator) {
		this.instantiator = instantiator;
	}

	@Override
	public void addError(JsonElement element, String message) {
		addError(element, message, null);
	}

	@Override
	public void addError(JsonElement element, String message, String code) {
		ErrorMarker at = maker.getMapping(element);
		if (at == null) {
			at = defaultMarker;
		}
		errors.add(new ErrorMarker(message, at.getSource(), at.getFeature(), at.getIndex(),
				code != null ? code : at.getCode()));
	}

	@Override
	public void addWarning(JsonElement element, String message) {
		addWarning(element, message, null);
	}

	@Override
	public void addWarning(JsonElement element, String message, String code) {
		ErrorMarker at = maker.getMapping(element);
		if (at == null) {
			at = defaultMarker;
		}
		errors.add(new ErrorMarker(message, at.getSource(), at.getFeature(), at.getIndex(), code, true));
	}

	private JsonObject translateJson(Entity entity, EObject source, EStructuralFeature feature) {
		defaultMarker = new ErrorMarker(null, source, feature);
		errors = getContainerOfType(source, Instantiable.class).getErrors();
		maker = new JsonMaker(instantiator, entity);

		Obj obj = (Obj) source.eGet(feature);
		if (obj == null) {
			return new JsonObject();
		} else {
			return maker.toJson(obj);
		}
	}

	/**
	 * Translate properties of <code>inst</code> and set them to the given instance.
	 *
	 * @param inst
	 *            Cx instance
	 * @param instance
	 *            IR instance
	 */
	public void translateProperties(Inst inst, Instance instance) {
		translateProperties(inst, instance, instance.getEntity());
	}

	/**
	 * Translate properties of <code>inst</code> and set them to the given instance,
	 * using the specified scope entity for constant resolution.
	 *
	 * <p>This overload is used when the instance's entity is a built-in entity (like
	 * std.mem.SinglePortRAM) but constants need to be resolved from the parent network's
	 * scope (e.g., LINE_WIDTH imported from BufferConstants).</p>
	 *
	 * @param inst
	 *            Cx instance
	 * @param instance
	 *            IR instance
	 * @param scopeEntity
	 *            the entity to use for constant resolution (typically the parent DPN)
	 */
	public void translateProperties(Inst inst, Instance instance, Entity scopeEntity) {
		JsonObject properties;
		if (inst.getTask() == null) {
			properties = translateJson(scopeEntity, inst, Literals.INST__ARGUMENTS);
		} else {
			// inner task, use the task's properties for the instance
			properties = translateJson(scopeEntity, inst.getTask(), Literals.CG_ENTITY__PROPERTIES);
		}

		// Merge with existing properties (e.g., entityType set earlier for built-in entities)
		JsonObject existingProps = instance.getProperties();
		if (existingProps != null) {
			for (String key : existingProps.keySet()) {
				if (!properties.has(key)) {
					properties.add(key, existingProps.get(key));
				}
			}
		}

		instance.setProperties(properties);

		new InstancePropertiesChecker(this, inst.getTask() != null).checkProperties(instance);
	}

	/**
	 * Translate properties of <code>instantiable</code> and set them to the given IR entity.
	 *
	 * @param instantiable
	 *            Cx instantiable (task or network)
	 * @param entity
	 *            IR entity
	 */
	public void translateProperties(Instantiable instantiable, Entity entity) {
		JsonObject properties = translateJson(entity, instantiable, Literals.CG_ENTITY__PROPERTIES);
		entity.setProperties(properties);

		// The checker compares input stimuli with their port's width.
		new EntityPropertiesChecker(this, port -> widthOf(entity, port)).checkProperties(instantiable, properties);
	}

	/** A port's width in bits (an array port's element), or -1 when it is not an integer or not known yet. */
	private int widthOf(Entity entity, Variable port) {
		try {
			Type type = instantiator.computeType(entity, port);
			if (type instanceof TypeArray array) {
				type = array.getElementType();
			}
			if (type instanceof TypeInt intType) {
				return intType.getSize();
			}
		} catch (RuntimeException e) {
			// a size that cannot be evaluated here: no check
		}
		return -1;
	}

}
