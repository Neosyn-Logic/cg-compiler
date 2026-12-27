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
import org.eclipse.emf.ecore.EObject
import org.eclipse.emf.ecore.util.EcoreUtil
import java.util.List
import java.util.ArrayList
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

import com.neosyn.models.dpn.Port
import com.neosyn.models.ir.OpBinary
import com.neosyn.models.ir.OpUnary
import com.neosyn.models.ir.TypeInt
import com.neosyn.models.ir.util.TypeUtil
import com.neosyn.neosynide.internal.generators.ExpressionPrinter
import com.neosyn.neosynide.internal.generators.HdlText
import com.neosyn.neosynide.internal.generators.Namer
import com.neosyn.neosynide.internal.generators.verilog.transformations.VerilogSlice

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

		if ((op == OpBinary.LOGIC_AND || op == OpBinary.LOGIC_OR) && sameVariable(e1, e2)) {
			return doSwitch(e1)
		}
		if (op == OpBinary.BITOR) {
			val merged = mergedFields(expr)
			if (merged !== null) {
				return merged
			}
		}

		// A one-bit value tested against zero is that bit: `data[0]`, not `(data[0 : 0] != 1'h0)`
		// (TRAPS T116, 147 sites) -- the same one-bit unsigned value for every input, X included.
		if (op == OpBinary.NE && e2 instanceof ExprInt && (e2 as ExprInt).value.signum == 0
				&& TypeUtil.getType(e1).int && (TypeUtil.getType(e1) as TypeInt).size == 1) {
			return doSwitch(e1)
		}
		// A one-bit mask tested against zero is that bit: `tickGen[16]`, not `(tickGen & 17'h10000) != 17'h0`,
		// and `!tickGen[16]` for `== 0` (HDL readability; exactness: VerilogSlice.bitTest)
		if ((op == OpBinary.NE || op == OpBinary.EQ) && e2 instanceof ExprInt && (e2 as ExprInt).value.signum == 0) {
			val bit = VerilogSlice.bitTest(e1)
			if (bit !== null) {
				val name = namer.getName(bit.key)
				return if (op == OpBinary.NE) '''«name»[«bit.value»]''' else '''!«name»[«bit.value»]'''
			}
		}
		// A constant shift amount is written as the number it is: `{x, 1'b0}` rather than
		// `{x, {(1'h1){1'b0}}}` (7497 sites), `x >> 1` rather than `x >> 8'h1` (2423) -- a shift
		// amount is self-determined in Verilog, so its width never mattered (TRAPS T116).
		val amount = if (e2 instanceof ExprInt && (e2 as ExprInt).value.signum > 0) (e2 as ExprInt).value else null
		if (op == OpBinary.SHIFT_LEFT) {
			if (amount !== null) '''{«concatItems(doSwitch(e1))», «amount»'b0}''' else '''{«doSwitch(e1)», {(«doSwitch(e2)»){1'b0}}}'''
		} else if (op == OpBinary.SHIFT_RIGHT) {
			// in Verilog, >>> is arithmetic shift, and >> is logical shift
			// this test is because arithmetic is only needed when shifting a signed expression
			// (arithmetic shift of an unsigned number is <=> to logical shift)
			'''(«doSwitch(e1)» «IF type.int && (type as TypeInt).signed»>>>«ELSE»>>«ENDIF» «IF amount !== null»«amount»«ELSE»«doSwitch(e2)»«ENDIF»)'''
		} else if (op == OpBinary.LOGIC_AND || op == OpBinary.LOGIC_OR) {
			val terms = new ArrayList<Expression>
			logicTerms(expr, op, terms)
			if (terms.size == 1) doSwitch(terms.get(0)) else '''(«FOR t : terms SEPARATOR " " + op.text + " "»«doSwitch(t)»«ENDFOR»)'''
		} else if (chains(op)) {
			'''(«chainLeft(e1, op)» «op.text» «doSwitch(e2)»)'''
		} else {
			'''(«doSwitch(e1)» «op.text» «doSwitch(e2)»)'''
		}
	}

	/** `||`, `&&`, `|`, `&`, `^`: Verilog parses `a op b op c` as `(a op b) op c`. */
	def private static boolean chains(OpBinary op) {
		op == OpBinary.LOGIC_OR || op == OpBinary.LOGIC_AND || op == OpBinary.BITOR || op == OpBinary.BITAND
			|| op == OpBinary.BITXOR
	}

	/**
	 * The left operand of an `op` chain, without the parentheses of its own when it is the same `op`
	 * printed the generic way: `(a || b || c)`, not `((a || b) || c)` (HDL readability). The SAME tree
	 * either way, since Verilog groups a chain of one operator from the left. A left operand the
	 * printer writes another way (two equal operands, merged fields) keeps its own text.
	 */
	/**
	 * The terms of a `&&` or `||` chain, flat and each once: `(a && b && c)`, not `(a && (b && c))`, and
	 * `(v && p)`, not `(v && (p && v))` (HDL readability). A different grouping and order of evaluation
	 * with the same value: `&&` and `||` are associative, commutative and idempotent in Verilog's
	 * four-valued logic, give one bit whatever their operands, and a generated expression has no side
	 * effect. A repeat is the same expression tree (EcoreUtil.equals), not merely the same text.
	 */
	def private static void logicTerms(Expression e, OpBinary op, List<Expression> terms) {
		if (e instanceof ExprBinary && (e as ExprBinary).op == op) {
			logicTerms((e as ExprBinary).e1, op, terms)
			logicTerms((e as ExprBinary).e2, op, terms)
		} else if (!terms.exists[EcoreUtil.equals(it, e)]) {
			terms.add(e)
		}
	}

	def private String chainLeft(Expression e, OpBinary op) {
		if (e instanceof ExprBinary) {
			val b = e as ExprBinary
			if (b.op == op && !(op == OpBinary.BITOR && mergedFields(b) !== null)) {
				return '''«chainLeft(b.e1, op)» «op.text» «doSwitch(b.e2)»'''
			}
		}
		return doSwitch(e).toString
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
			val inner = stripSignConv(typeConv.expr)
			// $unsigned of an unsigned, non-negative literal is that literal: `local_exp[$unsigned(5'h10)]`
			// reads `local_exp[5'h10]` (~1500 sites in the IP cores, mostly unrolled array indices).
			if (typeName == "unsigned" && inner instanceof ExprInt) {
				val lit = inner as ExprInt
				val ct = lit.computedType
				if (ct instanceof TypeInt && !(ct as TypeInt).signed && lit.value.signum >= 0) {
					return doSwitch(lit)
				}
			}
			// $unsigned of what is already unsigned in Verilog changes no bit, width or sign in any context:
			// `dm0[li_1]`, not `dm0[$unsigned(li_1)]` (a reg declared without `signed`, a part-select, a concatenation)
			if (typeName == "unsigned" && alreadyUnsigned(inner)) {
				return doSwitch(inner)
			}
			// $unsigned of a sign extension: the concatenation is unsigned already, `$signed` only re-signed it
			if (typeName == "unsigned" && inner instanceof ExprTypeConv && validConv(inner as ExprTypeConv, "sext")) {
				val sx = inner as ExprTypeConv
				return emitTruncOrSext("sext", sx.expr, Integer.parseInt(sx.typeName.substring(sx.typeName.indexOf('.') + 1)), false)
			}
			// the call's own parentheses group its argument: `$unsigned(a + b)`, not `$unsigned((a + b))`
			return '''$«typeName»(«HdlText.bare(doSwitch(inner))»)'''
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
			// an item needs no parentheses of its own: `{25'b0, w[31 : 25] & 7'h7f}` (HdlText.bare drops only a pair
			// around ALL of it)
			return '''{«targetSize - sourceSize»'b0, «concatItems(HdlText.bare(doSwitch(typeConv.expr)))»}'''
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
		// A sign extension that is a whole assignment's right-hand side of a signed register is that register:
		// `ma_3 = tmp;` sign-extends to the width of `ma_3` exactly as `$signed({{9{tmp[7]}}, tmp})` does.
		if (kind == "sext" && wholeAssignedSignedReg(typeConv)) {
			return doSwitch(typeConv.expr)
		}
		val emitted = emitTruncOrSext(kind, typeConv.expr, targetSize, true)
		if (resign) '''$signed(«emitted»)''' else emitted
	}

	/** True when {@code e} is a type conversion of the given kind (zext, trunc, sext) with valid sizes. */
	def private boolean validConv(ExprTypeConv e, String kind) {
		val tn = e.typeName
		val index = tn.indexOf('.')
		if (index < 0 || tn.substring(0, index) != kind) return false
		val target = Integer.parseInt(tn.substring(index + 1))
		val st = e.expr.type
		val source = if (st === null) 0 else st.size
		return target > 0 && source > 0
	}

	/** True when {@code e} prints as an unsigned Verilog expression: a reg without `signed`, a part-select, a zext. */
	def private boolean alreadyUnsigned(Expression e) {
		if (e instanceof ExprVar) {
			val use = e.use
			val v = if (use === null) null else use.variable
			if (v === null || v instanceof Port) return false
			val t = v.type
			return t instanceof TypeInt && !(t as TypeInt).signed && (t as TypeInt).size > 0
		}
		if (e instanceof ExprTypeConv) {
			val ct = e.computedType
			if (!(ct instanceof TypeInt)) return false
			// a truncation of a signed value prints as a part-select too, which Verilog makes unsigned
			// whatever it selects from: `round <= Nr[3 : 0];`, not `$unsigned(Nr[3 : 0])` (126 sites) -- unless
			// the printer re-signs it with $signed (it does not as an operand of $unsigned; asked to be sure)
			if ((ct as TypeInt).signed) {
				return validConv(e, "trunc") && !signednessMatters(e, (ct as TypeInt).size)
			}
			return validConv(e, "trunc") || validConv(e, "zext")
		}
		return false
	}

	/** True when the sext {@code c} is a whole assignment's value and its operand a plain signed register (2+ bits). */
	def private boolean wholeAssignedSignedReg(ExprTypeConv c) {
		val parent = c.eContainer
		if (ScalarWrite.target(parent) === null || ScalarWrite.value(parent) !== c) return false
		val e = c.expr
		if (!(e instanceof ExprVar)) return false
		val use = (e as ExprVar).use
		val v = if (use === null) null else use.variable
		if (v === null || v instanceof Port) return false
		val t = v.type
		return t instanceof TypeInt && (t as TypeInt).signed && (t as TypeInt).size >= 2 && validConv(c, "sext")
				&& Integer.parseInt(c.typeName.substring(c.typeName.indexOf('.') + 1)) > (t as TypeInt).size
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
	def private CharSequence emitTruncOrSext(String kind, Expression operand, int targetSize, boolean signedWrap) {
		if (operand instanceof ExprTernary) {
			// A sign extension of a ternary whose branches all have the ternary's width: ONE extension
			// around the ternary, its sign bit chosen per branch (a bit-select never applies to a
			// parenthesized expression). Extending each branch instead hid the extension behind a mux,
			// and Yosys then kept a full-width multiplier: (int<32>)(x * y) on two int<16> took 4
			// MULT18X18D on ECP5 instead of 1 (TRAPS T210). Other shapes keep the per-branch form.
			if (kind == "sext" && sameWidthLeaves(operand, operand.type.size)) {
				val srcSize = operand.type.size
				return '''«IF signedWrap»$signed(«ENDIF»{{«targetSize - srcSize»{«signBit(operand)»}}, «doSwitch(operand)»}«IF signedWrap»)«ENDIF»'''
			}
			return '''(«doSwitch(operand.cond)» ? «emitTruncOrSext(kind, operand.e1, targetSize, signedWrap)» : «emitTruncOrSext(kind, operand.e2, targetSize, signedWrap)»)'''
		}
		if (kind == "trunc") {
			// a part-select of a variable: `size[15 : 8]` for trunc(8, size >> 8), `count[2 : 0]` for
			// trunc(3, $unsigned(count)) -- ResizeExtractor (f) or ShiftSliceFolder left it unhoisted, see
			// VerilogSlice; a port is fine here (the IR is final)
			val sliced = VerilogSlice.variable(operand, targetSize, true)
			if (sliced !== null) {
				val lo = VerilogSlice.low(operand)
				val name = namer.getName(sliced)
				return if (targetSize == 1) '''«name»[«lo»]''' else '''«name»[«lo + targetSize - 1» : «lo»]'''
			}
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
			'''«IF signedWrap»$signed(«ENDIF»{{«targetSize - srcSize»{«e»[«srcSize - 1»]}}, «e»}«IF signedWrap»)«ENDIF»'''
		}
	}

	/** True for `x != 0` / `x == 0` that caseExprBinary prints as a bit (`x`, `!x[3]`): the negation reads best on that. */
	def private boolean keepsBitTest(ExprBinary cmp) {
		if ((cmp.op != OpBinary.NE && cmp.op != OpBinary.EQ) || !(cmp.e2 instanceof ExprInt)
				|| (cmp.e2 as ExprInt).value.signum != 0) return false
		val t = TypeUtil.getType(cmp.e1)
		return (cmp.op == OpBinary.NE && t.int && (t as TypeInt).size == 1) || VerilogSlice.bitTest(cmp.e1) !== null
	}

	def private static boolean isEquality(OpBinary op) {
		op == OpBinary.EQ || op == OpBinary.NE
	}

	/**
	 * A name or a literal, under any sign or width conversion. A negated equality is flipped to `!=` / `==` only
	 * between such operands: Vivado maps `a != (b - 1)` worse than `!(a == (b - 1))`, the same logic
	 * (TRAPS T348: UDP NetTop 132.9 -> 96.6 MHz from one IP_Recv guard; ordered comparisons are not affected).
	 */
	def private static boolean isPlain(Expression e) {
		switch (e) {
			ExprTypeConv: isPlain(e.expr)
			ExprVar, ExprInt: true
			default: false
		}
	}

	/** The comparison that is true exactly when {@code op} is false (two integers of one signedness), or null. */
	def private OpBinary negatedComparison(OpBinary op) {
		switch (op) {
		case OpBinary.EQ: OpBinary.NE
		case OpBinary.NE: OpBinary.EQ
		case OpBinary.LT: OpBinary.GE
		case OpBinary.GE: OpBinary.LT
		case OpBinary.GT: OpBinary.LE
		case OpBinary.LE: OpBinary.GT
		default: null
		}
	}

	override caseExprUnary(ExprUnary expr) {
		// A negated comparison of two integers is the opposite comparison: `i == 4'h8`, not `!(i != 4'h8)`
		// (HDL readability; a total order, so exact, signed or unsigned alike -- required: one signedness)
		val negated = expr.expr
		if (expr.op == OpUnary.LOGIC_NOT && negated instanceof ExprBinary) {
			val cmp = negated as ExprBinary
			val flipped = negatedComparison(cmp.op)
			val t1 = TypeUtil.getType(cmp.e1)
			val t2 = TypeUtil.getType(cmp.e2)
			if (flipped !== null && t1 instanceof TypeInt && t2 instanceof TypeInt
					&& (t1 as TypeInt).signed == (t2 as TypeInt).signed && !keepsBitTest(cmp)
					&& (!isEquality(cmp.op) || (isPlain(cmp.e1) && isPlain(cmp.e2)))) {
				return '''(«doSwitch(cmp.e1)» «flipped.text» «doSwitch(cmp.e2)»)'''
			}
		}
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


	/**
	 * `v && v` / `v || v` of one plain variable is `v` (the same value for every input, X included). A
	 * guard that reads one port twice (peek + read, a monitor's own test) printed `rx_valid && rx_valid`.
	 */
	def private static boolean sameVariable(Expression a, Expression b) {
		a instanceof ExprVar && b instanceof ExprVar
			&& (a as ExprVar).use.variable !== null
			&& (a as ExprVar).use.variable === (b as ExprVar).use.variable
	}

	/**
	 * The items of a concatenation printed inside another one: `{{1'b0, n}, 1'b0}` reads
	 * `{1'b0, n, 1'b0}` (a concatenation of concatenations is the same bits in the same order). Only
	 * a whole `{a, b}`: a replication `{3{x}}`, or text whose first brace closes before its end, is
	 * kept as it is.
	 */
	/**
	 * Fields put side by side with `|` are one concatenation, as a person writes them:
	 * `{q3b, q2b, q1b, q0b}`, not `(({q3b, 24'b0} | {8'b0, q2b, 16'b0}) | {16'b0, q1b, 8'b0}) | {24'b0, q0b}`.
	 * Exact when every operand of the `|` tree is a concatenation of zeros around ONE field, all of
	 * one printed width (so the `|` has that width too), and the fields do not overlap: each bit
	 * then comes from one field or is 0, and both are unsigned.
	 * A field must be a variable or a part-select, so its width is known, not inferred; null otherwise.
	 */
	def private CharSequence mergedFields(ExprBinary expr) {
		val leaves = new ArrayList<Expression>
		flattenOr(expr, leaves)
		// each operand: [field, msb from the operand's own top, field width, operand width]
		var width = -1
		val parsed = new ArrayList<Object[]>
		// a plain variable OR-ed in is zero-extended (the concatenations make the expression unsigned): the low field
		val bare = new ArrayList<Pair<String, Integer>>
		for (leaf : leaves) {
			val text = doSwitch(leaf).toString
			val inner = concatItems(text).toString
			if (inner == text) {
				val w = itemWidth(text, leaf)
				if (w <= 0) {
					return null
				}
				bare += text -> w
			} else {
				var total = 0
				var String field = null
				var fieldTop = -1
				var fieldWidth = -1
				for (item : topLevelItems(inner)) {
					val zero = java.util.regex.Pattern.compile("(\\d+)'b0").matcher(item)
					if (zero.matches) {
						total += Integer.parseInt(zero.group(1))
					} else {
						if (field !== null) {
							return null
						}
						val w = itemWidth(item, leaf)
						if (w <= 0) {
							return null
						}
						field = item
						fieldTop = total
						fieldWidth = w
						total += w
					}
				}
				if (field === null || (width >= 0 && total != width)) {
					return null
				}
				width = total
				parsed += #[field, fieldTop, fieldWidth] as Object[]
			}
		}
		if (parsed.empty) {
			return null
		}
		// msb position -> [item, width]; side by side, no overlap; the gaps are zeros
		val fields = new java.util.TreeMap<Integer, Pair<String, Integer>>(java.util.Collections.reverseOrder)
		for (p : parsed) {
			val msb = width - 1 - (p.get(1) as Integer)
			if (fields.containsKey(msb)) {
				return null
			}
			fields.put(msb, (p.get(0) as String) -> (p.get(2) as Integer))
		}
		for (b : bare) {
			if (b.value > width || fields.containsKey(b.value - 1)) {
				return null
			}
			fields.put(b.value - 1, b)
		}
		val out = new ArrayList<String>
		var next = width - 1
		for (e : fields.entrySet) {
			val msb = e.key
			if (msb > next) {
				return null
			}
			if (msb < next) {
				out += (next - msb) + "'b0"
			}
			out += e.value.key
			next = msb - e.value.value
		}
		if (next >= 0) {
			out += (next + 1) + "'b0"
		}
		'''{«out.join(', ')»}'''
	}

	def private static void flattenOr(Expression e, List<Expression> into) {
		if (e instanceof ExprBinary && (e as ExprBinary).op == OpBinary.BITOR) {
			flattenOr((e as ExprBinary).e1, into)
			flattenOr((e as ExprBinary).e2, into)
		} else {
			into += e
		}
	}

	/** The items of a concatenation's inside, split at its top-level commas. */
	def private static List<String> topLevelItems(String s) {
		val items = new ArrayList<String>
		var depth = 0
		var start = 0
		for (i : 0 ..< s.length) {
			val c = s.charAt(i) as int
			if (c == 123 || c == 40 || c == 91) depth++
			else if (c == 125 || c == 41 || c == 93) depth--
			else if (c == 44 && depth == 0) {
				items += s.substring(start, i).trim
				start = i + 1
			}
		}
		items += s.substring(start).trim
		items
	}

	/** The width of a field: a part-select `x[h : l]`, or a variable read in the leaf by that name; else -1. */
	def private int itemWidth(String item, Expression leaf) {
		val slice = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z_0-9]*\\[(\\d+) : (\\d+)\\]").matcher(item)
		if (slice.matches) {
			return Integer.parseInt(slice.group(1)) - Integer.parseInt(slice.group(2)) + 1
		}
		val all = new ArrayList<EObject>
		all += leaf
		leaf.eAllContents.forEach[all += it]
		for (o : all) {
			if (o instanceof ExprVar) {
				val v = (o as ExprVar).use.variable
				if (v.type instanceof TypeInt && !v.type.array && doSwitch(o as ExprVar).toString == item) {
					return (v.type as TypeInt).size
				}
			}
		}
		return -1
	}

	def private static CharSequence concatItems(CharSequence printed) {
		val s = printed.toString
		if (s.length < 2 || s.charAt(0) as int != 123 || s.charAt(s.length - 1) as int != 125) return printed
		var depth = 0
		for (i : 0 ..< s.length) {
			val c = s.charAt(i) as int
			if (c == 123) depth++
			else if (c == 125) {
				depth--
				if (depth == 0 && i != s.length - 1) return printed
			}
		}
		// a replication: `{N{x}}` or `{(e){x}}` -- its first item is a count followed by `{`
		if (s.substring(1).matches("(?s)\\s*(\\d+|\\([^{}]*\\))\\s*\\{.*")) return printed
		s.substring(1, s.length - 1)
	}
}