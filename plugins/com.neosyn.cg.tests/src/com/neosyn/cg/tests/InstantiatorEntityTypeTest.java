/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.inject.Inject;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins that the instantiator stores the {@code entityType} property of the instances the bytecode simulation
 * needs to find again: built-in RAM and FIFO instances, external task references, and nested networks.
 */
@InjectWith(CgInjectorProvider.class)
@RunWith(XtextRunner.class)
public class InstantiatorEntityTypeTest extends AbstractCxTest {

	@Inject
	private IInstantiator instantiator;

	/** SinglePortRAM instances have the entityType property set. */
	@Test
	public void testSinglePortRAMEntityType() throws Exception {
		List<String> entityTypes = entityTypesOf("com/neosyn/test/app/RAMs.cg", dpn -> true);

		assertTrue("Expected to find at least one SinglePortRAM instance with entityType property",
				entityTypes.contains("std.mem.SinglePortRAM"));
	}

	/** SynchronousFIFO instances have the entityType property set. */
	@Test
	public void testSynchronousFIFOEntityType() throws Exception {
		List<String> entityTypes = entityTypesOf("com/neosyn/test/app/FIFOs.cg", dpn -> true);

		assertTrue("Expected to find at least one SynchronousFIFO instance with entityType property",
				entityTypes.contains("std.fifo.SynchronousFIFO"));
	}

	/** External task references have the entityType property set. */
	@Test
	public void testExternalTaskEntityType() throws Exception {
		List<String> entityTypes = entityTypesOf("com/neosyn/test/app/Networks.cg",
				dpn -> dpn.getName().contains("TestNetworkWithExternalTasks"));

		int externalTaskCount = 0;
		for (String entityType : entityTypes) {
			if (entityType.contains("ExternalCounter") || entityType.contains("ExternalChecker")) {
				externalTaskCount++;
			}
		}

		assertTrue("Expected to find external task instances with entityType property",
				externalTaskCount >= 2);
	}

	/** Nested network references have the entityType property set. */
	@Test
	public void testNestedNetworkEntityType() throws Exception {
		List<String> entityTypes = entityTypesOf("com/neosyn/test/app/Networks.cg",
				dpn -> dpn.getName().contains("TestNestedNetworkWithRAM")
						|| dpn.getName().contains("TestDeepNestedNetworks"));

		boolean foundNestedNetwork = false;
		for (String entityType : entityTypes) {
			if (entityType.contains("InnerNetwork") || entityType.contains("Level")) {
				foundNestedNetwork = true;
			}
		}

		assertTrue("Expected to find nested network instances with entityType property",
				foundNestedNetwork);
	}

	/** Every instance of a built-in entity (std.mem.*, std.fifo.*) names that entity in its entityType property. */
	@Test
	public void testAllBuiltinEntitiesHaveEntityType() throws Exception {
		String[] testFiles = {
			"com/neosyn/test/app/RAMs.cg",
			"com/neosyn/test/app/FIFOs.cg",
			"com/neosyn/test/app/Networks.cg"
		};

		for (String fileName : testFiles) {
			// Each file declares built-ins, so finding none means the check below looked at nothing.
			assertTrue("No built-in instance found in " + fileName, checkBuiltinInstances(fileName) > 0);
		}
	}

	/**
	 * Compiles the file and collects the entityType of every instance, in the networks the filter accepts, that
	 * has one.
	 */
	private List<String> entityTypesOf(String fileName, Predicate<DPN> network) throws Exception {
		List<String> entityTypes = new ArrayList<>();
		for (Entity entity : compileFile(fileName)) {
			if (entity instanceof DPN dpn && network.test(dpn)) {
				for (Instance instance : dpn.getInstances()) {
					String entityType = entityTypeOf(instance);
					if (entityType != null) {
						entityTypes.add(entityType);
					}
				}
			}
		}
		return entityTypes;
	}

	/** Compiles the file, checks the entityType of each built-in instance and returns how many there were. */
	private int checkBuiltinInstances(String fileName) throws Exception {
		int count = 0;
		for (Entity entity : compileFile(fileName)) {
			if (!(entity instanceof DPN dpn)) {
				continue;
			}
			for (Instance instance : dpn.getInstances()) {
				String builtinName = builtinNameOf(instance);
				if (builtinName != null) {
					assertEquals(dpn.getName() + "." + instance.getName(), builtinName, entityTypeOf(instance));
					count++;
				}
			}
		}
		return count;
	}

	/**
	 * The qualified name of the built-in entity the instance refers to, or null when it is not a built-in. It is
	 * read from where the entity's IR lives, so it does not depend on the property under test.
	 */
	private static String builtinNameOf(Instance instance) {
		if (instance.getEntity() == null) {
			return null;
		}
		URI uri = EcoreUtil.getURI(instance.getEntity());
		if (!"classpath".equals(uri.scheme()) || !"builtin-ir".equals(uri.segment(0))) {
			return null;
		}
		List<String> segments = uri.trimFragment().trimFileExtension().segmentsList();
		return String.join(".", segments.subList(1, segments.size()));
	}

	/** The entityType property of the instance, or null when it has none. */
	private static String entityTypeOf(Instance instance) {
		JsonObject props = instance.getProperties();
		if (props == null || !props.has("entityType")) {
			return null;
		}
		return props.get("entityType").getAsString();
	}
}
