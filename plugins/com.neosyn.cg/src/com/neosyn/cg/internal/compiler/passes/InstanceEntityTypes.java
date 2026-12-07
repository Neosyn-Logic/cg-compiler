/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler.passes;

import com.google.gson.JsonObject;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;

/**
 * Writes each network instance's entity name into its {@code entityType} property before the network
 * is serialized, so a loader that finds the instance's entity unresolved (a proxy into another .ir)
 * still knows which class to load -- {@code EntityLoader.getClassNameForInstance}. Both serializers
 * call it: the LSP's {@code IrGenerationHandler} and {@link com.neosyn.cg.generator.CgGenerator}, which skipped it until
 * REFACTOR 3.2b, so the test suite's IR of a network differed from the shipped jar's.
 */
public final class InstanceEntityTypes {

	private InstanceEntityTypes() {
	}

	/** Records the entity type of every instance of {@code entity}, when it is a network. */
	public static void record(Entity entity) {
		if (!(entity instanceof DPN)) {
			return;
		}
		for (Instance instance : ((DPN) entity).getInstances()) {
			Entity instanceEntity = instance.getEntity();
			if (instanceEntity != null) {
				JsonObject props = instance.getProperties();
				if (props == null) {
					props = new JsonObject();
				}
				props.addProperty("entityType", instanceEntity.getName());
				instance.setProperties(props);
			}
		}
	}

}
