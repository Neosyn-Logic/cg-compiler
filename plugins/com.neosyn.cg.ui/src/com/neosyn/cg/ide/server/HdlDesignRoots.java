/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.google.gson.JsonObject;
import com.neosyn.core.IProperties;
import com.neosyn.core.util.SimTargetSelector;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.util.BuiltinPortTypeResolver;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Classifies the entities of one HDL generation. A design root is a non-test network that no other
 * non-test entity instantiates. "Test" is {@link SimTargetSelector#isTest} (property, name, or test
 * package): checking the property alone put synchronizers into TopTest, TestSha, net/tests/TestPhy and the
 * test-only helper intel8088/test/InnerNet.
 */
final class HdlDesignRoots {

	private final Collection<Entity> allEntities;
	/** The qualified names that some non-test network instantiates. */
	private final Set<String> instantiated = new LinkedHashSet<>();
	private final Set<String> designRoots = new LinkedHashSet<>();

	/** Classifies {@code allEntities}, the flat set one generation emits. */
	HdlDesignRoots(Collection<Entity> allEntities) {
		this.allEntities = allEntities;
		collectInstantiated();
		collectDesignRoots();
		addMultiClockSubNetworks();
	}

	/**
	 * Returns the names of the networks a vendor rule (the reset release synchronizer) changes: the design
	 * roots, and the multi-clock sub-networks inside them. Never a testbench.
	 */
	Set<String> designRoots() {
		return designRoots;
	}

	/** Records the names every non-test network instantiates. */
	private void collectInstantiated() {
		for (Entity entity : allEntities) {
			if (!(entity instanceof DPN) || SimTargetSelector.isTest(entity)) {
				continue;
			}
			for (Instance instance : ((DPN) entity).getInstances()) {
				String child = BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
				if (child != null) {
					instantiated.add(child);
				} else {
					ServerUtils.debugLog("[HDL] design roots: unresolved instance "
							+ instance.getName() + " in " + entity.getName());
				}
			}
		}
	}

	/** Records the non-test networks that no other non-test entity instantiates. */
	private void collectDesignRoots() {
		for (Entity entity : allEntities) {
			boolean isDesignRoot = entity instanceof DPN
					&& !SimTargetSelector.isTest(entity)
					&& !instantiated.contains(entity.getName());
			if (isDesignRoot) {
				designRoots.add(entity.getName());
			}
		}
	}

	/**
	 * DpnPrinter.resetActual gives an instance spanning 2+ clock domains the RAW reset (no single domain is
	 * right for all of its flip-flops). Such a sub-network then synchronizes the release itself, once per
	 * clock it uses, exactly like a root; otherwise every flip-flop inside a multi-clock sub-network left
	 * reset asynchronously. Transitive: a multi-clock instance inside it gets the same rule. Only networks of
	 * this run (a DPN in allEntities); built-ins (AsynchronousFIFO, SynchronizerFF) keep their own reset
	 * handling. Generic: synchronizesResets is false for every entity whatever this set holds, so the
	 * generic output is unchanged.
	 */
	private void addMultiClockSubNetworks() {
		Map<String, DPN> networks = new HashMap<>();
		for (Entity entity : allEntities) {
			if (entity instanceof DPN) {
				networks.put(entity.getName(), (DPN) entity);
			}
		}

		Deque<String> toVisit = new ArrayDeque<>(designRoots);
		while (!toVisit.isEmpty()) {
			DPN parent = networks.get(toVisit.pop());
			if (parent == null) {
				continue;
			}
			for (Instance instance : parent.getInstances()) {
				String child = BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
				if (isMultiClockSubNetwork(instance, child, networks) && designRoots.add(child)) {
					toVisit.push(child);
				}
			}
		}
	}

	/** Whether the instance is a non-test network of this run that is clocked by more than one clock. */
	private static boolean isMultiClockSubNetwork(Instance instance, String child, Map<String, DPN> networks) {
		JsonObject clocks = instance.getProperties() == null ? null
				: instance.getProperties().getAsJsonObject(IProperties.PROP_CLOCKS);
		boolean isNetworkOfThisRun = child != null && clocks != null && networks.containsKey(child);
		if (!isNetworkOfThisRun || SimTargetSelector.isTest(networks.get(child))) {
			return false;
		}
		Set<String> domains = new HashSet<>();
		clocks.entrySet().forEach(entry -> domains.add(entry.getValue().getAsString()));
		return domains.size() > 1;
	}

	/**
	 * Returns the entities that get a timing-constraints file: the tops. A top is a design root -- non-test,
	 * no non-test network instantiates it (its testbench may) -- for a task as well as a network, so a lone
	 * task file gets one too. The std library modules are emitted whole (pruned later), never as tops.
	 *
	 * @param topName the one entity asked for with {@code --top}, or null for every top
	 * @param transformFailed names of the entities whose transform failed; they are not emitted
	 */
	List<Entity> topEntities(String topName, Set<String> transformFailed) {
		Set<String> testInline = inlineTasksOfTests();
		List<Entity> tops = new ArrayList<>();
		for (Entity entity : allEntities) {
			String name = entity.getName();
			boolean isTop = !SimTargetSelector.isTest(entity) && !instantiated.contains(name)
					&& !testInline.contains(name)
					&& !name.startsWith("std.")
					&& !transformFailed.contains(name)
					&& (topName == null || topName.equals(name));
			if (isTop) {
				tops.add(entity);
			}
		}
		return tops;
	}

	/** Returns the inline tasks of test networks (`m = new task {...}` -> {@code <Net>_m}): not tops. */
	private Set<String> inlineTasksOfTests() {
		Set<String> testInline = new LinkedHashSet<>();
		for (Entity entity : allEntities) {
			if (!(entity instanceof DPN) || !SimTargetSelector.isTest(entity)) {
				continue;
			}
			for (Instance instance : ((DPN) entity).getInstances()) {
				String child = BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
				if ((entity.getName() + "_" + instance.getName()).equals(child)) {
					testInline.add(child);
				}
			}
		}
		return testInline;
	}
}
