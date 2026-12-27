/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import static com.neosyn.neosynide.transformations.StreamLinkMarker.PROP_DIRECT_HELD_INPUTS;
import static com.neosyn.neosynide.transformations.StreamLinkMarker.PROP_DIRECT_HELD_OUTPUTS;
import static com.neosyn.neosynide.transformations.StreamLinks.MAX_DEPTH;
import static com.neosyn.neosynide.transformations.StreamLinks.bothOnInstances;
import static com.neosyn.neosynide.transformations.StreamLinks.instantiatedNames;
import static com.neosyn.neosynide.transformations.StreamLinks.kindOf;
import static com.neosyn.neosynide.transformations.StreamLinks.resolved;
import static com.neosyn.neosynide.transformations.StreamLinks.targetsOf;

import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.graph.Edge;
import com.neosyn.neosynide.transformations.StreamLinks.Kind;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Finds rings of held links, which are combinational loops between {@code ready} signals. See
 * {@link StreamLinkMarker#findReadyLoops} for why a ring cannot be built.
 */
final class ReadyLoopFinder {

	/** One leaf end of a link: the instance path from the root network, and the endpoint. */
	private static final class LeafEnd {
		final String path;
		final Endpoint endpoint;

		LeafEnd(String path, Endpoint endpoint) {
			this.path = path;
			this.endpoint = endpoint;
		}

		String portName() {
			return endpoint.getPort().getName();
		}

		Entity entity() {
			return endpoint.getInstance().getEntity();
		}
	}

	/** A direct held task-to-task stream link, with the leaf instance paths of both ends. */
	private static final class HeldLink {
		final LeafEnd producer;
		final LeafEnd consumer;

		HeldLink(LeafEnd producer, LeafEnd consumer) {
			this.producer = producer;
			this.consumer = consumer;
		}

		@Override
		public String toString() {
			return producer.path + "." + producer.portName() + " -> " + consumer.path + "." + consumer.portName();
		}
	}

	/** Search state of a link: not visited yet is 0. */
	private static final int ON_STACK = 1;
	private static final int DONE = 2;

	private ReadyLoopFinder() {
	}

	/** One message per distinct ring among the root networks of {@code entities}; empty when none. */
	static List<String> find(Iterable<? extends Entity> entities) {
		Set<String> instantiated = instantiatedNames(entities);
		List<String> messages = new ArrayList<>();
		Set<String> reported = new HashSet<>();
		for (Entity entity : entities) {
			if (!isRootNetwork(entity, instantiated)) {
				continue;
			}
			List<HeldLink> links = new ArrayList<>();
			collectHeldLinks((DPN) entity, "", links, 0);
			Optional<List<HeldLink>> ring = findRing(links);
			if (ring.isPresent()) {
				String key = describe(ring.get());
				if (reported.add(entity.getName() + ": " + key)) {
					messages.add(message(entity, key));
				}
			}
		}
		return messages;
	}

	private static String describe(List<HeldLink> ring) {
		List<String> names = new ArrayList<>();
		for (HeldLink link : ring) {
			names.add(link.toString());
		}
		return String.join(", ", names);
	}

	private static boolean isRootNetwork(Entity entity, Set<String> instantiated) {
		return entity instanceof DPN && !entity.eIsProxy() && entity.getName() != null
				&& !instantiated.contains(entity.getName());
	}

	private static String message(Entity root, String ring) {
		return "Combinational loop between stream links in " + root.getSimpleName() + ": " + ring
				+ ". Each task's input `ready` here follows the `ready` of its own stream output, so the"
				+ " `ready` signals depend on each other with no register between them. The generated"
				+ " Verilog/VHDL does not run in an HDL simulator (time stops) and is rejected by synthesis"
				+ " as a combinational loop; the bytecode simulator does not show it. Break the ring on one"
				+ " link: put a std.fifo.SynchronousFIFO between the two tasks, or make the answer a `push`"
				+ " port and send the next request only after the answer is read.";
	}

	private static void collectHeldLinks(DPN dpn, String path, List<HeldLink> links, int depth) {
		if (depth >= MAX_DEPTH) {
			return;
		}
		addLinksOf(dpn, path, links);
		for (Instance instance : dpn.getInstances()) {
			if (instance.getEntity() instanceof DPN && !instance.getEntity().eIsProxy()) {
				collectHeldLinks((DPN) instance.getEntity(), join(path, instance.getName()), links, depth + 1);
			}
		}
	}

	private static void addLinksOf(DPN dpn, String path, List<HeldLink> links) {
		if (dpn.getGraph() == null) {
			return;
		}
		for (Edge edge : dpn.getGraph().getEdges()) {
			if (edge instanceof Connection) {
				heldLink((Connection) edge, path).ifPresent(links::add);
			}
		}
	}

	/** The direct held task-to-task link this connection forms, or empty when it is not one. */
	private static Optional<HeldLink> heldLink(Connection connection, String path) {
		Port sourcePort = resolved(connection.getSourcePort());
		Port targetPort = resolved(connection.getTargetPort());
		if (sourcePort == null || targetPort == null || sourcePort.getInterface() != InterfaceType.SYNC_READY
				|| targetPort.getInterface() != InterfaceType.SYNC_READY) {
			return Optional.empty();
		}
		Endpoint source = connection.getSourceEndpoint();
		Endpoint target = connection.getTargetEndpoint();
		if (!bothOnInstances(source, target)) {
			return Optional.empty();
		}
		Optional<LeafEnd> producer = leafProducer(source, path);
		Optional<List<LeafEnd>> consumers = leafConsumers(target, path, 0);
		if (producer.isEmpty() || consumers.isEmpty() || consumers.get().size() != 1) {
			return Optional.empty();
		}
		return taskLink(producer.get(), consumers.get().get(0));
	}

	/** The link between two tasks when both ends carry a held mark, else empty. */
	private static Optional<HeldLink> taskLink(LeafEnd producer, LeafEnd consumer) {
		if (kindOf(producer.endpoint) != Kind.TASK || kindOf(consumer.endpoint) != Kind.TASK) {
			return Optional.empty();
		}
		boolean held = StreamLinkMarker.isMarked(producer.entity(), PROP_DIRECT_HELD_OUTPUTS, producer.portName())
				&& StreamLinkMarker.isMarked(consumer.entity(), PROP_DIRECT_HELD_INPUTS, consumer.portName());
		return held ? Optional.of(new HeldLink(producer, consumer)) : Optional.empty();
	}

	private static String join(String path, String name) {
		return path.isEmpty() ? name : path + "/" + name;
	}

	/** {@link StreamLinks#resolveProducer}, keeping the instance path down to the leaf. */
	private static Optional<LeafEnd> leafProducer(Endpoint endpoint, String path) {
		Endpoint current = endpoint;
		String here = path;
		for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
			if (!current.hasInstance()) {
				return Optional.empty();
			}
			Entity entity = current.getInstance().getEntity();
			here = join(here, current.getInstance().getName());
			if (!(entity instanceof DPN)) {
				return Optional.of(new LeafEnd(here, current));
			}
			if (current.getPort().eContainer() != entity) {
				return Optional.empty();
			}
			current = ((DPN) entity).getIncoming(current.getPort());
		}
		return Optional.empty();
	}

	/** {@link StreamLinks#resolveConsumers}, keeping the instance path down to each leaf. */
	private static Optional<List<LeafEnd>> leafConsumers(Endpoint endpoint, String path, int depth) {
		if (endpoint == null || !endpoint.hasInstance() || depth >= MAX_DEPTH) {
			return Optional.empty();
		}
		Entity entity = endpoint.getInstance().getEntity();
		String here = join(path, endpoint.getInstance().getName());
		List<LeafEnd> leaves = new ArrayList<>();
		if (!(entity instanceof DPN)) {
			leaves.add(new LeafEnd(here, endpoint));
			return Optional.of(leaves);
		}
		if (endpoint.getPort().eContainer() != entity) {
			return Optional.empty();
		}
		for (Endpoint inner : targetsOf((DPN) entity, endpoint.getPort())) {
			Optional<List<LeafEnd>> found = leafConsumers(inner, here, depth + 1);
			if (found.isEmpty()) {
				return Optional.empty();
			}
			leaves.addAll(found.get());
		}
		return Optional.of(leaves);
	}

	/** A ring of links, each one's consumer {@code ready} following the next one's, or empty. */
	private static Optional<List<HeldLink>> findRing(List<HeldLink> links) {
		List<List<Integer>> next = successors(links);
		int[] state = new int[links.size()];
		List<Integer> stack = new ArrayList<>();
		for (int i = 0; i < links.size(); i++) {
			Optional<List<HeldLink>> ring = ringFrom(i, next, state, stack, links);
			if (ring.isPresent()) {
				return ring;
			}
		}
		return Optional.empty();
	}

	/** For each link, the links whose producer output its consumer's ready follows. */
	private static List<List<Integer>> successors(List<HeldLink> links) {
		List<List<Integer>> next = new ArrayList<>();
		for (HeldLink a : links) {
			List<Integer> found = new ArrayList<>();
			Entity task = a.consumer.entity();
			for (int j = 0; j < links.size(); j++) {
				HeldLink b = links.get(j);
				if (a.consumer.path.equals(b.producer.path) && task instanceof Actor
						&& ReadyDependency.processReads((Actor) task, b.producer.endpoint.getPort())) {
					found.add(j);
				}
			}
			next.add(found);
		}
		return next;
	}

	/** Depth-first search for a cycle; the stack holds the links on the current path. */
	private static Optional<List<HeldLink>> ringFrom(int i, List<List<Integer>> next, int[] state,
			List<Integer> stack, List<HeldLink> links) {
		if (state[i] == DONE) {
			return Optional.empty();
		}
		if (state[i] == ON_STACK) {
			List<HeldLink> ring = new ArrayList<>();
			for (int k = stack.indexOf(i); k < stack.size(); k++) {
				ring.add(links.get(stack.get(k)));
			}
			return Optional.of(ring);
		}
		state[i] = ON_STACK;
		stack.add(i);
		for (int j : next.get(i)) {
			Optional<List<HeldLink>> ring = ringFrom(j, next, state, stack, links);
			if (ring.isPresent()) {
				return ring;
			}
		}
		stack.remove(stack.size() - 1);
		state[i] = DONE;
		return Optional.empty();
	}
}
