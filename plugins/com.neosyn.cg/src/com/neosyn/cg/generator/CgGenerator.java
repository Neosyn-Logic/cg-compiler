/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.generator;

import com.google.inject.Inject;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgPackage;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.CommentTranslator;
import com.neosyn.cg.internal.compiler.passes.InstanceEntityTypes;
import com.neosyn.cg.internal.compiler.passes.IrPassChain;
import com.neosyn.cg.internal.services.EdgeColoring;
import com.neosyn.core.NeosynCore;
import com.neosyn.core.util.CoreUtil;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Unit;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Executable;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.xtext.generator.AbstractFileSystemAccess;
import org.eclipse.xtext.generator.IFileSystemAccess;
import org.eclipse.xtext.generator.IGenerator;

/**
 * Xtext {@code doGenerate} entry point for C⏚ resources: instantiates the design, schedules each
 * actor into an FSM (via CombinationalScheduler / the production ExperimentalScheduler), lowers
 * the AST to IR ({@code internal/compiler}), and writes the {@code .ir} files the HDL/bytecode
 * backends consume. This is the Tycho/CLI path; the per-task passes live in {@link IrPassChain},
 * which the LSP's {@code TransformationHandler} calls too.
 */
public class CgGenerator implements IGenerator {

	@Inject
	private IInstantiator instantiator;

	/**
	 * Compiles the given module and serializes the IR version of its entities through the given file system
	 * access.
	 *
	 * @param fsa file system access
	 * @param module Cx module
	 */
	private void compile(final IFileSystemAccess fsa, Module module) {
		// Comments of the module are translated first, so the entities below carry them.
		new CommentTranslator(instantiator).doSwitch(module);

		for (final CgEntity cxEntity : module.getEntities()) {
			instantiator.forEachMapping(cxEntity, new Executable<Entity>() {
				@Override
				public void exec(Entity entity) {
					transformAndSerialize(fsa, cxEntity, entity);
				}
			});
		}
	}

	/** Transforms one mapping of {@code cxEntity} by its kind, then serializes it. */
	private void transformAndSerialize(IFileSystemAccess fsa, CgEntity cxEntity, Entity entity) {
		switch (cxEntity.eClass().getClassifierID()) {
			case CgPackage.BUNDLE -> transformBundle((Bundle) cxEntity, (Unit) entity);
			case CgPackage.NETWORK -> transformAndSerializeNetwork(fsa, (Network) cxEntity, (DPN) entity);
			case CgPackage.TASK -> transformTask((Task) cxEntity, (Actor) entity);
			default -> {
				// No other kind of entity is transformed.
			}
		}

		serialize(fsa, entity);
	}

	/** Transforms and serializes the inner tasks of a network, and the built-in entities it instantiates. */
	private void transformAndSerializeNetwork(IFileSystemAccess fsa, Network network, DPN dpn) {
		for (Actor inner : transformNetwork(network, dpn)) {
			serialize(fsa, inner);
		}

		for (Instance instance : dpn.getInstances()) {
			Entity subEntity = instance.getEntity();
			if (CoreUtil.isBuiltin(subEntity)) {
				serialize(fsa, subEntity);
			}
		}
	}

	@Override
	public void doGenerate(Resource resource, IFileSystemAccess fsa) {
		// An empty resource has nothing to generate.
		if (resource.getContents().isEmpty()) {
			return;
		}

		IFile file = EcoreHelper.getFile(resource);
		if (file != null) {
			try {
				file.deleteMarkers(EdgeColoring.TYPE, false, IResource.DEPTH_ZERO);
			} catch (CoreException e) {
				NeosynCore.log(e);
			}
		}

		// The module is the first and only root of the resource.
		compile(fsa, (Module) resource.getContents().get(0));
	}

	/**
	 * Using the given file system access, serializes the given entity.
	 * 
	 * @param fsa
	 *            Xtext file system access
	 * @param entity
	 *            IR entity
	 */
	private void serialize(IFileSystemAccess fsa, Entity entity) {
		InstanceEntityTypes.record(entity);

		// serializes to byte array (never throws exception)
		OutputStream os = new ByteArrayOutputStream();
		try {
			entity.eResource().save(os, null);
		} catch (IOException e) {
			// byte array output stream never throws exception
		}

		// serialize to relative file name (obtained by deresolving URI against base URI)
		URI base = ((AbstractFileSystemAccess) fsa).getURI("");
		if (!base.lastSegment().isEmpty()) {
			// last segment must be empty for URI to be deresolved properly
			base = base.appendSegment("");
		}

		URI uri = entity.eResource().getURI();
		String fileName = uri.deresolve(base).toString();
		if (uri.isPlatformResource()) {
			CoreUtil.ensureCaseConsistency(new Path(uri.toPlatformString(true)));
		}
		fsa.generateFile(fileName, os.toString());

		// color edges of FSM (if applicable)
		new EdgeColoring().visit(entity);
	}

	/**
	 * Transforms the given bundle into a unit.
	 * 
	 * @param bundle
	 *            Cx bundle
	 * @param unit
	 *            IR unit
	 */
	private void transformBundle(Bundle bundle, Unit unit) {
		IrPassChain.transformBundle(instantiator, bundle, unit);
	}

	/**
	 * Calls {@link #transformTask(Task, Actor)} for each inner task of the given network, and
	 * returns the actors that were transformed.
	 * 
	 * @param network
	 *            a network
	 * @param dpn
	 *            the DPN corresponding to the network
	 * @return an iterable over actors that correspond to inner tasks. May be empty.
	 */
	private Iterable<Actor> transformNetwork(Network network, DPN dpn) {
		List<Actor> innerTasks = new ArrayList<>();
		for (Inst inst : network.getInstances()) {
			final Task task = inst.getTask();
			if (task != null) {
				Instance instance = instantiator.getMapping(dpn, inst);
				Actor actor = (Actor) instance.getEntity();
				transformTask(task, actor);
				innerTasks.add(actor);
			}
		}
		return innerTasks;
	}

	/**
	 * Transforms the given task to an actor, through the pass chain the LSP runs too. Its warnings
	 * are dropped: this path has no diagnostics channel (the editor's come from validation).
	 *
	 * @param task Cx task
	 * @param actor IR actor
	 */
	private void transformTask(Task task, Actor actor) {
		IrPassChain.transformTask(instantiator, task, actor, warning -> {
		});
	}

}
