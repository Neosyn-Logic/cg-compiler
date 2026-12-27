/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import static com.neosyn.core.ICoreConstants.FILE_EXT_IR;
import static com.neosyn.core.util.DebugLogger.Category.IR;
import static org.eclipse.emf.ecore.util.EcoreUtil.getURI;

import com.google.common.collect.ImmutableSet;
import com.google.common.collect.LinkedHashMultimap;
import com.google.common.collect.Multimap;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.CopyOf;
import com.neosyn.cg.internal.services.Typer;
import com.neosyn.core.util.DebugLogger;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.impl.IrResourceFactoryImpl;
import com.neosyn.models.util.Executable;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.naming.IQualifiedNameProvider;

/**
 * Default {@link IInstantiator}: the engine that turns a parsed C⏚ design into a fully
 * resolved instance hierarchy. It walks each network's instances, specialises parameterised
 * entities per instance ({@code new Foo({param})} monomorphisation), resolves cross-instance
 * port references, and builds the per-entity data ({@link InstantiatorData}) the rest of the
 * compiler consumes. Diagnostics go through the gated {@link #debugLog} (category {@code IR}),
 * never raw stderr — Fast Sim shares the LSP stdout channel.
 */
@Singleton
public class InstantiatorImpl implements IInstantiator {

	/** Logs a message on the {@code IR} debug channel. */
	private static void debugLog(String message) {
		DebugLogger.log(IR, message);
	}

	private InstantiatorData data;

	@Inject
	private EntityMapper entityMapper;

	@Inject
	private ExplicitConnector explicitConnector;

	@Inject
	private ImplicitConnector implicitConnector;

	@Inject
	private TopEntitiesLoader loader;

	@Inject
	private IQualifiedNameProvider qualifiedNameProvider;

	private ResourceSet resourceSet;

	/**
	 * URIs of entities currently being instantiated, i.e. on the active
	 * {@link #instantiate(EntityInfo, InstantiationContext)} call stack. Used to
	 * break instantiation cycles (e.g. two bundles importing each other) that
	 * would otherwise recurse until a {@link StackOverflowError}. Each URI is
	 * added on entry and removed in a finally on exit, so the set only ever holds
	 * the current recursion path and empties itself once the stack unwinds.
	 */
	private final Set<URI> instantiating = new HashSet<>();

	@Override
	public void clearData() {
		data = null;
	}

	@Override
	public Type computeType(Entity entity, EObject object) {
		return new Typer(this).getType(entity, object);
	}

	/**
	 * Connects the given network: first the implicit connections between inner tasks, then the explicit connect
	 * statements.
	 *
	 * @param network
	 *            the network in the source
	 * @param dpn
	 *            the IR network that holds the instances to connect
	 */
	private void connect(Network network, DPN dpn) {
		Multimap<EObject, Port> portMap = LinkedHashMultimap.create();
		portMap.putAll(dpn, dpn.getOutputs());
		for (Instance instance : dpn.getInstances()) {
			Entity entity = instance.getEntity();
			if (entity != null) {
				portMap.putAll(instance, entity.getInputs());
			}
		}

		implicitConnector.connect(portMap, network, dpn);
		explicitConnector.connect(portMap, network, dpn);
	}

	@Override
	public Object evaluate(Entity entity, EObject object) {
		return new Evaluator(this).getValue(entity, object);
	}

	@Override
	public int evaluateInt(Entity entity, EObject object) {
		return new Evaluator(this).getIntValue(entity, object);
	}

	@Override
	public void forEachMapping(CgEntity cxEntity, Executable<Entity> executable) {
		Objects.requireNonNull(cxEntity, "cxEntity must not be null in forEachMapping");

		Iterable<Entity> entities = data.getEntities(cxEntity);
		for (Entity entity : entities) {
			executable.exec(entity);
		}
	}

	@Override
	public void forEachSpecializedEntity(Executable<Entity> executable) {
		for (Entity entity : data.getAllSpecializedEntities()) {
			executable.exec(entity);
		}
	}

	@Override
	public void forEachSpecialization(BiConsumer<CgEntity, Entity> consumer) {
		data.forEachSpecialization(consumer);
	}

	@Override
	public CgEntity getEntity(URI uri) {
		if (data == null) {
			return null;
		}
		return data.getCxEntity(uri);
	}

	@Override
	public <T extends EObject> T getMapping(Entity entity, Object cxObj) {
		T result = data.getMapping(entity, cxObj);
		if (result != null || !(cxObj instanceof EObject)) {
			return result;
		}

		// Cross-file fall-through: when Counter.cg references `count_t` defined in sibling Definitions.cg, the
		// Bundle holding the typedef may not have been instantiated yet (`updateDirect(module)` only processes the
		// current module's entities and `clearData()` runs per file), so instantiate the containing Bundle the first
		// time it is queried. The proxy must already be resolved: the caller pre-loads sibling .cg files into the
		// resource set.
		Bundle bundle = EcoreUtil2.getContainerOfType((EObject) cxObj, Bundle.class);
		boolean bundleNotInstantiated = bundle != null && bundle != cxObj && !data.getEntities().containsKey(bundle);
		if (!bundleNotInstantiated) {
			return result;
		}

		updateEntityWithResourceSet(bundle);
		return data.getMapping(entity, cxObj);
	}

	/**
	 * Instantiates an entity outside of an {@code update}: those reset {@code resourceSet} to null, and
	 * {@link #instantiate(EntityInfo, InstantiationContext)} hands it to the bundle loader, which fails on null.
	 */
	private void updateEntityWithResourceSet(CgEntity cxEntity) {
		ResourceSet saved = resourceSet;
		if (resourceSet == null && cxEntity.eResource() != null) {
			resourceSet = cxEntity.eResource().getResourceSet();
		}
		try {
			updateEntity(cxEntity);
		} finally {
			resourceSet = saved;
		}
	}

	@Override
	public Port getPort(Entity entity, VarRef refOrCopyOfRef) {
		final VarRef ref = CopyOf.getOriginal(refOrCopyOfRef);

		// first try port in named task/network
		Port port = getMapping(entity, ref.getVariable());
		if (port == null) {
			// otherwise get mapping of reference (anonymous task)
			port = getMapping(entity, ref);
		}

		// A two-object reference [instance, port] can name a port of a sibling inline task (processor.input_val)
		// or of a built-in entity instance (line1.q.read()).
		boolean isInstancePortReference = InlinePortLookup.isInstancePortReference(ref);
		InlinePortLookup lookup = new InlinePortLookup(this, data);
		if (port == null && isInstancePortReference) {
			port = lookup.getCrossTaskPort(entity, ref);
		}
		if (port == null && isInstancePortReference) {
			port = lookup.getBuiltinPort(entity, ref);
		}

		return port;
	}

	@Override
	public void putStructPort(Entity entity, Variable portVar, String fieldName, Port port) {
		data.putStructPort(entity, portVar, fieldName, port);
	}

	@Override
	public Map<String, Port> getStructPortFields(Entity entity, VarRef refOrCopyOfRef) {
		final VarRef ref = CopyOf.getOriginal(refOrCopyOfRef);
		// Same-entity lookup suffices: a cross-task struct port reference is
		// wired by ImplicitConnector#visitPort into local field ports
		// registered on the *referencing* entity under the port variable
		// (mirroring how scalar cross-task ports get a local port via getPort).
		return data.getStructPortFields(entity, ref.getVariable());
	}

	@Override
	public void putArrayPort(Entity entity, Variable portVar, int index, Port port) {
		data.putArrayPort(entity, portVar, index, port);
	}

	@Override
	public List<Port> getArrayPortElements(Entity entity, VarRef refOrCopyOfRef) {
		final VarRef ref = CopyOf.getOriginal(refOrCopyOfRef);
		return data.getArrayPortElements(entity, ref.getVariable());
	}

	@Override
	public Map<String, List<Port>> getAggregatePorts(Entity entity) {
		return data.getAggregatePorts(entity);
	}

	@Override
	public void putStructStateField(Entity entity, Variable structVar, String fieldName,
			Var var) {
		data.putStructStateField(entity, structVar, fieldName, var);
	}

	@Override
	public Map<Variable, Map<String, Var>>
			getStructStateVars(Entity entity) {
		return data.getStructStateVars(entity);
	}

	/**
	 * Instantiates a Cx entity based on the given info and instantiation context.
	 *
	 * @param info
	 *            entity info (URI of IR, name, reference to original Cx entity)
	 * @param ctx
	 *            instantiation context (hierarchical path, inherited properties). May be
	 *            <code>null</code>.
	 * @return a specialized IR entity
	 */
	private Entity instantiate(EntityInfo info, InstantiationContext ctx) {
		// An unresolved proxy entity has no URI.
		if (info.getURI() == null) {
			debugLog("[Instantiator] Skipping entity with null URI: " + info.getName());
			return null;
		}

		// Break instantiation cycles: if this exact entity is already being instantiated higher up the stack (e.g.
		// two bundles that import each other), bail out instead of recursing into a StackOverflowError. The cyclic
		// dependency itself is reported as a validation error by CgValidator#checkNoCyclicImport; here we just keep
		// the generator alive.
		if (!instantiating.add(info.getURI())) {
			debugLog("[Instantiator] Cyclic instantiation detected, skipping re-entry of: " + info.getURI());
			return null;
		}
		try {
			return instantiateEntity(info, ctx);
		} finally {
			instantiating.remove(info.getURI());
		}
	}

	private Entity instantiateEntity(EntityInfo info, InstantiationContext ctx) {
		CgEntity cxEntity = info.getCxEntity();

		// Bundles first: the entity may use types and constants they declare.
		Iterable<Bundle> bundles = loader.loadBundles(resourceSet, cxEntity);
		for (Bundle bundle : bundles) {
			updateEntity(bundle);
		}

		// Map the entity and update the mapping.
		Entity entity = entityMapper.doSwitch(cxEntity);
		if (entity == null) {
			// happens with unresolved references to instantiable entities
			return null;
		}
		data.updateMapping(cxEntity, entity, ctx);

		boolean persisted = addToResource(entity, info);
		if (!persisted) {
			// The entity is still returned, just not persisted.
			return entity;
		}

		entityMapper.configureEntity(entity, info, ctx);

		if (cxEntity instanceof Network network) {
			instantiateNetwork(network, entity, ctx);
		}

		return entity;
	}

	/** Puts the IR entity in the resource of its URI, creating it when needed. Returns false if that fails. */
	private boolean addToResource(Entity entity, EntityInfo info) {
		// The resource set needs the IR resource factory for the IR file extension.
		Map<String, Object> extMap = resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap();
		if (!extMap.containsKey(FILE_EXT_IR)) {
			debugLog("[Instantiator] Registering IrResourceFactoryImpl for extension: " + FILE_EXT_IR);
			extMap.put(FILE_EXT_IR, new IrResourceFactoryImpl());
		}

		Resource resource = resourceSet.getResource(info.getURI(), false);
		if (resource == null) {
			debugLog("[Instantiator] Creating new resource for URI: " + info.getURI());
			resource = resourceSet.createResource(info.getURI());
		}
		if (resource == null) {
			debugLog("[Instantiator] Failed to create resource for URI: " + info.getURI());
			return false;
		}
		debugLog("[Instantiator] Resource created/found: " + resource.getURI());

		// An IR entity already created during this build is discarded: it happens when revalidating the
		// instantiating parent of a specialised entity.
		if (!resource.getContents().isEmpty()) {
			resource.getContents().clear();
		}
		resource.getContents().add(entity);
		return true;
	}

	/**
	 * Instantiates the given network and its instances recursively, and connects the network.
	 *
	 * @param network
	 *            the network
	 * @param entity
	 *            the IR network that receives the instances
	 * @param ctx
	 *            instantiation context (hierarchical path, inherited properties)
	 */
	private void instantiateNetwork(Network network, Entity entity, InstantiationContext ctx) {
		// A context for this network serves as the parent context of its specialised instances.
		InstantiationContext networkCtx = ctx != null ? ctx : new InstantiationContext(entity.getName());

		DPN dpn = (DPN) entity;
		new NetworkInstantiator(this, data, entityMapper, qualifiedNameProvider, this::instantiate)
				.instantiate(network, dpn, networkCtx);

		debugLog("[Instantiator] Network instantiation complete. DPN has " + dpn.getInstances().size() + " instances");
		connect(network, dpn);
	}

	@Override
	public boolean isSpecialized(URI uri) {
		return data.isSpecialized(uri);
	}

	@Override
	public void putMapping(Entity entity, Object cxObj, EObject irObj) {
		data.putMapping(entity, cxObj, irObj);
	}

	@Override
	public void update(Module module) {
		debugLog("[Instantiator] update() called");
		resourceSet = module.eResource().getResourceSet();
		debugLog("[Instantiator] ResourceSet: " + resourceSet);

		try {
			Iterable<CgEntity> entities = entitiesToUpdate(module);

			for (CgEntity cxEntity : entities) {
				debugLog("[Instantiator] Calling updateEntity for: " + cxEntity.getName());
				updateEntity(cxEntity);
			}
			debugLog("[Instantiator] update() completed");
		} finally {
			resourceSet = null;
		}
	}

	/**
	 * Returns the entities to update: the top entities of the project on the first update, the module's own after
	 * that. They are logged first, so the iterable is fetched again afterwards, as it may be single-use.
	 */
	private Iterable<CgEntity> entitiesToUpdate(Module module) {
		if (data != null) {
			debugLog("[Instantiator] data exists, using module.getEntities()");
			for (CgEntity e : module.getEntities()) {
				debugLog("[Instantiator]   Module entity: " + e.getName() + " (" + e.getClass().getSimpleName() + ")");
			}
			return module.getEntities();
		}

		debugLog("[Instantiator] data is null, creating new InstantiatorData and loading top entities");
		data = new InstantiatorData();
		int count = 0;
		for (CgEntity e : loader.loadTopEntities(resourceSet)) {
			count++;
			debugLog("[Instantiator]   Top entity: " + e.getName() + " (" + e.getClass().getSimpleName() + ")");
		}
		debugLog("[Instantiator] loadTopEntities returned " + count + " entities");
		return loader.loadTopEntities(resourceSet);
	}

	@Override
	public void updateDirect(Module module) {
		debugLog("[Instantiator] updateDirect() called - standalone mode");
		resourceSet = module.eResource().getResourceSet();

		try {
			// Direct updates always start from fresh data.
			if (data == null) {
				data = new InstantiatorData();
			}

			// The module's entities are used as they are: nothing is loaded from the index.
			Iterable<CgEntity> entities = module.getEntities();
			debugLog("[Instantiator] updateDirect: Processing " + module.getEntities().size()
					+ " entities from module");

			for (CgEntity cxEntity : entities) {
				debugLog("[Instantiator] updateDirect: Processing entity " + cxEntity.getName());
				updateEntity(cxEntity);
			}
			debugLog("[Instantiator] updateDirect() completed");
		} finally {
			resourceSet = null;
		}
	}

	private void updateEntity(CgEntity cxEntity) {
		debugLog("[Instantiator] updateEntity: " + cxEntity.getName());

		// Without a resource there is no URI to look the old entity up by.
		if (cxEntity.eResource() == null) {
			debugLog("[Instantiator]   Entity has null eResource, skipping lookup");
			EntityInfo info = entityMapper.createEntityInfo(cxEntity);
			debugLog("[Instantiator]   EntityInfo name: " + info.getName());
			debugLog("[Instantiator]   EntityInfo URI: " + info.getURI());
			instantiate(info, null);
			return;
		}

		CgEntity oldEntity = data.getCxEntity(getURI(cxEntity));
		debugLog("[Instantiator]   oldEntity: " + (oldEntity != null ? oldEntity.getName() : "null"));
		debugLog("[Instantiator]   cxEntity == oldEntity: " + (cxEntity == oldEntity));
		if (cxEntity == oldEntity) {
			debugLog("[Instantiator]   Skipping (same entity)");
			return;
		}

		// Look up the specialisation info of the previous entity now: removeSpecialized removes the map.
		Map<InstantiationContext, Entity> map = data.getSpecialization(oldEntity);

		// It returns the contexts to delete once the new entity is in place.
		Iterable<InstantiationContext> contexts = data.removeSpecialized(oldEntity);

		// A non-instantiable entity (e.g. a bundle) cannot be specialised, so it is always (re)created through the
		// base path: updateSpecialized casts to Instantiable, which would crash on a stale specialisation map keyed
		// under such an entity.
		boolean hasSpecialization = map != null && cxEntity instanceof Instantiable;
		if (hasSpecialization) {
			updateSpecialized(map, cxEntity);
		} else {
			instantiateFresh(cxEntity);
		}

		for (InstantiationContext ctx : contexts) {
			ctx.delete();
		}
	}

	/** Instantiates an entity that has no previous specialisation record. */
	private void instantiateFresh(CgEntity cxEntity) {
		debugLog("[Instantiator]   Creating EntityInfo...");
		EntityInfo info = entityMapper.createEntityInfo(cxEntity);
		debugLog("[Instantiator]   EntityInfo name: " + info.getName());
		debugLog("[Instantiator]   EntityInfo URI: " + info.getURI());
		debugLog("[Instantiator]   EntityInfo isSpecialized: " + info.isSpecialized());

		debugLog("[Instantiator]   Calling instantiate()...");
		Entity irEntity = instantiate(info, null);
		debugLog("[Instantiator]   instantiate() returned: " + (irEntity != null ? irEntity.getName() : "null"));
		if (irEntity != null) {
			String resourceUri = irEntity.eResource() != null ? irEntity.eResource().getURI().toString() : "null";
			debugLog("[Instantiator]   IR entity resource: " + resourceUri);
		}
	}

	private void updateSpecialized(Map<InstantiationContext, Entity> map, CgEntity cxEntity) {
		// copy context set because map is modified by instantiation
		Set<InstantiationContext> contexts = ImmutableSet.copyOf(map.keySet());
		for (InstantiationContext ctx : contexts) {
			InstantiationContext parent = (InstantiationContext) ctx.getParent();

			Inst inst = ctx.getInst();
			Instance instance = ctx.getInstance();
			InstantiationContext newCtx = new InstantiationContext(this, parent, inst, instance);

			// update inst's entity to the latest version
			inst.setEntity((Instantiable) cxEntity);

			// instantiate
			EntityInfo info = entityMapper.createEntityInfo(newCtx);
			Entity entity = instantiate(info, newCtx);
			instance.setEntity(entity);
		}
	}
}
