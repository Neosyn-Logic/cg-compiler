/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.internal.compiler.passes.InstanceEntityTypes;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Argument;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.ecore.xmi.XMLResource;

/** Serializes IR entities; an entity already written during this generation is not written again. */
final class IrSerializer {

	/** The names of the entities written since the last {@link #reset}. */
	private final Set<String> serializedEntityNames = new HashSet<>();

	/** Forgets what was written, so the next generation writes every entity afresh. */
	void reset() {
		serializedEntityNames.clear();
	}

	/**
	 * Serializes an IR entity to {@code <outputDir>/<qualified name as a path>.ir}.
	 *
	 * @return the path of the file, or null when the entity has no resource or could not be written
	 */
	String serialize(Entity entity, String outputDir) {
		if (entity == null || entity.eResource() == null) {
			return null;
		}

		String entityName = entity.getName();
		if (entityName == null || entityName.isEmpty()) {
			entityName = "unknown";
		}
		String relativePath = entityName.replace('.', File.separatorChar) + ".ir";

		// Skip if already serialized.
		if (serializedEntityNames.contains(entityName)) {
			return Paths.get(outputDir, relativePath).toString();
		}

		try {
			logInstructionCount("Pre-serialize", entity, entityName);

			// Uses and defs that lost their container would make the serializer write dangling references.
			ensureAllReferencesContained(entity);
			InstanceEntityTypes.record(entity);

			logInstructionCount("Post-cleanup", entity, entityName);

			Path outputPath = Paths.get(outputDir, relativePath);
			write(entity, outputPath);

			serializedEntityNames.add(entityName);
			ServerUtils.debugLog("[IR] Serialized: " + outputPath);
			return outputPath.toString();
		} catch (Exception e) {
			ServerUtils.debugLog("[IR] Serialize error: " + e.getMessage());
			return null;
		}
	}

	/** Saves the entity's resource to {@code outputPath}, dropping references to what is not serialized. */
	private static void write(Entity entity, Path outputPath) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		Map<Object, Object> saveOptions = new HashMap<>();
		saveOptions.put(XMLResource.OPTION_PROCESS_DANGLING_HREF, XMLResource.OPTION_PROCESS_DANGLING_HREF_DISCARD);
		entity.eResource().save(bytes, saveOptions);

		Files.createDirectories(outputPath.getParent());
		try (OutputStream stream = new FileOutputStream(outputPath.toFile())) {
			stream.write(bytes.toByteArray());
		}
	}

	/** Logs how many instructions an actor holds, to see what the cleanup step removed. */
	private static void logInstructionCount(String phase, Entity entity, String entityName) {
		if (!(entity instanceof Actor)) {
			return;
		}
		int total = 0;
		for (Action action : ((Actor) entity).getActions()) {
			for (Block block : action.getBody().getBlocks()) {
				if (block instanceof BlockBasic) {
					total += ((BlockBasic) block).getInstructions().size();
				}
			}
		}
		ServerUtils.debugLog("[IR] " + phase + " instructions: " + total + " for " + entityName);
	}

	/** Ensure all Uses/Defs are properly contained to avoid serialization issues. */
	private static void ensureAllReferencesContained(Entity entity) {
		for (Var var : variablesOf(entity)) {
			List<Use> usesToCheck = new ArrayList<>(var.getUses());
			for (Use use : usesToCheck) {
				if (use.eResource() == null && use.eContainer() == null) {
					var.getUses().remove(use);
				}
			}

			List<Def> defsToCheck = new ArrayList<>(var.getDefs());
			for (Def def : defsToCheck) {
				if (def.eResource() == null && def.eContainer() == null) {
					var.getDefs().remove(def);
				}
			}
		}
	}

	/** Returns every variable an entity owns: ports, state, procedure locals and parameters, instance arguments. */
	private static List<Var> variablesOf(Entity entity) {
		List<Var> allVars = new ArrayList<>();
		allVars.addAll(entity.getInputs());
		allVars.addAll(entity.getOutputs());
		allVars.addAll(entity.getVariables());

		for (Procedure procedure : entity.getProcedures()) {
			allVars.addAll(procedure.getLocals());
			allVars.addAll(procedure.getParameters());
		}

		if (entity instanceof DPN) {
			for (Instance instance : ((DPN) entity).getInstances()) {
				for (Argument argument : instance.getArguments()) {
					if (argument.getVariable() != null) {
						allVars.add(argument.getVariable());
					}
				}
			}
		}
		return allVars;
	}
}
