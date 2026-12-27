/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import static com.neosyn.neosynide.transformations.StreamLinks.isRecorded;

import com.google.gson.JsonArray;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.Var;
import com.neosyn.models.util.EcoreHelper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Marks the ports of <em>direct held-producer stream links</em> so the Verilog backend can
 * emit a standard (non-pipelined) ready/valid handshake for them.
 *
 * <p>A {@code sync ready} stream connection has two incompatible producer flavours:
 * <ul>
 * <li>a <b>registered</b> producer drives {@code valid} one cycle <em>after</em> it sees
 * {@code ready} — its consumer must pulse {@code ready} only while waiting ({@code ready = !valid})
 * or it takes two values;</li>
 * <li>a <b>held</b> producer presents {@code valid} <em>with</em> the data and holds it until
 * taken — its consumer must assert {@code ready = 1} and the producer must not advance until
 * {@code ready} is seen.</li>
 * </ul>
 * The two need opposite consumer logic and the consumer cannot tell them apart locally, so
 * {@link AddReadyAssignments} defaults to the registered ({@code !valid}) form. This marker finds
 * the HELD links -- both ends a plain generated task or a built-in that holds its value
 * (such as {@code std.fifo.SynchronousFIFO}, which is first-word-fall-through) -- and records,
 * in each TASK end's {@code properties}, the port names that carry one
 * ({@link #PROP_DIRECT_HELD_INPUTS} on a consumer, {@link #PROP_DIRECT_HELD_OUTPUTS}
 * on a producer). {@code AddReadyAssignments} (consumer) and {@code SynchronousPrinter} (producer
 * hold) read those marks. Only links to other built-ins, external entities and a design's own
 * ports keep the registered form.
 *
 * <p><b>A link is followed through network boundaries</b>. A sub-network
 * adds no register, so a task writing its network's stream output is as direct a producer as a
 * sibling task. Judging only the connection at hand missed exactly that: in the UDP-IP-Stack,
 * {@code UDP_Send}'s inline task writes {@code UDP_Send.dout}, {@code UDP_Top} re-exports it and
 * {@code IpTop} wires it to the {@code IP_Send} task — task to task, two boundaries apart. Left
 * unmarked, the consumer took the registered handshake and the producer the stall path, which
 * overwrote every value presented while {@code IP_Send} was not reading: 31 bytes of every UDP
 * reply. Each connection between instances is now resolved to its leaf endpoints; a connection
 * touching the enclosing network's own port is skipped, because the parent network resolves it.
 *
 * <p><b>One module serves every context.</b> An actor is shared by all its instantiations, so a
 * port fed by a held task in one network and by a FIFO in another cannot have both handshakes.
 * The non-held side is recorded too ({@link #PROP_NON_HELD_INPUTS}/{@link #PROP_NON_HELD_OUTPUTS})
 * and {@link #isMarked} reports a held mark only when no context contradicts it, so such a port
 * keeps the historical registered form whatever order the networks are visited in.
 *
 * <p>Runs once up-front over the whole entity hierarchy — {@code collectEntities} transforms
 * leaf actors before their parent network, so the marks must exist before any per-actor
 * transformation runs. Idempotent.
 */
public final class StreamLinkMarker {

	/** Consumer-actor property: JSON array of input-port names fed by a direct held producer. */
	public static final String PROP_DIRECT_HELD_INPUTS = "cgDirectHeldInputs";

	/** Producer-actor property: JSON array of output-port names driving a direct held consumer. */
	public static final String PROP_DIRECT_HELD_OUTPUTS = "cgDirectHeldOutputs";

	/** Consumer-actor property: input-port names that some context feeds from a NON-held producer. */
	public static final String PROP_NON_HELD_INPUTS = "cgNonHeldInputs";

	/** Producer-actor property: output-port names that some context wires to a NON-held consumer. */
	public static final String PROP_NON_HELD_OUTPUTS = "cgNonHeldOutputs";

	private StreamLinkMarker() {
	}

	/**
	 * Walks the entity hierarchy rooted at {@code top} and marks the ports of every direct
	 * held-producer stream link. Safe to call on any entity and any number of times.
	 */
	public static void mark(Entity top) {
		HeldLinkMarker.markRecursive(top, new LinkedHashSet<>());
	}

	/**
	 * Marks the stream ports that leave the design. A design's own stream OUTPUT -- one that leaves
	 * the design, so nothing in the project consumes it -- faces whatever the customer wires to it: a
	 * standard valid/ready consumer, which may hold {@code ready} low while {@code valid} is high.
	 * Only a HELD producer is safe against that. But no connection reaches such a port
	 * ({@link #mark} skips a network's own ports, and a task generated alone is not a network at
	 * all), so it kept the registered stall path and dropped every value presented while the
	 * consumer was not ready: a one-line relay lost 77 of 79 values under back-pressure.
	 *
	 * <p>Here a <em>root</em> is an entity of {@code entities} that no network among them
	 * instantiates. Each stream output of a root task, and the task driving each stream output
	 * of a root network, is marked held. A non-held context recorded for the same port still wins
	 * ({@link #isMarked}). Called after {@link #mark} has run on every entity, by HDL generation
	 * AND the simulator, over the same project-wide set, so the three back ends agree.
	 */
	public static void markDesignRoots(Iterable<? extends Entity> entities) {
		Set<String> instantiated = StreamLinks.instantiatedNames(entities);
		for (Entity entity : entities) {
			if (entity != null && entity.getName() != null && !instantiated.contains(entity.getName())) {
				HeldLinkMarker.markRootOutputs(entity);
			}
		}
	}

	/**
	 * Marks a task's testbench checker. A testbench network is built after {@link #mark} ran, so its
	 * synthetic checker was never marked: it took the registered-producer handshake ({@code
	 * ready = !valid} in a state followed by a {@code null} vector) against a DUT that HOLDS its
	 * value -- the value was checked but not taken, and checked again. This marks the checker's
	 * stream inputs fed by a holding producer, and ONLY those: the DUT's own marks stay as its real
	 * networks set them, so a testbench can never change the design's module.
	 */
	public static void markTestbenchChecker(DPN testbench) {
		HeldLinkMarker.markTestbenchChecker(testbench);
	}

	/**
	 * True when {@code actor} is a <em>held producer</em>: its only stream output
	 * ({@code readyOutputs}, exactly one) carries a direct held link. Then the HDL gates the actor's
	 * WHOLE scheduler on that output ({@code if (ready || !valid)}): while its value waits unread,
	 * no action runs, not even one that writes no stream. Any other actor gates each action only on
	 * the stream outputs that action writes. The Verilog and VHDL printers and the simulator all ask
	 * here, so the three cannot disagree.
	 */
	public static boolean isDirectHeldProducer(Entity actor, List<Port> readyOutputs) {
		return readyOutputs.size() == 1 && isMarked(actor, PROP_DIRECT_HELD_OUTPUTS, readyOutputs.get(0).getName());
	}

	/**
	 * True when {@code action} writes a SYNCHRONOUS output (an event). A stream output is a one-value
	 * slot, so these are the actions of a held producer that must wait for it: a held stream, or a
	 * push -- a request whose answer could arrive while a later write waits, and be lost. An action
	 * that reads inputs into state, or sets a BARE output (a level, e.g. the 8088 queue's
	 * can_accept), never waits, so a push word drained into a queue is taken while the held value is
	 * unread.
	 */
	public static boolean writesSyncOutput(Action action) {
		if (action.getOutputPattern() != null) {
			for (Port port : action.getOutputPattern().getPorts()) {
				if (port.getInterface() != null && port.getInterface().isSync()) {
					return true;
				}
			}
		}
		for (Def def : EcoreHelper.getObjects(action.getBody(), Def.class)) {
			if (isSyncOutputOfActor(def.getVariable())) {
				return true;
			}
		}
		return false;
	}

	private static boolean isSyncOutputOfActor(Var variable) {
		if (!(variable instanceof Port) || !(variable.eContainer() instanceof Actor)) {
			return false;
		}
		Port port = (Port) variable;
		return ((Actor) port.eContainer()).getOutputs().contains(port) && port.getInterface() != null
				&& port.getInterface().isSync();
	}

	/** Returns {@code true} if the actor has any port recorded under {@code key}. */
	public static boolean hasAnyMark(Entity actor, String key) {
		if (actor == null || actor.getProperties() == null) {
			return false;
		}
		JsonArray names = actor.getProperties().getAsJsonArray(key);
		return names != null && names.size() > 0;
	}

	/**
	 * Returns {@code true} if {@code portName} is recorded under {@code key} in the actor's
	 * properties (used by the readers in the Verilog and VHDL backends). A held key
	 * ({@link #PROP_DIRECT_HELD_INPUTS}/{@link #PROP_DIRECT_HELD_OUTPUTS}) counts only when no
	 * context recorded the same port as non-held -- see the class comment.
	 */
	public static boolean isMarked(Entity actor, String key, String portName) {
		if (!isRecorded(actor, key, portName)) {
			return false;
		}
		String contradicting = null;
		if (PROP_DIRECT_HELD_INPUTS.equals(key)) {
			contradicting = PROP_NON_HELD_INPUTS;
		} else if (PROP_DIRECT_HELD_OUTPUTS.equals(key)) {
			contradicting = PROP_NON_HELD_OUTPUTS;
		}
		return contradicting == null || !isRecorded(actor, contradicting, portName);
	}

	/**
	 * Finds a combinational loop between {@code ready} signals. On a direct held link the consumer's
	 * input {@code ready} follows the {@code ready} of its own stream output when the consumer's
	 * combinational process reads it: an action that takes an input waits for that output's slot, or
	 * the task tests {@code out.ready()} ({@link ReadyDependency}).
	 * Chained one way that is a ready chain; when the links form a ring -- a request/answer pair
	 * between two tasks is the smallest -- each {@code ready} depends on itself through the others
	 * with no register in between. iverilog never advances time, and synthesis rejects it. A held
	 * built-in (a FIFO) ends a chain: its input ready is its own register.
	 *
	 * <p>Called after {@link #mark} and {@link #markDesignRoots}, over the same entities. Each
	 * root network is flattened with instance PATHS, so a sub-network instantiated twice cannot
	 * look like a ring. Returns one message per distinct ring; empty when there is none.
	 */
	public static List<String> findReadyLoops(Iterable<? extends Entity> entities) {
		return ReadyLoopFinder.find(entities);
	}
}
