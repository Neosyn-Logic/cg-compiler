/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.scheduler;

import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Port;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import org.eclipse.emf.ecore.EObject;

/**
 * What a {@link Schedule} noticed about an actor's reads and writes while it scheduled the task, kept for the
 * checks that run afterwards (split writes, re-reads, push inputs read under their own {@code available()}).
 * It lives outside the model on purpose: the actor is the key, and {@link #forget} clears it before the actor
 * is scheduled again.
 */
public final class ScheduleFindings {

	/**
	 * The push inputs read only under their own {@code available()}, by the source
	 * variable the read names. Such a read is kept out of every input pattern ({@link Schedule#read}), so a
	 * check that asks "which states read this port?" from the patterns alone misses it
	 * (PushInputMissedCheck). Recorded per actor, not per action: the branch actions a read is
	 * registered on are merged into others by {@code addPatterns} (IfBehaviorMono.join,
	 * DpnFactory.copy), which carries patterns only -- the check finds the states that do the read
	 * in the transitions' bodies instead.
	 */
	private static final Map<Actor, Map<Variable, Port>> GUARDED_READS =
			Collections.synchronizedMap(new WeakHashMap<>());

	/** The push inputs read under their own available() in {@code actor}, by source variable. */
	public static Map<Variable, Port> guardedReads(Actor actor) {
		Map<Variable, Port> map = GUARDED_READS.get(actor);
		return map == null ? Collections.emptyMap() : map;
	}

	/**
	 * A write to a port the current cycle had ALREADY written -- the scheduler starts a
	 * new cycle there, so one pass of the loop takes more than one cycle on that path. Recorded per
	 * actor (like {@link Schedule.ReadAfterWrite}) for PushInputMissedCheck: a push input read in only some
	 * of the resulting states loses the values sent while the task is in the others.
	 */
	public static final class WriteSplit {
		public final Port port;
		public final StatementWrite write;

		WriteSplit(Port port, StatementWrite write) {
			this.port = port;
			this.write = write;
		}
	}

	private static final Map<Actor, Set<WriteSplit>> WRITE_SPLITS =
			Collections.synchronizedMap(new WeakHashMap<>());

	/**
	 * Returns the writes of {@code actor} that forced a new cycle, or an empty set.
	 */
	public static Set<WriteSplit> writeSplits(Actor actor) {
		Set<WriteSplit> set = WRITE_SPLITS.get(actor);
		return set == null ? Collections.emptySet() : set;
	}

	/**
	 * Reads of a BARE port that the same pass had already read -- the scheduler starts
	 * a new clock there, so the read returns the port's value one clock (or more) later.
	 */
	private static final Map<Actor, Set<VarRef>> BARE_REREADS =
			Collections.synchronizedMap(new WeakHashMap<>());

	/**
	 * Returns the bare-port reads of {@code actor} that read the port a second time in one pass, or an empty set.
	 */
	public static Set<VarRef> bareRereads(Actor actor) {
		Set<VarRef> set = BARE_REREADS.get(actor);
		return set == null ? Collections.emptySet() : set;
	}

	/** A bare read of a port read before an implicit split in the same pass, and that split. */
	public static final class CarriedReread {
		public final VarRef read;
		public final EObject splitAt;
		public final String splitWhy;

		CarriedReread(VarRef read, EObject splitAt, String splitWhy) {
			this.read = read;
			this.splitAt = splitAt;
			this.splitWhy = splitWhy;
		}
	}

	private static final Map<Actor, List<CarriedReread>> CARRIED_REREADS =
			Collections.synchronizedMap(new WeakHashMap<>());

	/**
	 * Returns the bare re-reads of {@code actor} that an implicit split carried over, or an empty list.
	 */
	public static List<CarriedReread> carriedRereads(Actor actor) {
		List<CarriedReread> list = CARRIED_REREADS.get(actor);
		return list == null ? Collections.emptyList() : list;
	}

	/** Notes that {@code port} is read only under its own available() in {@code actor}, via {@code variable}. */
	static void recordGuardedRead(Actor actor, Variable variable, Port port) {
		GUARDED_READS.computeIfAbsent(actor, a -> Collections.synchronizedMap(new LinkedHashMap<>()))
				.put(variable, port);
	}

	/** Notes a write of {@code port} in {@code write} that forced a new cycle. */
	static void recordWriteSplit(Actor actor, Port port, StatementWrite write) {
		WRITE_SPLITS.computeIfAbsent(actor, a -> Collections.synchronizedSet(new LinkedHashSet<>()))
				.add(new WriteSplit(port, write));
	}

	/** Notes a second read of a bare port. */
	static void recordBareReread(Actor actor, VarRef ref) {
		BARE_REREADS.computeIfAbsent(actor, a -> Collections.synchronizedSet(new LinkedHashSet<>())).add(ref);
	}

	/** Notes a bare read that comes after an implicit split, which carried the earlier read of the port over. */
	static void recordCarriedReread(Actor actor, VarRef ref, EObject splitAt, String splitWhy) {
		CARRIED_REREADS.computeIfAbsent(actor, a -> Collections.synchronizedList(new ArrayList<>()))
				.add(new CarriedReread(ref, splitAt, splitWhy));
	}

	/**
	 * Drops what was noted about {@code actor}'s bare re-reads, carried re-reads, split writes and guarded reads.
	 */
	static void forget(Actor actor) {
		WRITE_SPLITS.remove(actor);
		BARE_REREADS.remove(actor);
		CARRIED_REREADS.remove(actor);
		GUARDED_READS.remove(actor);
	}

	private ScheduleFindings() {
	}
}
