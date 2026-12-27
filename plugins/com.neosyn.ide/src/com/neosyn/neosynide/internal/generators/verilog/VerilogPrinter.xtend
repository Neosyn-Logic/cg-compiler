/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog

import com.neosyn.neosynide.internal.generators.GeneratedHeader
import com.google.gson.JsonArray
import com.neosyn.core.IPathResolver
import com.neosyn.models.dpn.Actor
import com.neosyn.models.dpn.DPN
import com.neosyn.models.dpn.Direction
import com.neosyn.models.dpn.Entity
import com.neosyn.models.dpn.Port
import com.neosyn.models.dpn.Unit
import com.neosyn.models.dpn.util.DpnSwitch
import com.neosyn.neosynide.internal.generators.BuiltinEntityHelper
import com.neosyn.neosynide.internal.generators.Namer
import com.neosyn.neosynide.internal.generators.verilog.actor.ActorPrinter
import com.neosyn.neosynide.internal.generators.verilog.dpn.DpnPrinter
import com.neosyn.models.ir.Type
import com.neosyn.models.ir.TypeInt
import java.util.ArrayList
import java.util.List
import java.util.Set

import static com.neosyn.core.IProperties.PROP_CLOCKS
import static com.neosyn.core.IProperties.PROP_COPYRIGHT
import static com.neosyn.core.IProperties.PROP_IMPORTS
import static com.neosyn.core.IProperties.PROP_JAVADOC
import static com.neosyn.core.IProperties.PROP_RESETS

import static extension com.neosyn.models.ir.util.IrUtil.getSimpleName

/**
 * This class defines the Verilog printer for actors, units, networks.
 * 


 */
class VerilogPrinter extends DpnSwitch<CharSequence> {

	def private static printImports(Entity entity) {
		var imports = entity.properties.getAsJsonArray(PROP_IMPORTS)
		'''
		«FOR path : imports»
			`include "«path.asString.simpleName».v"
		«ENDFOR»
		'''
	}

	val VerilogIrPrinter irPrinter

	val Namer namer
	
	val IPathResolver pathResolver

	new(Namer namer, IPathResolver pathResolver) {
		this.namer = namer
		irPrinter = new VerilogIrPrinter(namer, pathResolver)
		this.pathResolver = pathResolver
	}

	/** Output port signals of the actor being printed that are `assign` wires, not regs (TRAPS T295). */
	var Set<String> wireOutputs = emptySet

	def private outputDir(Port port, String signal) {
		val needReg = port.eContainer instanceof Actor && !wireOutputs.contains(signal)
		'''output«IF needReg» reg«ENDIF»'''
	}

	def private void addPorts(List<CharSequence> signals, Port port, Entity entity) {
		val name = namer.getName(port)
		val signalDir = if (port.direction == Direction.INPUT) 'input' else outputDir(port, name)

		// Try to get resolved port type from cache (for inline tasks connecting to built-in entities)
		val portType = getResolvedPortType(entity, port)
		signals.add('''«signalDir» «irPrinter.typed(irPrinter.doSwitch(portType), name)»''')

		for (signal : port.additionalInputs) {
			signals.add('''input «signal.name»''')
		}

		for (signal : port.additionalOutputs) {
			signals.add('''«outputDir(port, signal.name)» «signal.name»''')
		}
	}

	/**
	 * Gets the resolved port type, checking the cache for types resolved during DPN processing.
	 */
	def private Type getResolvedPortType(Entity entity, Port port) {
		// Try to get from cache first
		val cachedType = BuiltinEntityHelper.getCachedPortType(entity.name, port.name)
		if (cachedType !== null) {
			// Check if cached type is valid
			if (cachedType instanceof TypeInt) {
				if ((cachedType as TypeInt).size > 0) {
					return cachedType
				}
			} else {
				return cachedType
			}
		}
		// Fall back to port's declared type
		return port.type
	}

	override caseActor(Actor actor) {
		// The body first: it says which outputs are `assign` wires (TRAPS T295).
		val actorPrinter = new ActorPrinter(namer, pathResolver)
		val body = actorPrinter.printActor(actor)
		wireOutputs = actorPrinter.constantOutputs
		val declaration = printModuleDeclaration(actor)
		wireOutputs = emptySet
		'''
		«declaration»

		  «body»

		endmodule //«actor.simpleName»
		'''
	}

	override caseDPN(DPN dpn) {
		'''
		«printModuleDeclaration(dpn)»

		  «new DpnPrinter(namer, pathResolver).printDPN(dpn)»

		endmodule //«dpn.simpleName»
		'''
	}

	override caseUnit(Unit unit) {
		'''
		«printHeader(unit)»

		«printImports(unit)»

		// Include fragment: constants only, no module. It is legal only `include`d inside a module;
		// a tool that reads it alone (yosys: "unexpected TOK_REG") must skip this file.
		// Constants
		«FOR constant : unit.variables»
		«irPrinter.printStateVar(unit, constant)»
		«ENDFOR»

		«IF !unit.procedures.empty»
		// Functions
		«FOR proc : unit.procedures»
		«irPrinter.printFunction(proc)»
		«ENDFOR»
		«ENDIF»

		'''
	}
	
	def private printComment(JsonArray lines) {
		'''
		«FOR line : lines»
		*«IF !line.asString.empty» «safeInBlockComment(line.asString)»«ENDIF»
		«ENDFOR»
		'''
	}

	/**
	 * TRAPS T262: these lines are the source's own `//` comments, printed inside a Verilog block
	 * comment. A `*` `/` in them ended the block early and `/` `*` nested one: iverilog refused the file.
	 */
	def static String safeInBlockComment(String text) {
		text.replace("*/", "* /").replace("/*", "/ *")
	}

	/**
	 * The file header: what was generated from what, then the source's OWN copyright and doc
	 * comment. Author and copyright come from the .cg source and are left out when it has none --
	 * never the OS login or the current year (see GeneratedHeader).
	 */
	def private printHeader(Entity entity) {
		val copyright = entity.properties.getAsJsonArray(PROP_COPYRIGHT)
		val javadoc = entity.properties.getAsJsonArray(PROP_JAVADOC)
		val author = GeneratedHeader.author(entity)
		val source = GeneratedHeader.sourceFile(entity)
		// the optional lines of the header (a line of its own in the template would lose its leading space)
		val namedLines = newArrayList(
			if (source === null) null else " * Source     : " + source,
			if (author === null) null else " * Author     : " + author
		).filterNull.join("\n")
		'''
		/**
		 * Title      : Generated from «entity.name» by Neosyn IDE
		 * File       : «entity.name».v
		«namedLines»
		 * Standard   : Verilog-2001
		 */
		«IF copyright !== null»

		/*
		 «copyright.printComment»
		 */
		«ENDIF»
		«IF javadoc !== null»

		/**
		 «javadoc.printComment»
		 */
		«ENDIF»
		'''
	}

	def private printModuleDeclaration(Entity entity) {
		val signals = new ArrayList<CharSequence>

		// clocks
		val clocks = entity.properties.getAsJsonArray(PROP_CLOCKS)
		signals += clocks.map[clock|'input ' + clock.asString]

		// resets
		val resets = entity.properties.getAsJsonArray(PROP_RESETS)
		signals += resets.map[reset|'input ' + reset.asJsonObject.getAsJsonPrimitive('name').asString]

		// add ports
		(entity.inputs + entity.outputs).forEach[p|addPorts(signals, p, entity)]

		// One port per line (decision S187): a 15-port task no longer declares its
		// whole interface on one line of several hundred characters.
		'''
		«printHeader(entity)»
		«IF signals.empty»
		module «entity.simpleName»();
		«ELSE»
		module «entity.simpleName»(
		  «FOR i : 0 ..< signals.size»
		  «signals.get(i)»«IF i < signals.size - 1»,«ENDIF»
		  «ENDFOR»
		);
		«ENDIF»

		  «printImports(entity)»
		'''
	}

}
