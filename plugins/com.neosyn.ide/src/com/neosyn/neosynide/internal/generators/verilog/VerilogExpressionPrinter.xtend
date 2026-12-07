/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog

import com.neosyn.models.ir.ExprBinary
import com.neosyn.models.ir.ExprBool
import com.neosyn.models.ir.ExprInt
import com.neosyn.models.ir.ExprList
import com.neosyn.models.ir.ExprResize
import com.neosyn.models.ir.ExprString
import com.neosyn.models.ir.ExprTernary
import com.neosyn.models.ir.ExprTypeConv
import com.neosyn.models.ir.ExprUnary
import com.neosyn.models.ir.ExprVar
import com.neosyn.models.ir.Expression
import com.neosyn.models.ir.OpBinary
import com.neosyn.models.ir.OpUnary
import com.neosyn.models.ir.TypeInt
import com.neosyn.models.ir.util.TypeUtil
import com.neosyn.neosynide.internal.generators.ExpressionPrinter
import com.neosyn.neosynide.internal.generators.Namer

import static extension com.neosyn.models.ir.util.TypeUtil.getSize
import static extension com.neosyn.models.ir.util.TypeUtil.getType

/**
 * This class defines the expression printer for the Verilog code generator.
 * 


 */
class VerilogExpressionPrinter extends ExpressionPrinter {

	val protected Namer namer

	new(Namer namer) {
		this.namer = namer
	}

	override caseExprBinary(ExprBinary expr) {
		val e1 = expr.e1
		val e2 = expr.e2
		val op = expr.op
		val type = TypeUtil.getType(expr)

		// A one-bit value tested against zero is that bit: `data[0]`, not `(data[0 : 0] != 1'h0)`
		// (TRAPS T116, 147 sites) -- the same one-bit unsigned value for every input, X included.
		if (op == OpBinary.NE && e2 instanceof ExprInt && (e2 as ExprInt).value.signum == 0
				&& TypeUtil.getType(e1).int && (TypeUtil.getType(e1) as TypeInt).size == 1) {
			return doSwitch(e1)
		}
		// A constant shift amount is written as the number it is: `{x, 1'b0}` rather than
		// `{x, {(1'h1){1'b0}}}` (7497 sites), `x >> 1` rather than `x >> 8'h1` (2423) -- a shift
		// amount is self-determined in Verilog, so its width never mattered (TRAPS T116).
		val amount = if (e2 instanceof ExprInt && (e2 as ExprInt).value.signum > 0) (e2 as ExprInt).value else null
		if (op == OpBinary.SHIFT_LEFT) {
			if (amount !== null) '''{«doSwitch(e1)», «amount»'b0}''' else '''{«doSwitch(e1)», {(«doSwitch(e2)»){1'b0}}}'''
		} else if (op == OpBinary.SHIFT_RIGHT) {
			// in Verilog, >>> is arithmetic shift, and >> is logical shift
			// this test is because arithmetic is only needed when shifting a signed expression
			// (arithmetic shift of an unsigned number is <=> to logical shift)
			'''(«doSwitch(e1)» «IF type.int && (type as TypeInt).signed»>>>«ELSE»>>«ENDIF» «IF amount !== null»«amount»«ELSE»«doSwitch(e2)»«ENDIF»)'''
		} else {
			'''(«doSwitch(e1)» «op.text» «doSwitch(e2)»)'''
		}
	}

	override caseExprBool(ExprBool expr) {
		if (expr.isValue()) "1'b1" else "1'b0"
	}

	override caseExprInt(ExprInt expr) {
		'''«expr.computedType.size»'«IF expr.computedType.signed»s«ENDIF»h«expr.value.toString(16)»'''
	}

	override caseExprList(ExprList expr)
		'''«FOR value : expr.value SEPARATOR ", "»«doSwitch(value, Integer.MAX_VALUE, 0)»«ENDFOR»'''

	override caseExprResize(ExprResize cast) {
		throw new UnsupportedOperationException
	}

	override caseExprString(ExprString expr) {
		// do not quote the value, since this is only used in $display
		// Escape special characters (newlines, tabs, etc.) for Verilog string literals
		expr.value
			.replace("\\", "\\\\")  // escape backslashes first
			.replace("\n", "\\n")   // escape newlines
			.replace("\r", "\\r")   // escape carriage returns
			.replace("\t", "\\t")   // escape tabs
			.replace("\"", "\\\"")  // escape quotes
	}

	override caseExprTernary(ExprTernary expr) {
		'''(«doSwitch(expr.cond)» ? «doSwitch(expr.e1)» : «doSwitch(expr.e2)»)'''
	}

	override caseExprTypeConv(ExprTypeConv typeConv) {
		val typeName = typeConv.typeName
		if (typeName == "signed" || typeName == "unsigned") {
			// Collapse directly-nested sign reinterpretations: only the
			// outermost $signed/$unsigned determines signedness in the
			// enclosing context, so $unsigned($unsigned(x)) and
			// $unsigned($signed(x)) are both just $unsigned(x). Removes the
			// redundant double-wrap the cast pipeline produces (e.g. a u8
			// cast feeding a u8 port).
			return '''$«typeName»(«doSwitch(stripSignConv(typeConv.expr))»)'''
		}

		val index = typeName.indexOf('.')
		val targetSize = Integer.parseInt(typeName.substring(index + 1))
		val sourceSize = typeConv.expr.type.size
		val kind = typeName.substring(0, index)

		// Guard against invalid sizes (can happen with unresolved built-in entity port types)
		if (targetSize <= 0 || sourceSize <= 0) {
			// Skip conversion if sizes are invalid
			return doSwitch(typeConv.expr)
		}

		// zext concatenates a zero prefix — never bit-selects its operand — so it
		// is valid for any expression.
		if (kind == "zext") {
			return '''{«targetSize - sourceSize»'b0, «doSwitch(typeConv.expr)»}'''
		}
		// trunc/sext BIT-SELECT their operand, but Verilog cannot bit-select a
		// parenthesized expression. When AddBufferedInputs substitutes a stream
		// input port with a `valid ? internal : port` ternary, an inline
		// sext/trunc of that port would emit invalid `(ternary)[MSB]`. Distribute
		// the conversion into the ternary's arms — which ARE simple selectable
		// operands — so sext(c ? a : b) becomes (c ? sext(a) : sext(b)):
		// value-identical, valid on every arm. A simple (non-ternary) operand
		// takes the byte-identical direct form, so gated designs are unaffected.
		// A part-select is ALWAYS UNSIGNED in Verilog, so a trunc of a signed value used as an OPERAND must be
		// re-signed: `b[4 : 0] < 5'sh0` was never true and `v[7 : 0] >= 8'shf6` compared with 246 (TRAPS T209).
		// Only where signedness changes the result: an ordering compare, `>>`, `*`, `/`, `%`, or an operand of
		// another width (Verilog extends both to the wider one). An assignment's whole value, an operand of
		// $signed/$unsigned, and a same-width `==` or `+` give the same bits either way, so stay unwrapped
		// (readable HDL, T45; measured 11-03: 119 such sites in the census, none needing it).
		val ct = typeConv.computedType
		val resign = kind == "trunc" && targetSize > 1 && ct instanceof TypeInt && (ct as TypeInt).signed
				&& signednessMatters(typeConv, targetSize)
		val emitted = emitTruncOrSext(kind, typeConv.expr, targetSize)
		if (resign) '''$signed(«emitted»)''' else emitted
	}

	/** True when the operand's signedness can change the value of the binary expression that contains it. */
	def private boolean signednessMatters(ExprTypeConv operand, int width) {
		val parent = operand.eContainer
		if (!(parent instanceof ExprBinary)) return false
		val bin = parent as ExprBinary
		switch (bin.op) {
		case OpBinary.LT, case OpBinary.LE, case OpBinary.GT, case OpBinary.GE,
		case OpBinary.SHIFT_RIGHT, case OpBinary.TIMES, case OpBinary.DIV, case OpBinary.DIV_INT,
		case OpBinary.MOD: return true
		default: {
			val other = if (bin.e1 === operand) bin.e2 else bin.e1
			val t = other.computedType ?: other.type  // a literal prints at its computed width
			if (t === null || t.size != width) return true
			// T313: a same-width `+` gives the same bits either way, but Verilog makes the WHOLE context-determined
			// expression unsigned when one operand is unsigned -- down into a `>>>` (or `*`, `/`, `%`) elsewhere in
			// it, which then shifts logically: `x[23 : 0] + ($signed(d[23 : 0]) >>> 6)` gave 262302 for 158.
			return contextHasSignSensitive(operand)
		}
		}
	}

	/** Ops whose result depends on the signedness of the expression they are evaluated in (IEEE 1364 5.5). */
	def private boolean signSensitive(OpBinary op) {
		op == OpBinary.SHIFT_RIGHT || op == OpBinary.TIMES || op == OpBinary.DIV || op == OpBinary.DIV_INT
				|| op == OpBinary.MOD
	}

	/** Ops whose operands share the signedness context of the expression around them. */
	def private boolean contextArith(OpBinary op) {
		op == OpBinary.PLUS || op == OpBinary.MINUS || op == OpBinary.TIMES || op == OpBinary.DIV
				|| op == OpBinary.DIV_INT || op == OpBinary.MOD || op == OpBinary.BITAND || op == OpBinary.BITOR
				|| op == OpBinary.BITXOR
	}

	def private boolean isCompare(OpBinary op) {
		op == OpBinary.EQ || op == OpBinary.NE || op == OpBinary.LT || op == OpBinary.LE || op == OpBinary.GT
				|| op == OpBinary.GE
	}

	/**
	 * T313: true when the context-determined expression that contains {@code e} (climbing through arithmetic and
	 * bitwise operators, the left operand of a shift and ternary arms, up to and including a comparison, whose two
	 * sides share one context) holds a sign-sensitive operator. An unsigned operand anywhere in it would make that
	 * operator unsigned.
	 */
	def private boolean contextHasSignSensitive(Expression e) {
		var Expression cur = e
		var boolean done = false
		while (!done) {
			val p = cur.eContainer
			if (p instanceof ExprBinary) {
				val b = p as ExprBinary
				if (contextArith(b.op) || ((b.op == OpBinary.SHIFT_LEFT || b.op == OpBinary.SHIFT_RIGHT) && b.e1 === cur)) {
					cur = b
				} else if (isCompare(b.op)) {
					cur = b
					done = true
				} else {
					done = true
				}
			} else if (p instanceof ExprTernary && ((p as ExprTernary).e1 === cur || (p as ExprTernary).e2 === cur)) {
				cur = p as ExprTernary
			} else if (p instanceof ExprUnary && (p as ExprUnary).op == OpUnary.MINUS) {
				cur = p as ExprUnary
			} else {
				done = true
			}
		}
		return holdsSignSensitive(cur, true)
	}

	/** Walks the context-determined operands of {@code x}; a comparison is entered only as the context's root. */
	def private boolean holdsSignSensitive(Expression x, boolean root) {
		if (x instanceof ExprBinary) {
			val b = x as ExprBinary
			if (signSensitive(b.op)) return true
			if (contextArith(b.op) || (root && isCompare(b.op)))
				return holdsSignSensitive(b.e1, false) || holdsSignSensitive(b.e2, false)
			if (b.op == OpBinary.SHIFT_LEFT) return holdsSignSensitive(b.e1, false)
			return false
		}
		if (x instanceof ExprTernary) {
			val t = x as ExprTernary
			return holdsSignSensitive(t.e1, false) || holdsSignSensitive(t.e2, false)
		}
		if (x instanceof ExprUnary && (x as ExprUnary).op == OpUnary.MINUS) {
			return holdsSignSensitive((x as ExprUnary).expr, false)
		}
		return false
	}

	/** True when every non-ternary leaf of {@code x} (through nested ternaries) is {@code size} bits wide. */
	def private boolean sameWidthLeaves(Expression x, int size) {
		if (size <= 0 || x.type === null) return false
		if (x instanceof ExprTernary) {
			return sameWidthLeaves(x.e1, size) && sameWidthLeaves(x.e2, size)
		}
		return x.type.size == size
	}

	/** The sign bit of {@code x}: {@code v[msb]}, through a ternary as {@code (c ? a[msb] : b[msb])}. */
	def private CharSequence signBit(Expression x) {
		if (x instanceof ExprTernary) {
			return '''(«doSwitch(x.cond)» ? «signBit(x.e1)» : «signBit(x.e2)»)'''
		}
		'''«doSwitch(x)»[«x.type.size - 1»]'''
	}

	/**
	 * Emits a {@code trunc}/{@code sext} type conversion, distributing over a
	 * ternary operand so a bit-select is never applied to a parenthesized
	 * expression (invalid Verilog). Recurses for nested ternaries; a simple
	 * operand takes the direct bit-select form (byte-identical to the old path).
	 */
	def private CharSequence emitTruncOrSext(String kind, Expression operand, int targetSize) {
		if (operand instanceof ExprTernary) {
			// A sign extension of a ternary whose branches all have the ternary's width: ONE extension
			// around the ternary, its sign bit chosen per branch (a bit-select never applies to a
			// parenthesized expression). Extending each branch instead hid the extension behind a mux,
			// and Yosys then kept a full-width multiplier: (int<32>)(x * y) on two int<16> took 4
			// MULT18X18D on ECP5 instead of 1 (TRAPS T210). Other shapes keep the per-branch form.
			if (kind == "sext" && sameWidthLeaves(operand, operand.type.size)) {
				val srcSize = operand.type.size
				return '''$signed({{«targetSize - srcSize»{«signBit(operand)»}}, «doSwitch(operand)»})'''
			}
			return '''(«doSwitch(operand.cond)» ? «emitTruncOrSext(kind, operand.e1, targetSize)» : «emitTruncOrSext(kind, operand.e2, targetSize)»)'''
		}
		val e = doSwitch(operand)
		val srcSize = operand.type.size
		if (kind == "trunc") {
			// one bit is `x[0]`, not the one-bit range `x[0 : 0]` (TRAPS T116, 962 sites)
			if (targetSize == 1) '''«e»[0]''' else '''«e»[«targetSize - 1» : 0]'''
		} else {
			// A Verilog CONCATENATION IS ALWAYS UNSIGNED (IEEE 1364 / 1800), even when
			// every operand is signed. Emitting a bare `{{k{x[msb]}}, x}` therefore
			// produced a sign-extended BIT PATTERN inside an UNSIGNED expression, and
			// Verilog's rule that one unsigned operand makes the whole expression
			// unsigned then silently degraded the enclosing operators: `*` became an
			// unsigned multiply and `>>>` an ordinary logical shift. That miscompiled
			// every signed value whose high bit was set — e.g. the reciprocal-multiply
			// lowering of `x / 7` returned 930884682 instead of -142857142 for
			// x = -1000000000, in the HARDWARE, while the bytecode simulator was right.
			// $signed() restores the declared signedness without changing a single bit,
			// so the multiply stays full-width and `>>>` stays arithmetic.
			'''$signed({{«targetSize - srcSize»{«e»[«srcSize - 1»]}}, «e»})'''
		}
	}

	override caseExprUnary(ExprUnary expr) {
		val subExpr = doSwitch(expr.expr)
		// A binary or ternary operand already prints its own parentheses (or braces), and a name or
		// a boolean needs none: `!(i < 4'h8)`, `!busy`, not `! ((i < 4'h8))` (TRAPS T116, 4202 sites).
		val sub = expr.expr
		val operand = if (sub instanceof ExprBinary || sub instanceof ExprTernary || sub instanceof ExprVar
				|| sub instanceof ExprBool) subExpr else '''(«subExpr»)'''

		switch (expr.op) {
		case OpUnary.BITNOT: '''~«operand»'''
		case OpUnary.LOGIC_NOT: '''!«operand»'''
		default: throw new UnsupportedOperationException
		}
	}

	override caseExprVar(ExprVar expr) {
		namer.getName(expr.use.variable)
	}

	/**
	 * Peel directly-nested $signed/$unsigned conversions, returning the first
	 * inner expression that is not itself a sign reinterpretation. The
	 * outermost cast (handled by the caller) determines the final signedness.
	 */
	def private Expression stripSignConv(Expression e) {
		if (e instanceof ExprTypeConv) {
			val tn = e.typeName
			if (tn == "signed" || tn == "unsigned") {
				return stripSignConv(e.expr)
			}
		}
		return e
	}

}