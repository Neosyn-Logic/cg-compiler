/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.instantiation.CompilerLock;
import com.neosyn.core.ICodeGenerator;
import java.io.File;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.ecore.resource.ResourceSet;

/**
 * Handles Verilog generation from IR files: this class answers the request,
 * {@link HdlGenerationRun} holds the steps from IR to files.
 */
public class HdlGenerationHandler {

	private final ICodeGenerator verilogGenerator;
	private final IrGenerationHandler irHandler;
	private final IrLoader irLoader;
	private final CompilePipeline pipeline;

	/** Loads the IR entities found in a directory into one resource set. */
	@FunctionalInterface
	public interface IrLoader {
		/** Loads every entity under {@code irDir}. */
		ResourceSet loadAllIrEntities(String irDir);
	}

	/** Creates a handler that writes Verilog with the given generator. */
	public HdlGenerationHandler(ICodeGenerator verilogGenerator,
			IrGenerationHandler irHandler, IrLoader irLoader) {
		this.verilogGenerator = verilogGenerator;
		this.irHandler = irHandler;
		this.irLoader = irLoader;
		this.pipeline = new CompilePipeline(irHandler);
	}

	/**
	 * Generate HDL for a project.
	 */
	public GenerateResult generate(GenerateParams params) {
		// The compile and the printers share the instantiator, the resource set and the generators'
		// per-run fields with every other request; see CompilerLock. Taken here, not by the caller.
		return CompilerLock.call(() -> generateLocked(params));
	}

	private GenerateResult generateLocked(GenerateParams params) {
		GenerateResult result = new GenerateResult();
		HdlGenerationRun run = new HdlGenerationRun(verilogGenerator, irHandler, irLoader,
				pipeline, params, result);
		try {
			run.execute();
			if (run.projectRoots() != null) {
				return generateEachProject(params, run.projectRoots());
			}
		} catch (Exception e) {
			result.setSuccess(false);
			result.setMessage("Error generating HDL: " + e.getMessage());
			ServerUtils.debugLog("[HDL] ERROR: " + e.getMessage());
			e.printStackTrace(System.err);
		} finally {
			// No-op unless a path out of the try skipped the release below the blocking check.
			irHandler.releaseTransformPrints(true);
		}
		return result;
	}

	/**
	 * Generates for each project in turn, each into its own {@code <target>-gen/}; one result for them
	 * all. A relative --output resolves against each project root, as for one project; an absolute
	 * one gets a sub-folder per project, or every project would clean and overwrite the same tree.
	 */
	private GenerateResult generateEachProject(GenerateParams params, List<String> roots) {
		GenerateResult all = new GenerateResult();
		List<String> files = new ArrayList<>();
		List<String> errors = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		List<String> notes = new ArrayList<>();
		List<String> failed = new ArrayList<>();
		String overrideDir = params.getOutputDirectory();
		for (String root : roots) {
			String name = Paths.get(root).getFileName().toString();
			GenerateParams one = new GenerateParams(root, params.getTarget());
			one.setTargetVendor(params.getTargetVendor());
			one.setTop(params.getTop());
			one.setClockPeriods(params.getClockPeriods());
			one.setSourceMap(params.isSourceMap());
			if (overrideDir != null && !overrideDir.isEmpty()) {
				one.setOutputDirectory(new File(overrideDir).isAbsolute()
						? new File(overrideDir, name).getPath() : overrideDir);
			}
			GenerateResult single = generate(one);
			if (single.getGeneratedFiles() != null) {
				files.addAll(single.getGeneratedFiles());
			}
			if (single.getErrors() != null) {
				errors.addAll(single.getErrors());
			}
			if (single.getWarnings() != null) {
				warnings.addAll(single.getWarnings());
			}
			if (single.getNotes() != null) {
				notes.addAll(single.getNotes());
			}
			if (!single.isSuccess()) {
				failed.add(name + ": " + single.getMessage());
			}
		}
		all.setGeneratedFiles(files);
		all.setErrors(errors);
		all.setWarnings(warnings);
		all.setNotes(notes);
		all.setSuccess(failed.isEmpty());
		all.setMessage(failed.isEmpty()
				? "Generated " + files.size() + " HDL file(s) in " + roots.size() + " projects"
				: failed.size() + " of " + roots.size() + " projects failed -- " + String.join("; ", failed));
		return all;
	}
}
