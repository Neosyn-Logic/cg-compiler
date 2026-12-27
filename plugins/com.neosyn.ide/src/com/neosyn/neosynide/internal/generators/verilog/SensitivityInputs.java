/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog;

import static com.neosyn.core.IProperties.PROP_CLOCKS;

import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.InstCall;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.neosynide.internal.generators.Namer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;

/**
 * The module state a FUNCTION reads, which it must take as inputs when it is called
 * from the combinational process.
 *
 * <p>IEEE 1364 makes {@code always @(*)} sensitive to the identifiers the block reads itself --
 * a called function's ARGUMENTS -- not to the module signals the function's body reads. Passing
 * the scalars a scheduler function reads directly ({@code SchedulerInputs}); two reads
 * were still invisible, and {@code ready} stayed stale in every event-driven simulator (the
 * producer saw 0, the clocked block took the word, the same word was taken twice):
 * <ul>
 * <li>a state ARRAY: the scheduler copies it word by word into a local
 * ({@code local_busy[i] = busy[i]}), and Verilog-2001 cannot pass an array to a function;</li>
 * <li>a user function the scheduler, or a combinational output's body, calls: the function reads
 * the state register itself ({@code room = (c < 2)}) and is called with the dummy {@code 1'b1}.</li>
 * </ul>
 * Synthesis was right (Yosys reads the body); iverilog was not. Fast Sim and GHDL were right.
 *
 * <p>The fix, in the same spirit: such a function takes every state variable it reads,
 * directly or through the functions it calls, as an input. A scalar is passed under its own name
 * (the input shadows the module register, so the body prints unchanged). An array is passed as
 * {@code _sense_<array>}, one wire holding all its words, declared once in the module; the body
 * keeps reading the module array, and the wire exists so that the call -- and so {@code @(*)} --
 * changes when a word does.
 *
 * <p>Only where it matters: in an actor that prints a combinational process, for the schedulers
 * and the user functions reachable from it (from a scheduler or an action's combinational body).
 * Every other function and call prints as before.
 */
public final class SensitivityInputs {

	private static final String CARRIER = "_sense_";

	private SensitivityInputs() {
	}

	/** Whether the actor prints {@code always @(*)}: same rule as ActorPrinter.printActor. */
	public static boolean printsCombinationalProcess(Actor actor) {
		if (actor.getProperties() != null && actor.getProperties().has(PROP_CLOCKS)
				&& actor.getProperties().getAsJsonArray(PROP_CLOCKS).size() == 0) {
			return true;
		}
		for (Port port : actor.getInputs()) {
			if (port.getInterface() != null && port.getInterface().isSyncReady()) {
				return true;
			}
		}
		for (Port port : actor.getOutputs()) {
			if (!port.isSynchronous()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The extra inputs of a user function: the state it reads, directly or through its callees,
	 * when the combinational process calls it (directly or through other functions); else none.
	 */
	public static List<Var> ofFunction(Procedure function) {
		EObject container = function.eContainer();
		if (!(container instanceof Actor)) {
			return Collections.emptyList();
		}
		Actor actor = (Actor) container;
		if (!actor.getProcedures().contains(function) || !printsCombinationalProcess(actor)
				|| !reachableFromCombinational(actor).contains(function)) {
			return Collections.emptyList();
		}
		return reads(function, new HashSet<>(), new LinkedHashSet<>());
	}

	/**
	 * What a scheduler function must ALSO take beyond {@code direct} (the scalars it reads itself are already
	 * passed): the arrays it reads and the state its callees read -- only when the actor prints a combinational
	 * process.
	 */
	public static List<Var> extraForScheduler(Action action, List<Var> direct) {
		Procedure scheduler = action.getScheduler();
		EObject container = action.eContainer();
		if (scheduler == null || !(container instanceof Actor) || !printsCombinationalProcess((Actor) container)) {
			return Collections.emptyList();
		}
		List<Var> all = reads(scheduler, new HashSet<>(), new LinkedHashSet<>());
		all.removeAll(direct);
		// The direct reads already pass the scalars the scheduler reads itself (all.removeAll above), and
		// leaves out the constants and its own locals, which reads() leaves out too
		return all;
	}

	/** The arrays that need a {@code _sense_} wire in this actor, in a stable order. */
	public static List<Var> arrays(Actor actor) {
		Set<Var> arrays = new LinkedHashSet<>();
		if (!printsCombinationalProcess(actor)) {
			return new ArrayList<>(arrays);
		}
		for (Procedure function : actor.getProcedures()) {
			for (Var var : ofFunction(function)) {
				if (var.getType().isArray()) {
					arrays.add(var);
				}
			}
		}
		for (Action action : actor.getActions()) {
			if (action.getScheduler() == null) {
				continue;
			}
			for (Var var : reads(action.getScheduler(), new HashSet<>(), new LinkedHashSet<>())) {
				if (var.getType().isArray()) {
					arrays.add(var);
				}
			}
		}
		return new ArrayList<>(arrays);
	}

	/** {@code input <decl>} for one extra input. */
	public static String declaration(VerilogIrPrinter printer, Namer namer, Var var) {
		if (var.getType().isArray()) {
			return "input [" + (bits(var) - 1) + " : 0] " + carrier(namer, var);
		}
		return "input " + printer.doSwitch(var);
	}

	/** The argument a call passes for one extra input. */
	public static String argument(Namer namer, Var var) {
		return var.getType().isArray() ? carrier(namer, var) : namer.getName(var).toString();
	}

	/** The module wire that carries every word of {@code array}. */
	public static String carrier(Namer namer, Var array) {
		return CARRIER + namer.getName(array).toString().replaceAll("[^A-Za-z0-9_$]", "");
	}

	/** Words of the (flattened) array. */
	public static int words(Var array) {
		int n = 1;
		for (int d : ((TypeArray) array.getType()).getDimensions()) {
			n *= d;
		}
		return n;
	}

	/** Bits of one word. */
	public static int width(Var array) {
		return TypeUtil.getSize(((TypeArray) array.getType()).getElementType());
	}

	private static int bits(Var array) {
		return words(array) * width(array);
	}

	/** The user functions the combinational process can reach: from schedulers and combinational bodies. */
	private static Set<Procedure> reachableFromCombinational(Actor actor) {
		Set<Procedure> reached = new HashSet<>();
		Deque<Procedure> work = new ArrayDeque<>();
		for (Action action : actor.getActions()) {
			if (action.getScheduler() != null) {
				work.add(action.getScheduler());
			}
			if (action.getCombinational() != null) {
				work.add(action.getCombinational());
			}
		}
		Set<Procedure> seen = new HashSet<>();
		while (!work.isEmpty()) {
			Procedure procedure = work.poll();
			if (!seen.add(procedure)) {
				continue;
			}
			for (Iterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
				EObject object = it.next();
				if (object instanceof InstCall) {
					Procedure callee = ((InstCall) object).getProcedure();
					if (callee != null && actor.getProcedures().contains(callee)) {
						reached.add(callee);
						work.add(callee);
					}
				}
			}
		}
		return reached;
	}

	/**
	 * The module signals {@code procedure} reads, directly or through its callees, in order of
	 * first use: state variables (scalars and arrays) and port signals. Not its own parameters
	 * and locals, nor constant state (a {@code localparam}).
	 */
	private static List<Var> reads(Procedure procedure, Set<Procedure> seen, LinkedHashSet<Var> into) {
		if (seen.add(procedure)) {
			for (Iterator<EObject> it = procedure.eAllContents(); it.hasNext();) {
				EObject object = it.next();
				if (object instanceof Use) {
					Var variable = ((Use) object).getVariable();
					if (isModuleSignal(variable)) {
						into.add(variable);
					}
				} else if (object instanceof InstCall && ((InstCall) object).getProcedure() != null
						&& !((InstCall) object).isAssert() && !((InstCall) object).isPrint()) {
					reads(((InstCall) object).getProcedure(), seen, into);
				}
			}
		}
		return new ArrayList<>(into);
	}

	private static boolean isModuleSignal(Var variable) {
		if (variable == null || variable.eContainer() instanceof Procedure) {
			return false;
		}
		if (variable.eContainer() instanceof Entity && !(variable instanceof Port)) {
			// a state variable: a constant scalar is a localparam, a constant array never changes
			return variable.isAssignable();
		}
		return true;
	}

}
