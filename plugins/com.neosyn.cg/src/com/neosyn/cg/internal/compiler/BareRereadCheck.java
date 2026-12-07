/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.compiler;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.internal.scheduler.Schedule;
import com.neosyn.models.dpn.Actor;

/**
 * A read of a BARE port that the same pass of {@code loop()} had already read.
 *
 * <p>TRAPS T282. The scheduler starts a new clock at such a read, so it returns the port's value one
 * clock later, and the pass takes one clock more. Some code relies on it -- the Ethernet PHY steps over
 * the two MDIO turnaround bits with {@code mdi.read(); mdi.read();}, a test waits out a RAM's latency
 * by reading {@code q} twice -- but where the two reads were meant to see one value (a user's design:
 * {@code if (lost.read()) print(...); assert(!lost.read());}) the extra clock is silent. The decision
 * was a warning (2026-11-19) over making both reads the same clock, which would have broken the PHY.
 * {@code fence;} before the second read makes the wait explicit and silences it.
 */
public final class BareRereadCheck {

	private BareRereadCheck() {
	}

	/** One warning per source line, as {@code file:line: message}. */
	public static List<String> rereads(Actor actor) {
		String file = actor.getFileName() == null ? "?" : actor.getFileName().replaceAll(".*[/\\\\]", "");
		List<String> warnings = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		for (VarRef ref : Schedule.bareRereads(actor)) {
			INode node = NodeModelUtils.findActualNodeFor(ref);
			String line = node == null ? "?" : String.valueOf(node.getStartLine());
			String name = ref.getVariable() == null ? "?" : ref.getVariable().getName();
			if (!seen.add(line + ":" + name)) {
				continue;
			}
			warnings.add(file + ":" + line + ": bare port `" + name + "` is read a second time in this pass of"
					+ " loop(): each read of a bare port takes its own clock, so this read sees the value one"
					+ " clock later (it may differ) and the pass takes one clock more. To use the same value,"
					+ " read it once into a local; if the wait is intended, put `fence;` before this read.");
		}
		// TRAPS T288: read before a clock break that another statement caused (a second write, ...).
		// This read adds no clock, so the fix point is that statement's line, not this read: a
		// `fence;` right before this read would add a clock of its own.
		for (Schedule.CarriedReread carried : Schedule.carriedRereads(actor)) {
			INode node = NodeModelUtils.findActualNodeFor(carried.read);
			String line = node == null ? "?" : String.valueOf(node.getStartLine());
			INode split = carried.splitAt == null ? null : NodeModelUtils.findActualNodeFor(carried.splitAt);
			String splitLine = split == null ? "?" : String.valueOf(split.getStartLine());
			String name = carried.read.getVariable() == null ? "?" : carried.read.getVariable().getName();
			if (!seen.add(line + ":" + name)) {
				continue;
			}
			warnings.add(file + ":" + line + ": bare port `" + name + "` was already read in this pass of loop(),"
					+ " before the clock break at line " + splitLine + " (" + carried.splitWhy + "): this read sees"
					+ " the value at least one clock later (it may differ). To use the same value, read it once"
					+ " into a local before line " + splitLine + "; if the later value is intended, put `fence;`"
					+ " before the statement at line " + splitLine + " to make that break explicit (no extra clock).");
		}
		return warnings;
	}
}
