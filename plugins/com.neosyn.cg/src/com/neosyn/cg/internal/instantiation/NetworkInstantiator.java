/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import static com.neosyn.core.util.DebugLogger.Category.IR;

import com.google.gson.JsonObject;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.instantiation.properties.PropertiesService;
import com.neosyn.core.util.DebugLogger;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.util.BuiltinPortTypeResolver;
import java.util.function.BiFunction;
import org.eclipse.xtext.naming.IQualifiedNameProvider;
import org.eclipse.xtext.naming.QualifiedName;

/**
 * Instantiates the instances of one network: creates the IR {@link Instance} of each {@code Inst}, instantiates the
 * entity it refers to (recursively, through the callback), and translates its arguments into properties.
 */
class NetworkInstantiator {

	private final IInstantiator instantiator;

	private final InstantiatorData data;

	private final EntityMapper entityMapper;

	private final IQualifiedNameProvider qualifiedNameProvider;

	private final BiFunction<EntityInfo, InstantiationContext, Entity> instantiateEntity;

	private final BuiltinInstances builtins;

	/**
	 * Creates the helper.
	 *
	 * @param instantiator the instantiator that owns the network, handed to the properties service
	 * @param instantiateEntity instantiates one entity from its info and context (the instantiator's own method)
	 */
	NetworkInstantiator(IInstantiator instantiator, InstantiatorData data, EntityMapper entityMapper,
			IQualifiedNameProvider qualifiedNameProvider,
			BiFunction<EntityInfo, InstantiationContext, Entity> instantiateEntity) {
		this.instantiator = instantiator;
		this.data = data;
		this.entityMapper = entityMapper;
		this.qualifiedNameProvider = qualifiedNameProvider;
		this.instantiateEntity = instantiateEntity;
		this.builtins = new BuiltinInstances(data);
	}

	/**
	 * Instantiates the instances of the given network into the given IR network. One broken instance is logged and
	 * skipped so the others still get their IR.
	 *
	 * @param network the network in the source
	 * @param dpn the IR network that receives the instances
	 * @param ctx instantiation context (hierarchical path, inherited properties)
	 */
	@SuppressWarnings("PMD.AvoidCatchingGenericException") // boundary: a broken instance is logged, not rethrown
	void instantiate(Network network, DPN dpn, InstantiationContext ctx) {
		// Log the instances up front: when one fails below, the log shows which ones the network holds.
		int instCount = logInstances(network);

		int processedCount = 0;
		for (Inst inst : network.getInstances()) {
			processedCount++;
			DebugLogger.log(IR, "[Instantiator] Processing Inst[" + processedCount + "/" + instCount + "]: "
					+ inst.getName());

			try {
				instantiateInst(inst, dpn, ctx);
			} catch (Exception e) {
				// One broken instance must not take the whole network with it; the stack trace is for the developer.
				DebugLogger.log(IR, "[Instantiator] ERROR processing Inst " + inst.getName() + ": "
						+ e.getClass().getSimpleName() + ": " + e.getMessage());
				e.printStackTrace(System.err);
			}
		}
	}

	private int logInstances(Network network) {
		int instCount = 0;
		for (Inst i : network.getInstances()) {
			instCount++;
			String entityName = i.getEntity() != null ? i.getEntity().getName() : "null";
			String taskKind = i.getTask() != null ? "INLINE" : "null";
			DebugLogger.log(IR, "[Instantiator] Network " + network.getName() + " has Inst[" + instCount + "]: "
					+ i.getName() + " (entity=" + entityName + ", task=" + taskKind + ")");
		}
		DebugLogger.log(IR, "[Instantiator] Network " + network.getName() + " total instances: " + instCount);
		return instCount;
	}

	private void instantiateInst(Inst inst, DPN dpn, InstantiationContext ctx) {
		Instance instance = DpnFactory.eINSTANCE.createInstance(inst.getName());
		data.putMapping(dpn, inst, instance);
		dpn.add(instance);
		DebugLogger.log(IR, "[Instantiator]   Created Instance, added to DPN. DPN now has "
				+ dpn.getInstances().size() + " instances");

		// Neither an inline task nor an entity: only a broken parse gives this (`u5 reads = 0;` inside
		// `new task { ... }`, where `reads` is reserved) and the syntax error is already reported. The instance is
		// left without an entity, as for an unresolved reference.
		if (inst.getTask() == null && inst.getEntity() == null) {
			DebugLogger.log(IR, "[Instantiator]   Inst " + inst.getName() + " has no task and no entity -- skipped");
			return;
		}

		InstantiationContext subCtx = new InstantiationContext(instantiator, ctx, inst, instance);
		DebugLogger.log(IR, "[Instantiator]   Created subCtx with name: " + subCtx.getName());

		EntityInfo info = entityMapper.createEntityInfo(subCtx);
		String infoCxEntity = info.getCxEntity() != null ? info.getCxEntity().getClass().getSimpleName() : "null";
		DebugLogger.log(IR, "[Instantiator]   Created EntityInfo: name=" + info.getName() + ", uri=" + info.getURI()
				+ ", specialized=" + info.isSpecialized() + ", cxEntity=" + infoCxEntity);

		// The entity type name is stored for every external reference, built-in or cross-file: cross-resource
		// references get lost in IR serialisation and the bytecode generator needs it to find the class.
		String entityTypeName = resolveEntityTypeName(inst);
		if (entityTypeName != null) {
			putEntityType(instance, entityTypeName);
			DebugLogger.log(IR, "[Instantiator] Stored entityType: " + entityTypeName + " for instance "
					+ inst.getName());
		}

		// A built-in has no IR of its own to generate: it only contributes its ports.
		if (entityTypeName != null && BuiltinPortTypeResolver.isBuiltinType(entityTypeName)) {
			instantiateBuiltin(inst, instance, dpn, entityTypeName);
			return;
		}

		Entity subEntity = instantiateSubEntity(info, subCtx);
		if (subEntity == null) {
			keepUnresolvedEntityType(inst, instance, dpn, entityTypeName);
			return;
		}

		instance.setEntity(subEntity);
		DebugLogger.log(IR, "[Instantiator]   Set entity on instance: " + subEntity.getName());

		translateArguments(inst, instance, dpn);
		DebugLogger.log(IR, "[Instantiator]   Completed processing Inst: " + inst.getName());
	}

	/**
	 * Returns the type name of the entity an external instance refers to (not an inline task), such as
	 * {@code std.mem.SinglePortRAM} or {@code sobel.SobelFilter}, or null for an inline task.
	 *
	 * <p>It is the declared type, not {@code info.getName()}, which is the specialised name
	 * ({@code support.LineBuffer_line1}).
	 */
	private String resolveEntityTypeName(Inst inst) {
		Instantiable instantiable = inst.getEntity();
		boolean unresolved = instantiable == null || instantiable.eIsProxy();
		boolean inlineTask = inst.getTask() != null;

		String instantiableKind = instantiable != null ? instantiable.getClass().getSimpleName() : "null";
		String proxyKind = instantiable != null ? String.valueOf(instantiable.eIsProxy()) : "N/A";
		DebugLogger.log(IR, "[Instantiator] Instance " + inst.getName() + ": instantiable=" + instantiableKind
				+ ", isProxy=" + proxyKind + ", task=" + (inlineTask ? "INLINE" : "null"));

		// An inline task is code defined inside the network: there is no referenced entity to name.
		if (inlineTask) {
			return null;
		}

		if (!unresolved) {
			QualifiedName qn = qualifiedNameProvider.getFullyQualifiedName(instantiable);
			String name = qn != null ? qn.toString() : null;
			DebugLogger.log(IR, "[Instantiator]   Resolved entity type: " + name);
			return name;
		}

		// The reference did not resolve (e.g. a built-in in standalone mode): read the name from the syntax tree.
		DebugLogger.log(IR, "[Instantiator]   Unresolved reference, extracting from node model...");
		String name = BuiltinInstances.entityTypeFromNodeModel(inst);
		if (name != null) {
			DebugLogger.log(IR, "[Instantiator] Extracted entityType from node model: " + name + " for instance "
					+ inst.getName());
		} else {
			DebugLogger.log(IR, "[Instantiator] WARNING: Could not extract entityType from node model for "
					+ inst.getName());
		}
		return name;
	}

	private static void putEntityType(Instance instance, String entityTypeName) {
		JsonObject props = instance.getProperties();
		if (props == null) {
			props = new JsonObject();
		}
		props.addProperty("entityType", entityTypeName);
		instance.setProperties(props);
	}

	/** Loads the port definitions of a built-in entity so inline tasks can resolve references like line1.q.read(). */
	private void instantiateBuiltin(Inst inst, Instance instance, DPN dpn, String entityTypeName) {
		DebugLogger.log(IR, "[Instantiator] Built-in entity detected: " + entityTypeName);

		Entity builtinEntity = BuiltinPortTypeResolver.loadBuiltinEntity(entityTypeName);
		if (builtinEntity == null) {
			DebugLogger.log(IR, "[Instantiator]   WARNING: Could not load built-in IR for " + entityTypeName);
			return;
		}
		DebugLogger.log(IR, "[Instantiator]   Loaded: " + builtinEntity.getName() + " ("
				+ builtinEntity.getInputs().size() + " in, " + builtinEntity.getOutputs().size() + " out)");

		// Set the entity on the instance so port references can be resolved.
		instance.setEntity(builtinEntity);

		// Translate properties first: a built-in carries its arguments (size, width) as JSON properties and
		// BuiltinPortTypeResolver reads them to resolve parameterised port widths. Mapping the ports before this
		// left every port at the built-in IR's baked default (a 128-bit RAM resolved to 32 bits). The parent network
		// resolves constants such as LINE_WIDTH.
		new PropertiesService(instantiator).translateProperties(inst, instance, dpn);
		DebugLogger.log(IR, "[Instantiator]   Translated properties for built-in entity: " + instance.getProperties());

		builtins.createPortMappings(dpn, inst, instance, builtinEntity);
		DebugLogger.log(IR, "[Instantiator]   Created port mappings for built-in entity");
	}

	/** Instantiates the entity of an instance: specialised (own context) or shared (one IR entity for all). */
	private Entity instantiateSubEntity(EntityInfo info, InstantiationContext subCtx) {
		if (info.isSpecialized()) {
			// Inline tasks go here: each instance gets its own entity, built with the sub-context.
			DebugLogger.log(IR, "[Instantiator]   SPECIALIZED path - calling instantiate(info, subCtx)");
			Entity subEntity = instantiateEntity.apply(info, subCtx);
			DebugLogger.log(IR, "[Instantiator]   Specialized instantiate returned: " + nameOrNull(subEntity));
			return subEntity;
		}

		// A shared entity is a 1:1 mapping and needs no sub-context.
		DebugLogger.log(IR, "[Instantiator]   NOT SPECIALIZED path");
		subCtx.delete();

		Entity subEntity = data.getIrEntity(info.getCxEntity());
		DebugLogger.log(IR, "[Instantiator]   Existing mapping lookup returned: " + nameOrNull(subEntity));
		if (subEntity == null) {
			DebugLogger.log(IR, "[Instantiator]   No existing mapping, calling instantiate(info, null)");
			subEntity = instantiateEntity.apply(info, null);
			DebugLogger.log(IR, "[Instantiator]   instantiate returned: " + nameOrNull(subEntity));
		}
		return subEntity;
	}

	private static String nameOrNull(Entity entity) {
		return entity != null ? entity.getName() : "null";
	}

	/**
	 * Handles an entity that could not be instantiated (an unresolved reference to another file): keeps its type
	 * name for the bytecode generator and still translates the arguments.
	 */
	private void keepUnresolvedEntityType(Inst inst, Instance instance, DPN dpn, String entityTypeName) {
		DebugLogger.log(IR, "[Instantiator]   subEntity is NULL - possible unresolved reference");
		if (entityTypeName == null) {
			return;
		}

		DebugLogger.log(IR, "[Instantiator] Cross-file entity detected: " + entityTypeName + " for instance "
				+ inst.getName());
		putEntityType(instance, entityTypeName);

		// The arguments are written in the parent's scope and the instance has no entity on this branch, so they
		// resolve against the parent network.
		new PropertiesService(instantiator).translateProperties(inst, instance, dpn);
	}

	/**
	 * Translates the arguments of an instance into properties. An external instance's arguments,
	 * {@code new Foo({K: v})}, are written in this network's scope, so they resolve against the parent network: a
	 * child constant of the same name is unrelated, and a forwarded parent constant is absent from the child. An
	 * inline task's {@code properties} block belongs to the task's own scope.
	 */
	private void translateArguments(Inst inst, Instance instance, DPN dpn) {
		PropertiesService properties = new PropertiesService(instantiator);
		if (inst.getTask() == null) {
			properties.translateProperties(inst, instance, dpn);
		} else {
			properties.translateProperties(inst, instance);
		}
	}
}
