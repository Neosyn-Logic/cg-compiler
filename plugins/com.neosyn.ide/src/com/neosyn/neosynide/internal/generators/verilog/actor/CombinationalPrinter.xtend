/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog.actor

import com.neosyn.models.dpn.Actor
import com.neosyn.neosynide.internal.generators.Namer
import java.util.ArrayList
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Set
import java.util.regex.Pattern
import com.neosyn.core.IPathResolver

/**
 * This class generates the combinational process for an actor.
 * 


 */
class CombinationalPrinter extends ProcessPrinter {

	new(Namer namer, IPathResolver pathResolver) {
		super(namer, pathResolver)
	}

	/**
	 * Print a combinational process.
	 */
	def printProcess(Actor actor, boolean combinational) {
		printProcess(actor, combinational, false)
	}

	/**
	 * Print a combinational process.
	 * @param skipFsm if true, skip FSM and print actions directly (for single-state FSMs)
	 */
	def printProcess(Actor actor, boolean combinational, boolean skipFsm) {
		val signals = new ArrayList
		if (combinational) {
			actor.inputs.forEach[port|
				signals += namer.getName(port)
				signals += port.additionalInputs.map[name]
			]
		}

		// workaround for empty sensitivity list
		if (signals.empty) {
			signals += '*'
		}

		val body = '''
		«resetPortFlags(actor.inputs, true)»
		«resetPorts(actor.outputs, true)»
		«IF actor.hasFsm && !skipFsm»
		«printFsm(actor.fsm, true)»
		«ELSE»
		«printActions(actor.actions, true, combinational)»
		«ENDIF»
		'''

		// TRAPS T295: a body that only gives output ports constants reads no signal, so `always @(*)`
		// has an empty sensitivity list and never runs in simulation (iverilog: X forever). Such
		// outputs are printed as wires driven by `assign`; VerilogPrinter declares them without `reg`.
		val constants = constantAssignments(actor, body.toString)
		if (constants !== null) {
			constantOutputs += constants.keySet
			return '''
			«FOR e : constants.entrySet»
			assign «e.key» = «e.value»;
			«ENDFOR»
			'''
		}

		'''
		always @(«signals.join(' or ')») begin
		  «body»
		end
		'''
	}

	/** Output port signals this printer drove with `assign` (TRAPS T295). */
	public val Set<String> constantOutputs = new LinkedHashSet

	static val CONSTANT_ASSIGNMENT = Pattern.compile("([A-Za-z_][A-Za-z_0-9]*) = ((?:[0-9]+'[bdh][0-9a-fA-F_]+)|[0-9]+);")

	/**
	 * The (signal, value) pairs when every line of the body is `<output port signal> = <literal>;`, each
	 * signal once; null otherwise (anything else -- a condition, a read, a comment, a non-port name).
	 */
	def private constantAssignments(Actor actor, String body) {
		val outputs = new HashSet<String>
		actor.outputs.forEach[port|outputs += namer.getName(port)]
		(actor.inputs + actor.outputs).forEach[port|outputs += port.additionalOutputs.map[name]]
		val result = new LinkedHashMap<String, String>
		for (line : body.split('\n').map[trim].filter[!empty]) {
			val m = CONSTANT_ASSIGNMENT.matcher(line)
			if (!m.matches || !outputs.contains(m.group(1)) || result.containsKey(m.group(1))) {
				return null
			}
			result.put(m.group(1), m.group(2))
		}
		if (result.empty) null else result
	}

}
