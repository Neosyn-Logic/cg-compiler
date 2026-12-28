/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.instantiation;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * The one lock for the C⏚ compiler's shared state.
 *
 * <p>The language server compiles (generate, simulate, the views) with a second set of singletons, over a
 * copy of the sources, so the editor's validation takes no lock and shares nothing with a compile. This lock
 * keeps the compiles apart from each other.
 *
 * <p>The instantiator is a Guice {@code @Singleton} whose mappings are replaced on every compile
 * ({@code clearData()} + {@code updateDirect(module)}), and the code generators are singletons with per-run
 * fields. The language
 * server runs its custom requests -- IR generation, HDL generation, simulation, the FSM and Graph views
 * -- on pool threads, so without this lock a view refresh could wipe the mappings of a compile in
 * progress: AES failing IR generation in the IDE with "Port not found" while the CLI stayed
 * clean, reproduced 8/8 by requesting {@code neosyn/getFsm} during {@code neosyn/generateIR}.
 *
 * <p>Taken in ONE layer: the server's handlers ({@code IrGenerationHandler}, {@code HdlGenerationHandler},
 * {@code SimulationHandler}) take it in their public entries, and their callers -- the language server's
 * requests, the CLI -- never do (REFACTOR 2.4). A caller that needs the instantiator's mappings after a
 * compile reads them inside the handler's hold ({@code IrGenerationHandler.readInMemory}), not after it.
 *
 * <p>Reentrant, so a locked operation may call another (simulate -> generateIR -> generateIRForFile).
 * Hold it only around compiler work, never around a running simulation.
 */
public final class CompilerLock {

	private static final ReentrantLock LOCK = new ReentrantLock();

	private CompilerLock() {
	}

	/** Runs {@code body} holding the lock and returns its result. */
	public static <T> T call(Supplier<T> body) {
		LOCK.lock();
		try {
			return body.get();
		} finally {
			LOCK.unlock();
		}
	}

	/** Takes the lock only if no other thread holds it; after {@code true}, pair it with {@link #unlock()}. */
	public static boolean tryLock() {
		return LOCK.tryLock();
	}

	/** Takes the lock; pair it with {@link #unlock()} in a {@code finally}. */
	public static void lock() {
		LOCK.lock();
	}

	/** Releases one hold of the lock. */
	public static void unlock() {
		LOCK.unlock();
	}

	/** How many times the current thread holds the lock (0 if it does not). */
	public static int holdCount() {
		return LOCK.getHoldCount();
	}

	/**
	 * Releases the current thread's holds down to {@code holds}, a count read with {@link #holdCount()}
	 * before locking. For code that must release early on one path and also in a {@code finally}.
	 */
	public static void unlockTo(int holds) {
		while (LOCK.isHeldByCurrentThread() && LOCK.getHoldCount() > holds) {
			LOCK.unlock();
		}
	}
}
