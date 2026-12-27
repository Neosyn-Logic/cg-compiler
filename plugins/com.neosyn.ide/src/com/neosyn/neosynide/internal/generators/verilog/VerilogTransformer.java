/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog;

import com.google.common.collect.ImmutableList;
import com.neosyn.core.transformations.AbstractTransformer;
import com.neosyn.core.transformations.BodyTransformation;
import com.neosyn.core.transformations.ExpressionTransformation;
import com.neosyn.core.transformations.ProcedureTransformation;
import com.neosyn.core.transformations.Transformation;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.transform.PhiRemoval;
import com.neosyn.models.ir.transform.SSATransformation;
import com.neosyn.models.ir.transform.SSAVariableRenamer;
import com.neosyn.models.ir.transform.StoreOnceTransformation;
import com.neosyn.models.util.Void;
import com.neosyn.neosynide.internal.generators.verilog.transformations.EarlyReturnEliminator;
import com.neosyn.neosynide.internal.generators.verilog.transformations.LoopIndexMaker;
import com.neosyn.neosynide.internal.generators.verilog.transformations.LoopReturnEliminator;
import com.neosyn.neosynide.internal.generators.verilog.transformations.ResizeExtractor;
import com.neosyn.neosynide.internal.generators.verilog.transformations.IfToTernary;
import com.neosyn.neosynide.internal.generators.verilog.transformations.ExactWidthInliner;
import com.neosyn.neosynide.internal.generators.verilog.transformations.DefaultHoister;
import com.neosyn.neosynide.internal.generators.verilog.transformations.IdentityOpFolder;
import com.neosyn.neosynide.internal.generators.verilog.transformations.MaskSliceNarrower;
import com.neosyn.neosynide.internal.generators.verilog.transformations.LoadIntoTarget;
import com.neosyn.neosynide.internal.generators.verilog.transformations.ShiftSliceFolder;
import com.neosyn.neosynide.internal.generators.verilog.transformations.TruncationNarrower;
import com.neosyn.neosynide.internal.generators.verilog.transformations.VerilogTypeSystemAdapter;
import com.neosyn.neosynide.transformations.ArrayWritePort;
import com.neosyn.neosynide.transformations.CodeCleaner;
import com.neosyn.neosynide.transformations.CopyCoalescer;
import com.neosyn.neosynide.transformations.StoreAtLastWriter;
import com.neosyn.neosynide.transformations.AddReadyAssignments;
import com.neosyn.neosynide.transformations.AddBufferedInputs;
import com.neosyn.neosynide.transformations.DeadActionRemover;
import com.neosyn.neosynide.transformations.GuardFactFolder;
import com.neosyn.neosynide.transformations.GuardedStreamReady;
import com.neosyn.neosynide.transformations.StaleStateCallInliner;
import com.neosyn.neosynide.transformations.PortNameDisambiguator;

/**
 * Lowers each entity's IR into a Verilog-ready form by running an ORDERED transformation
 * pipeline (see {@link #getTransformations()}); the order is load-bearing:
 * <ol>
 * <li>{@code ArrayWritePort} — an array written once per action gets one registered write
 * port (RAM-mappable), BEFORE StoreOnce: its accesses then no longer trigger the whole-array
 * local copy.</li>
 * <li>{@code StoreOnce} — at most one store per variable per cycle.</li>
 * <li>SSA → {@code CodeCleaner} → {@code PhiRemoval} → {@code SSAVariableRenamer} — put the
 * IR in SSA to clean it, then leave SSA with unique names.</li>
 * <li>{@code VerilogTypeSystemAdapter} → {@code TruncationNarrower} → {@code ResizeExtractor}
 * — make the bit-accurate IR type system explicit for Verilog (casts/resizes), narrowing
 * truncated arithmetic before extracting resizes so wide sign-extensions collapse.</li>
 * <li>{@code LoopIndexMaker} — synthesise the index variables for array-copy for-loops.</li>
 * <li>{@code AddReadyAssignments} → {@code AddBufferedInputs} — the stream handshake: ready
 * assignments MUST run first because the buffered-input pass reads them to decide which
 * ports each action consumes.</li>
 * <li>{@code DeadActionRemover} — LAST: an action whose guard folded to {@code false} (an
 * impossible combination of {@code if} arms) is not printed; every decision above is already
 * made, so nothing else changes (TRAPS T45 step 2a).</li>
 * </ol>
 */
public class VerilogTransformer extends AbstractTransformer {

	@Override
	public Void caseEntity(Entity entity) {
		computeImportList(entity);
		// A state variable named like a port or one of its companions (`a_valid` beside port
		// `a`) would be declared twice in the module (TRAPS T141). Verilog keeps case, so only
		// exact clashes move.
		PortNameDisambiguator.disambiguate(entity, false);
		return super.caseEntity(entity);
	}

	@Override
	protected Iterable<Transformation> getTransformations() {
		return ImmutableList.<Transformation> of( //
				// the ready of a stream read kept inside its if (TRAPS T45 option C step 3.1); FIRST,
				// on the body as built: CodeCleaner folds or drops the read's load
				new GuardedStreamReady(),
				// a const function called after the action stored state it reads is inlined, so it
				// sees the in-pass value as loop() does (TRAPS T333); before StoreOnce
				new StaleStateCallInliner(),
				// an array written once per action gets one registered write port, so synthesis
				// can map it to RAM (TRAPS T45); must run before StoreOnce
				new ArrayWritePort(),
				// makes sure there is at most one store per variable per cycle
				new BodyTransformation(new StoreOnceTransformation(true)),
				//
				// a Verilog function has no `return`: nothing may follow one on any path (TRAPS T207);
				// a return inside a loop first becomes a flag the loop and what follows it test
				new ProcedureTransformation(new LoopReturnEliminator()), //
				new ProcedureTransformation(new EarlyReturnEliminator()), //
				//
				// cleans up code
				new ProcedureTransformation(new SSATransformation()), //
				new ProcedureTransformation(new CodeCleaner()), //
				// an `if` the action's guard already decides becomes a literal, and a second
				// CodeCleaner drops the dead branch (TRAPS T45, after step 2b). After SSA: one def per local
				new GuardFactFolder(),
				new ProcedureTransformation(new CodeCleaner()), //
				new ProcedureTransformation(new PhiRemoval()), //
				new ProcedureTransformation(new SSAVariableRenamer()), //
				// the copy-only temporaries PhiRemoval left merge, and a state variable's next value
				// is named next_<var> (HDL readability)
				new ProcedureTransformation(new CopyCoalescer(false)), //
				// a state variable's next value is written in the branch that computes it, and a
				// branch that keeps it writes nothing (HDL readability)
				new ProcedureTransformation(new StoreAtLastWriter()),
				// the writes are in their branches now: name what each branch computes next_<register>
				new ProcedureTransformation(new CopyCoalescer(false, true)), //
				//
				// adapts IR type system to Verilog and add casts where necessary
				new ExpressionTransformation(new VerilogTypeSystemAdapter()), //
				// narrows arithmetic whose result is immediately truncated, so
				// the adapter's wide sign-extensions collapse to narrow ops
				new ExpressionTransformation(new TruncationNarrower()), //
				new ExpressionTransformation(new ResizeExtractor()), //
				//
				// adds index for "for" loops to copy arrays
				new ProcedureTransformation(new LoopIndexMaker()),
				//
				// transforms references/assignments to ready ports. The Verilog backend
				// enables the direct held-producer handshake (see StreamLinkMarker): a
				// task-to-task sync-ready link uses the standard ready=1 form, not the
				// registered-producer ready=!valid pulse the bytecode/VHDL backends keep.
				new AddReadyAssignments(true),
				new AddBufferedInputs(),
				// an action whose guard folded to `false` is not printed (TRAPS T45 step 2a); LAST
				new DeadActionRemover(),
				// a local that only holds a shifted copy of a variable is read as a part-select of it
				// (HDL readability); LAST, so a port read is final
				new ProcedureTransformation(new ShiftSliceFolder()),
				// `if (c) t = a; else t = b;` then one read of t is `(c ? a : b)` at that read (HDL readability)
				new ProcedureTransformation(new IfToTernary()),
				// `t = a[i]; x = t;` is `x = a[i];` where that prints the same (HDL readability)
				new ProcedureTransformation(new LoadIntoTarget()),
				// `x & all-ones`, `x | 0`, `x ^ 0` of x's own width is x (HDL readability; exact forms only)
				new ExpressionTransformation(new IdentityOpFolder()),
				// a holding temporary whose value already has the width read is written where it is read
				// (HDL readability; exact forms only, see the class)
				new ProcedureTransformation(new ExactWidthInliner()),
				// `{7'b0, w[31 : 7] & 25'h1}` is `{31'b0, w[7]}` (HDL readability; exact forms only)
				new ExpressionTransformation(new MaskSliceNarrower()),
				// LAST: versions of one variable that follow each other share it, then take its plain name
				// (after the folds above, which need a temporary read once)
				new ProcedureTransformation(new CopyCoalescer(false, true, true)),
				// a local's default repeated at the end of the branches of an if chain is written once,
				// before it (HDL readability; after the merge above, which gives the versions one name)
				new ProcedureTransformation(new DefaultHoister()));
	}

}
