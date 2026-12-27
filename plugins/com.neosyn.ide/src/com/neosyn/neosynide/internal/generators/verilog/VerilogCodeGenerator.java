/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.internal.generators.verilog;

import static com.neosyn.neosynide.NeosynIdeModule.VERILOG;

import com.neosyn.core.HdlKeywords;
import com.neosyn.core.util.CoreUtil;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.ArrayFileSource;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.neosynide.internal.generators.AbstractGenerator;
import com.neosyn.neosynide.internal.generators.Namer;
import com.neosyn.neosynide.transformations.StreamLinkMarker;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;

/**
 * Entry point of the Verilog backend: runs {@link VerilogTransformer} over an entity's IR
 * and drives {@link VerilogPrinter} to emit the module. Also owns the Verilog-2001 reserved
 * word set ({@link #RESERVED}) that the Namer uses to escape identifiers colliding with
 * keywords (e.g. a signal named {@code reg} becomes {@code \reg }).
 */
public class VerilogCodeGenerator extends AbstractGenerator {

	// Verilog-2001 reserved keywords
	private static Set<String> RESERVED = HdlKeywords.VERILOG;
	
	private Namer namer;

	/** Creates a Verilog generator with its own name table. */
	public VerilogCodeGenerator() {
		namer = new Namer(RESERVED, "\\", " ", false);
	}
	
	@Override
	protected void doPrint(Entity entity) {
		if (!isEnabled()) {
			return;
		}
		
		namer.setScope(entity);

		writeModule(entity, () -> new VerilogPrinter(namer, this).doSwitch(entity));
	}

	@Override
	protected void doPrintTestbench(Entity entity) {
		// compute path *before* changing the entity
		String path = computePathTb(entity);

		// generate test
		if (CoreUtil.needsWrapper(entity)) {
			entity = createTestDpn(entity);
		}

		// print testbench
		namer.setScope(entity);

		CharSequence contents = new VerilogTestbenchPrinter(namer, this).printTestbench(entity);
		writer.write(path, com.neosyn.neosynide.internal.generators.SourceMap.collapseBlankLines(contents));
	}

	@Override
	public String getFileExtension() {
		return "v";
	}

	@Override
	public String getName() {
		return VERILOG;
	}

	/**
	 * Prints one .hex file per each variable that is an array. A .hex file contains all values of
	 * the array in hexadecimal notation.
	 * 
	 * @param variables
	 *            a list of variables
	 */
	private void printHexFiles(Entity entity) {
		List<Var> variables = entity.getVariables();

		String file = IrUtil.getFile(entity.getName());
		for (Var var : variables) {
			Type type = var.getType();
			if (type.isArray()) {
				TypeArray typeArray = (TypeArray) type;
				int size = TypeUtil.getSize(typeArray.getElementType());

				CharSequence sequence;
				EObject value = var.getInitialValue();
				ArrayFileSource source = ArrayFileSource.of(entity, var);
				if (source != null) {
					// a file(...) array is read back with $readmemh from a file next to the
					// module: the user's own hex file, copied as written (comments and all), or
					// the words of a decimal file converted to hex.
					try {
						CharSequence text = source.isDecimal() ? new VerilogHexPrinter(size).doSwitch(value)
								: new String(java.nio.file.Files.readAllBytes(source.getFile().toPath()),
										java.nio.charset.StandardCharsets.UTF_8);
						// next to the module's own .v, which a bundle's `include finds by file name
						String module = computePath(entity);
						String folder = module.substring(0, module.lastIndexOf('/') + 1);
						writer.write(folder + ArrayFileSource.getOutputName(entity, var), text);
					} catch (java.io.IOException e) {
						throw new java.io.UncheckedIOException(e);
					}
					continue;
				}
				if (VerilogIrPrinter.isArrayInlined(typeArray, value)) {
					// The values are emitted directly into the module by
					// VerilogIrPrinter.printArrayInit, so nothing reads this file any more.
					// Writing it anyway would ship a file that LOOKS like the ROM's source of
					// truth and silently is not -- edit it and nothing changes. That is the same
					// class of defect as the absolute $readmemh path it replaced.
					continue;
				}
				if (value == null) {
					// Zeroed in place by VerilogIrPrinter.printArrayInit: no side
					// file to write, and no absolute $readmemh path pointing at one.
					continue;
				}
				sequence = new VerilogHexPrinter(size).doSwitch(value);

				String path = computePath(file + "_" + var.getName(), "hex");
				writer.write(path, sequence);
			}
		}
	}

	@Override
	public void prepare(Entity entity) {
		// Tag direct held-producer stream links before any per-actor transform runs, so
		// AddReadyAssignments / SynchronousPrinter can emit the standard (non-pipelined)
		// ready/valid handshake for them. See StreamLinkMarker.
		StreamLinkMarker.mark(entity);
	}

	@Override
	public void prepareRoots(Iterable<? extends Entity> entities) {
		// a design's own stream outputs face a standard valid/ready consumer
		StreamLinkMarker.markDesignRoots(entities);
	}

	@Override
	public List<String> checkRoots(Iterable<? extends Entity> entities) {
		// a ring of held stream links is a combinational loop between `ready` signals
		return StreamLinkMarker.findReadyLoops(entities);
	}

	@Override
	public void transform(Entity entity) {
		printHexFiles(entity);

		VerilogTransformer transformer = new VerilogTransformer();
		transformer.doSwitch(entity);
	}
	
	@Override
	protected boolean isEnabled() {
		// Verilog generation is the open-source path — always enabled.
		// Commercial entitlement is enforced at the CLI/LSP entry point,
		// not in the generator (see releng/lsp-server license gate).
		return true;
	}
}
