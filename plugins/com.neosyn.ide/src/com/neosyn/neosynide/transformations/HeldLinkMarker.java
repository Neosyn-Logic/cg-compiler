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
import static com.neosyn.neosynide.transformations.StreamLinkMarker.PROP_NON_HELD_INPUTS;
import static com.neosyn.neosynide.transformations.StreamLinkMarker.PROP_NON_HELD_OUTPUTS;
import static com.neosyn.neosynide.transformations.StreamLinks.addPortName;
import static com.neosyn.neosynide.transformations.StreamLinks.bothOnInstances;
import static com.neosyn.neosynide.transformations.StreamLinks.isTask;
import static com.neosyn.neosynide.transformations.StreamLinks.kindOf;
import static com.neosyn.neosynide.transformations.StreamLinks.resolveConsumers;
import static com.neosyn.neosynide.transformations.StreamLinks.resolveProducer;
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
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Writes the held / non-held port marks that {@link StreamLinkMarker} documents, link by link. */
final class HeldLinkMarker {

	private HeldLinkMarker() {
	}

	/** Marks every stream connection of {@code entity} and of the networks it instantiates, once each. */
	static void markRecursive(Entity entity, Set<Entity> visited) {
		if (!(entity instanceof DPN) || !visited.add(entity)) {
			return;
		}
		DPN dpn = (DPN) entity;

		if (dpn.getGraph() != null) {
			for (Edge edge : dpn.getGraph().getEdges()) {
				if (edge instanceof Connection) {
					markConnection((Connection) edge);
				}
			}
		}

		for (Instance instance : dpn.getInstances()) {
			markRecursive(instance.getEntity(), visited);
		}
	}

	private static void markConnection(Connection connection) {
		// A built-in's port in a connection is often an unresolved proxy whose interface reads as the
		// default. Judged unresolved, every FIFO link looked like a non-stream connection and was
		// skipped, so a module fed by a FIFO in one network and a task in another took whichever
		// handshake the task context gave it.
		Port sourcePort = resolved(connection.getSourcePort());
		Port targetPort = resolved(connection.getTargetPort());
		if (sourcePort == null || targetPort == null) {
			return;
		}
		if (sourcePort.getInterface() != InterfaceType.SYNC_READY
				|| targetPort.getInterface() != InterfaceType.SYNC_READY) {
			return;
		}
		Endpoint source = connection.getSourceEndpoint();
		Endpoint target = connection.getTargetEndpoint();
		// A connection from the enclosing network's own input, or to its own output, is one
		// segment of a longer link; the parent network sees both real ends and resolves it.
		if (!bothOnInstances(source, target)) {
			return;
		}

		Endpoint producer = resolveProducer(source);
		Optional<List<Endpoint>> consumers = resolveConsumers(target, 0);
		if (producer == null || consumers.isEmpty() || consumers.get().size() != 1) {
			return; // leaves the network, or fans out: not a single direct link
		}
		markEnds(producer, consumers.get().get(0));
	}

	/**
	 * A held link: each end is a generated task or a built-in that holds its value until taken. Marks
	 * go on the TASK ends only -- a built-in's module is fixed HDL, and its entity is often a shared
	 * proxy.
	 */
	private static void markEnds(Endpoint producer, Endpoint consumer) {
		Kind producerKind = kindOf(producer);
		Kind consumerKind = kindOf(consumer);
		boolean held = producerKind != Kind.NON_HELD && consumerKind != Kind.NON_HELD;
		if (producerKind == Kind.TASK) {
			addPortName(producer.getInstance().getEntity(),
					held ? PROP_DIRECT_HELD_OUTPUTS : PROP_NON_HELD_OUTPUTS, producer.getPort().getName());
		}
		if (consumerKind == Kind.TASK) {
			addPortName(consumer.getInstance().getEntity(),
					held ? PROP_DIRECT_HELD_INPUTS : PROP_NON_HELD_INPUTS, consumer.getPort().getName());
		}
	}

	/** Marks the stream ports of a root entity that face the customer's logic. */
	static void markRootOutputs(Entity root) {
		if (isTask(root)) {
			markRootTask(root);
		} else if (root instanceof DPN && !root.eIsProxy()) {
			markRootNetworkInputs((DPN) root);
			markRootNetworkOutputs((DPN) root);
		}
	}

	private static void markRootTask(Entity root) {
		for (Port output : root.getOutputs()) {
			if (output.getInterface() == InterfaceType.SYNC_READY) {
				addPortName(root, PROP_DIRECT_HELD_OUTPUTS, output.getName());
			}
		}
		// The producer outside is a standard valid/ready source too: it holds its value until
		// taken. Marked held, a relay's input ready follows its own output slot (`dout_ready ||
		// !dout_valid`, the ready-chain rule); left registered it was `!stall`, a cycle late.
		for (Port input : root.getInputs()) {
			if (input.getInterface() == InterfaceType.SYNC_READY) {
				addPortName(root, PROP_DIRECT_HELD_INPUTS, input.getName());
			}
		}
	}

	private static void markRootNetworkInputs(DPN dpn) {
		for (Port input : dpn.getInputs()) {
			if (input.getInterface() != InterfaceType.SYNC_READY) {
				continue;
			}
			Optional<List<Endpoint>> consumers = consumersOf(dpn, input);
			// one consumer only, as in markConnection: a fan-out is not a single direct link
			if (consumers.isPresent() && consumers.get().size() == 1 && kindOf(consumers.get().get(0)) == Kind.TASK) {
				Endpoint consumer = consumers.get().get(0);
				addPortName(consumer.getInstance().getEntity(), PROP_DIRECT_HELD_INPUTS, consumer.getPort().getName());
			}
		}
	}

	/** The leaf consumers of a network input, or empty when some path does not end at a leaf. */
	private static Optional<List<Endpoint>> consumersOf(DPN dpn, Port input) {
		List<Endpoint> consumers = new ArrayList<>();
		for (Endpoint target : targetsOf(dpn, input)) {
			Optional<List<Endpoint>> found = resolveConsumers(target, 0);
			if (found.isEmpty()) {
				return Optional.empty();
			}
			consumers.addAll(found.get());
		}
		return Optional.of(consumers);
	}

	private static void markRootNetworkOutputs(DPN dpn) {
		for (Port output : dpn.getOutputs()) {
			if (output.getInterface() != InterfaceType.SYNC_READY) {
				continue;
			}
			Endpoint producer = resolveProducer(dpn.getIncoming(output));
			if (producer != null && kindOf(producer) == Kind.TASK) {
				addPortName(producer.getInstance().getEntity(), PROP_DIRECT_HELD_OUTPUTS,
						producer.getPort().getName());
			}
		}
	}

	/** Marks the stream inputs of a testbench's synthetic checkers that are fed by a holding producer. */
	static void markTestbenchChecker(DPN testbench) {
		if (testbench.getGraph() == null) {
			return;
		}
		for (Edge edge : testbench.getGraph().getEdges()) {
			if (edge instanceof Connection) {
				markCheckerInput((Connection) edge);
			}
		}
	}

	private static void markCheckerInput(Connection connection) {
		Endpoint source = connection.getSourceEndpoint();
		Endpoint target = connection.getTargetEndpoint();
		if (!bothOnInstances(source, target)) {
			return;
		}
		Entity checker = target.getInstance().getEntity();
		if (!isSyntheticActor(checker)) {
			return;
		}
		Port sourcePort = resolved(connection.getSourcePort());
		Port targetPort = connection.getTargetPort();
		if (sourcePort == null || targetPort == null || sourcePort.getInterface() != InterfaceType.SYNC_READY
				|| targetPort.getInterface() != InterfaceType.SYNC_READY) {
			return;
		}
		Endpoint producer = resolveProducer(source);
		if (producer != null && kindOf(producer) != Kind.NON_HELD) {
			addPortName(checker, PROP_DIRECT_HELD_INPUTS, targetPort.getName());
		}
	}

	private static boolean isSyntheticActor(Entity entity) {
		return entity instanceof Actor && entity.getProperties() != null && entity.getProperties().has("synthetic");
	}
}
