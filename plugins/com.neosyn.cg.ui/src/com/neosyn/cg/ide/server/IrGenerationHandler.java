/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.instantiation.CompilerLock;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.XtextResource;

/**
 * Handles IR (Intermediate Representation) generation from C⏚ source files.
 */
public class IrGenerationHandler {

	private final IInstantiator instantiator;
	private final ResourceProvider resourceProvider;
	private final TransformationHandler transformationHandler;
	private ValidationHelper validationHelper;

	// Each entity is written once per generation.
	private final IrSerializer serializer = new IrSerializer();

	/** Finds the parsed resource behind a URI. */
	@FunctionalInterface
	public interface ResourceProvider {
		/** Returns the resource for {@code uri}, or null when it is not open. */
		XtextResource getResource(URI uri);
	}

	/** Creates a handler that instantiates entities with the given instantiator. */
	public IrGenerationHandler(IInstantiator instantiator, ResourceProvider resourceProvider) {
		this.instantiator = instantiator;
		this.resourceProvider = resourceProvider;
		this.transformationHandler = new TransformationHandler(instantiator);
		this.validationHelper = new ValidationHelper();
	}

	/** Sets the helper that validates files; without one, files are not validated. */
	public void setValidationHelper(ValidationHelper helper) {
		this.validationHelper = helper;
	}

	/**
	 * Entities whose transform threw during the last generation. The HDL pass uses this to
	 * SKIP them rather than emit a module with the right ports and a body that drives
	 * nothing. Empty when the last run was clean.
	 */
	public Set<String> getFailedTransformEntities() {
		return transformationHandler.getFailedEntityNames();
	}

	/** Transform errors from the last generation, entity name included. */
	public List<String> getTransformErrors() {
		return transformationHandler.getTransformErrors();
	}

	/**
	 * Runs the request/reply checks once every file of the run is transformed -- a peer
	 * task may live in a file compiled after the one that sends the request.
	 */
	public void runRequestReplyChecks() {
		transformationHandler.runPendingRequestReplyChecks();
	}

	/** Hold transform crash lines until {@link #releaseTransformPrints}. */
	public void holdTransformPrints() {
		transformationHandler.holdPrints();
	}

	/** Print (true) or drop (false) the held transform crash lines. */
	public void releaseTransformPrints(boolean print) {
		transformationHandler.releasePrints(print);
	}

	/** Simulate's hold across its whole run, IR build and target check. */
	public void holdTransformPrintsForCaller() {
		transformationHandler.holdForCaller();
	}

	/** End simulate's hold: print (true) or drop (false, the run was refused) the held lines. */
	public void releaseTransformPrintsForCaller(boolean print) {
		transformationHandler.releaseForCaller(print);
	}

	/**
	 * Clear tracking state for fresh generation.
	 */
	public void clearTrackingState() {
		serializer.reset();
		transformationHandler.clearTrackingState();
	}

	/**
	 * Validate a single .cg file and return its compile errors (syntax,
	 * linking, and @Check validation) as formatted strings. Returns an empty
	 * list if the file is clean or the resource cannot be loaded.
	 *
	 * <p>Used by the HDL path to hard-fail when the file being generated has
	 * compile errors — without it, a parse error silently drops the design
	 * body and "Success! Generated N files." reports a degenerate/empty module.
	 * Mirrors the target-file check the simulate path already performs.
	 */
	public List<String> validateFile(String fileUri) {
		return validateFileResult(fileUri).getErrors();
	}

	/**
	 * Validate a single .cg file and return the full result: build-blocking
	 * {@code errors} (syntax/linking + the allowlisted genuine-miscompile
	 * {@code @Check} codes) and non-blocking advisory {@code warnings} (every
	 * other validator finding). Returns an empty result if the file is clean,
	 * the resource cannot be loaded, or no validation helper is wired.
	 */
	public ValidationHelper.ValidationResult validateFileResult(String fileUri) {
		// The @Check pass updates the shared instantiator (CgValidator.checkModule): see CompilerLock.
		return CompilerLock.call(() -> validateFileResultLocked(fileUri));
	}

	private ValidationHelper.ValidationResult validateFileResultLocked(String fileUri) {
		if (validationHelper == null) {
			return new ValidationHelper.ValidationResult();
		}
		try {
			XtextResource resource = resourceProvider.getResource(URI.createURI(fileUri));
			if (resource == null) {
				return new ValidationHelper.ValidationResult();
			}
			return validationHelper.validate(resource);
		} catch (Exception e) {
			ServerUtils.debugLog("[IR] validateFile failed for " + fileUri + ": " + e.getMessage());
			// A validator that crashed must not read as "clean" (that would silently weaken the checks).
			ValidationHelper.ValidationResult failed = new ValidationHelper.ValidationResult();
			failed.addError("Internal error: validation of " + fileUri.substring(fileUri.lastIndexOf('/') + 1)
					+ " did not run (" + e + ") -- the check is incomplete, report this");
			return failed;
		}
	}

	/**
	 * Pre-load every .cg URI into the shared resource set and resolve all
	 * cross-file proxies. Required before per-file IR generation so that
	 * `import` references (typedef constants, sibling bundles) point at
	 * loaded EObjects instead of unresolved proxies — otherwise downstream
	 * `Typer.caseTypedef` sees a proxy typedef with null eContainer and the
	 * IR Var ends up with a null Type.
	 */
	public void preloadAndResolve(List<String> uris) {
		ResourceSet sharedRS = null;
		for (String uri : uris) {
			try {
				XtextResource r = resourceProvider.getResource(URI.createURI(uri));
				if (r != null && sharedRS == null) {
					sharedRS = r.getResourceSet();
				}
			} catch (Exception e) {
				ServerUtils.debugLog("[IR] preloadAndResolve failed for " + uri + ": " + e.getMessage());
			}
		}
		if (sharedRS != null) {
			try {
				EcoreUtil.resolveAll(sharedRS);
			} catch (Exception e) {
				ServerUtils.debugLog("[IR] preloadAndResolve resolveAll failed: " + e.getMessage());
			}
		}
	}

	/**
	 * Generate IR for all .cg files in a project.
	 */
	public GenerateResult generateIR(GenerateIRParams params) {
		// every compile shares the instantiator and the resource set; see CompilerLock.
		return CompilerLock.call(() -> generateIRLocked(params));
	}

	private GenerateResult generateIRLocked(GenerateIRParams params) {
		GenerateResult result = new GenerateResult();
		try {
			clearTrackingState();
			ServerUtils.debugLog("[IR] generateIR() called");
			return generateProject(params, result);
		} catch (Exception e) {
			result.setSuccess(false);
			result.setMessage("Error generating IR: " + e.getMessage());
			e.printStackTrace();
			return result;
		} finally {
			// No-op unless a path out of the try skipped the release after the target check.
			transformationHandler.releasePrints(true);
		}
	}

	/** Records a refusal in {@code result} and returns it. */
	private static GenerateResult refuse(GenerateResult result, String message) {
		result.setSuccess(false);
		result.setMessage(message);
		return result;
	}

	/** Runs the generation steps; the result is {@code result}, or the combined one of a multi-project walk. */
	private GenerateResult generateProject(GenerateIRParams params, GenerateResult result) throws Exception {
		String fileUri = requestedUri(params);
		if (fileUri == null || fileUri.isEmpty()) {
			return refuse(result, "No file or project URI provided");
		}

		String filePath = ServerUtils.convertUriToPath(fileUri);
		if (filePath == null) {
			return refuse(result, "Invalid URI");
		}

		// Find all .cg files starting from the workspace folder.
		Path searchPath = Paths.get(filePath);
		if (!Files.isDirectory(searchPath)) {
			searchPath = IrSources.projectOrParent(searchPath);
		}
		List<String> allCgUris = ServerUtils.walkCgUris(searchPath);
		ServerUtils.debugLog("[IR] Found " + allCgUris.size() + " .cg files starting from " + searchPath);
		if (allCgUris.isEmpty()) {
			return refuse(result, "No .cg files found in project");
		}

		// A directory that is no project itself but holds several (a workspace folder such as
		// the cores repo): the root below came from whichever file the walk met first, so that
		// one project got its IR and every other was left out behind "Success!".
		if (Files.isDirectory(searchPath) && !ServerUtils.inProject(searchPath)) {
			List<String> roots = ServerUtils.projectRootsOf(allCgUris);
			if (roots.size() > 1) {
				return generateEachProject(roots);
			}
		}

		// Use first .cg file to determine project root.
		String projectRoot = ServerUtils.findProjectRoot(ServerUtils.convertUriToPath(allCgUris.get(0)));
		ServerUtils.debugLog("[IR] Project root: " + projectRoot);
		if (projectRoot == null) {
			return refuse(result, "No valid C⏚ project found.");
		}

		// The IR directory is at the project root and is rebuilt from scratch.
		String outputDir = projectRoot + File.separator + ".ir";
		ServerUtils.debugLog("[IR] Output directory: " + outputDir);
		ServerUtils.cleanDirectory(outputDir);
		Files.createDirectories(Paths.get(outputDir));

		List<String> urisToProcess = urisToCompile(projectRoot, searchPath, allCgUris);
		ServerUtils.debugLog("[IR] Compiling " + urisToProcess.size() + " .cg files");

		// Pre-load every .cg file into the shared resource set BEFORE running per-file transformation.
		// Cross-file references (e.g. `import` of a bundle's constants from a sibling file) are resolved
		// by the Xtext scope provider searching the resource set; if a target file has not been loaded yet
		// when a source file is validated/transformed, the proxy stays unresolved and downstream
		// scheduling NPEs because `VarRef.getVariable()` returns null.
		preloadAndResolve(urisToProcess);

		// The single .cg the caller asked about, if any -- a directory/project run has
		// no one target, so the @Check pass below is skipped there.
		boolean namesOneFile = params.getUri() != null && params.getUri().endsWith(".cg");
		String targetFileUri = namesOneFile ? params.getUri() : null;

		IrFindings findings = new IrFindings();
		compileFiles(urisToProcess, outputDir, targetFileUri != null, findings);
		result.setErrors(findings.errors);

		if (targetFileUri != null) {
			checkTargetFile(targetFileUri, findings);
		} else if (params.isValidateAll()) {
			validateAllFiles(urisToProcess, findings);
		}

		findings.publish(result, transformationHandler.getTransformErrors(), transformationHandler.getIrWarnings());
		return result;
	}

	/** Returns the URI the request is about: its file, else its first file, else its project. */
	private static String requestedUri(GenerateIRParams params) {
		String fileUri = params.getUri();
		if (fileUri == null || fileUri.isEmpty()) {
			if (params.getUris() != null && !params.getUris().isEmpty()) {
				fileUri = params.getUris().get(0);
			} else if (params.getProjectUri() != null && !params.getProjectUri().isEmpty()) {
				fileUri = params.getProjectUri();
			}
		}
		return fileUri;
	}

	/**
	 * What to compile: the project's files when the walk began at its root (simulate's projectUri, a project
	 * folder, a file in a marked project), else the walked subtree; plus every cg.deps root's files either way.
	 */
	private static List<String> urisToCompile(String projectRoot, Path searchPath, List<String> walkedUris) {
		boolean walkBeganAtRoot = CgSourceSet.realPath(projectRoot).equals(CgSourceSet.realPath(searchPath.toString()));
		if (walkBeganAtRoot) {
			// The project's files plus the cg.deps roots' are exactly the source set generate and simulate build.
			return new ArrayList<>(CgSourceSet.forRoot(projectRoot).uris());
		}
		return IrSources.subtreeAndDeps(walkedUris, projectRoot);
	}

	/** Generates the IR of every file and gathers the syntax, link and transform errors on the way. */
	private void compileFiles(List<String> uris, String outputDir, boolean hasTarget, IrFindings findings) {
		// Transform errors (per-entity IR-gen failures) are collected so callers (simulate, generateIR)
		// can surface them instead of "succeeding" on a broken IR.
		transformationHandler.clearTransformErrors();
		// The target's @Check runs AFTER its IR -- running it first broke cross-file and builtin
		// (`classpath:/builtin-cg/Mem.cg`) resolution in 140 of 246 core files -- so a transform crash on
		// code that check then refuses would be printed FIRST. Its lines are held until the check has
		// run. No target (simulate): nothing held.
		if (hasTarget) {
			transformationHandler.holdPrints();
		}

		for (String uri : uris) {
			compileFile(uri, outputDir, findings);
		}

		// The request/reply checks need every file transformed (a peer task may
		// live in a file compiled after the one that sends the request).
		transformationHandler.runPendingRequestReplyChecks();

		// Fold in any transform errors collected during IR generation.
		findings.errors.addAll(transformationHandler.getTransformErrors());
	}

	/** Checks the file's syntax and links, then writes its IR unless it has errors. */
	private void compileFile(String uri, String outputDir, IrFindings findings) {
		try {
			// Cheap per-file check only (syntax/link). The expensive declarative @Check validation (which
			// monomorphizes the whole design) runs ONCE on the target file via validateFileResult: running
			// it per file hangs simulate on a large multi-core project.
			XtextResource resource = resourceProvider.getResource(URI.createURI(uri));
			if (resource != null && validationHelper != null) {
				ValidationHelper.ValidationResult validation = validationHelper.validateSyntaxOnly(resource);
				findings.errors.addAll(validation.getErrors());
				findings.warnings.addAll(validation.getWarnings());
				// A file that does not parse or link has no IR to generate. Generating anyway walked its
				// unresolved references and died on a null (`Variable.getType()` because "<parameter1>" is
				// null) -- printed, with a Java stack trace, after the correct "cannot be resolved"
				// diagnostics. The errors are already collected; callers report them.
				if (!validation.getErrors().isEmpty()) {
					ServerUtils.debugLog("[IR] Skipping IR for " + uri + ": "
							+ validation.getErrors().size() + " syntax/link error(s)");
					return;
				}
			}

			List<String> generated = generateIRForFile(uri, outputDir);
			findings.generatedFiles.addAll(generated);
			ServerUtils.debugLog("[IR] Generated " + generated.size() + " IR files for " + uri);
		} catch (Exception e) {
			findings.errors.add("Error processing " + uri + ": " + e.getMessage());
			ServerUtils.debugLog("[IR] Error generating IR for " + uri + ": " + e.getMessage());
		}
	}

	/**
	 * Runs the full declarative @Check pass on the TARGET file, exactly as the generate and simulate handlers
	 * do. Without it `cg_check`/generate-ir saw ONLY syntax and linking: a program the IDE flags -- `bool == 1`,
	 * assigning to a const -- came back clean, so a model was told its code was fine by the very call meant to
	 * tell it otherwise. Bounded to the one target file, which is why it is safe here: it is the per-FILE @Check
	 * over a whole project that hangs simulate, not this.
	 */
	private void checkTargetFile(String targetFileUri, IrFindings findings) {
		ValidationHelper.ValidationResult targetValidation = validateFileResult(targetFileUri);
		findings.merge(targetValidation);

		// A blocking error in the target: its transform crash is that code's consequence, not a second
		// error, and a model read the NullPointerException as its error.
		boolean refused = !targetValidation.getErrors().isEmpty();
		if (refused) {
			findings.errors.removeAll(transformationHandler.getTransformErrors());
		}
		transformationHandler.releasePrints(!refused);
	}

	/**
	 * Validates every file, not just the target. A project run (CLI `generate-ir <dir>`) checked only syntax
	 * and linking, so a folder came back "Success!" on a bool/int mismatch that the same file alone, or
	 * simulate, refuses. Opt-in per request:
	 * simulate must not pay the whole-project @Check (it hangs there).
	 */
	private void validateAllFiles(List<String> uris, IrFindings findings) {
		for (String uri : uris) {
			findings.merge(validateFileResult(uri));
		}
	}

	/**
	 * Transforms {@code fileUri} to IR in memory (no files written), then runs {@code read} on its module
	 * (null when the file is not one) under the SAME hold of the lock: what {@code read} looks up in the
	 * instantiator, the next compile replaces. The FSM and Graph views read through it, so a caller
	 * cannot read the mappings outside the lock.
	 */
	public <T> T readInMemory(String fileUri, Function<Module, T> read) {
		return CompilerLock.call(() -> read.apply(transformInMemoryLocked(fileUri)));
	}

	private Module transformInMemoryLocked(String fileUri) {
		// Preload every sibling .cg file in the project and resolve cross-file
		// proxies BEFORE transforming, exactly as generateIR does. Without this,
		// a file that `import`s another (e.g. a network instantiating a task
		// from a sibling file) leaves the imported entity an unresolved proxy
		// and scheduling NPEs on VarRef.getVariable() == null.
		try {
			List<String> projectUris = IrSources.collectProjectCgUris(fileUri);
			if (!projectUris.isEmpty()) {
				preloadAndResolve(projectUris);
			}
		} catch (Exception e) {
			ServerUtils.debugLog("[IR] transformInMemory preload failed: " + e.getMessage());
		}

		XtextResource resource = resourceProvider.getResource(URI.createURI(fileUri));
		if (resource == null || resource.getContents().isEmpty()) {
			return null;
		}
		EObject root = resource.getContents().get(0);
		if (!(root instanceof Module)) {
			return null;
		}
		Module module = (Module) root;
		try {
			EcoreUtil.resolveAll(resource.getResourceSet());
		} catch (Exception e) {
			ServerUtils.debugLog("[IR] transformInMemory resolveAll failed: " + e.getMessage());
		}
		clearTrackingState();
		instantiator.clearData();
		instantiator.updateDirect(module);
		transformationHandler.transformModule(module);
		transformationHandler.runPendingRequestReplyChecks();
		return module;
	}

	/** Generates the IR of each project in turn, each into its own .ir; one result for them all. */
	private GenerateResult generateEachProject(List<String> roots) {
		GenerateResult all = new GenerateResult();
		List<String> files = new ArrayList<>();
		List<String> errors = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		List<String> failed = new ArrayList<>();
		List<IrWarning> irWarnings = new ArrayList<>();
		for (String root : roots) {
			GenerateIRParams one = new GenerateIRParams();
			one.setProjectUri(root);
			GenerateResult single = generateIRLocked(one);
			if (single.getGeneratedFiles() != null) {
				files.addAll(single.getGeneratedFiles());
			}
			if (single.getErrors() != null) {
				errors.addAll(single.getErrors());
			}
			if (single.getWarnings() != null) {
				warnings.addAll(single.getWarnings());
			}
			if (single.getIrWarnings() != null) {
				irWarnings.addAll(single.getIrWarnings());
			}
			if (!single.isSuccess()) {
				failed.add(Paths.get(root).getFileName() + ": " + single.getMessage());
			}
		}
		all.setGeneratedFiles(files);
		all.setErrors(errors);
		all.setWarnings(warnings);
		all.setIrWarnings(irWarnings);
		all.setSuccess(failed.isEmpty());
		all.setMessage(failed.isEmpty()
				? "Generated " + files.size() + " IR file(s) in " + roots.size() + " projects"
				: failed.size() + " of " + roots.size() + " projects failed -- " + String.join("; ", failed));
		return all;
	}

	/**
	 * Generate IR for a single C⏚ file.
	 */
	public List<String> generateIRForFile(String fileUri, String outputDir) throws IOException {
		// clears the shared instantiator, then serializes from it; see CompilerLock.
		CompilerLock.lock();
		try {
			return generateIRForFileLocked(fileUri, outputDir);
		} finally {
			CompilerLock.unlock();
		}
	}

	private List<String> generateIRForFileLocked(String fileUri, String outputDir) throws IOException {
		List<String> generatedFiles = new ArrayList<>();

		ServerUtils.debugLog("[IR] generateIRForFile called for: " + fileUri);

		URI uri = URI.createURI(fileUri);
		XtextResource resource = resourceProvider.getResource(uri);

		if (resource == null || resource.getContents().isEmpty()) {
			ServerUtils.debugLog("[IR] Resource is null or empty for: " + uri);
			return generatedFiles;
		}

		EObject root = resource.getContents().get(0);
		if (!(root instanceof Module)) {
			ServerUtils.debugLog("[IR] Root is not a Module, skipping");
			return generatedFiles;
		}

		Module module = (Module) root;
		ServerUtils.debugLog("[IR] Module package: " + CgUtil.packageOf(module));

		// Clear and update instantiator.
		instantiator.clearData();
		instantiator.updateDirect(module);

		// Run the transformation pipeline.
		transformationHandler.transformModule(module);

		serializeModuleEntities(module, outputDir, generatedFiles);
		serializeSpecializations(outputDir, generatedFiles);
		return generatedFiles;
	}

	/** Serializes the IR of each entity of the module, and of the inline tasks inside its networks. */
	private void serializeModuleEntities(Module module, String outputDir, List<String> generatedFiles) {
		for (CgEntity cgEntity : module.getEntities()) {
			ServerUtils.debugLog("[IR] Processing CgEntity: " + cgEntity.getName());
			instantiator.forEachMapping(cgEntity, entity -> {
				serializeInto(entity, outputDir, generatedFiles, "entity", false);
			});

			if (cgEntity instanceof Network) {
				for (Inst inst : ((Network) cgEntity).getInstances()) {
					if (inst.getEntity() == null && inst.getTask() != null) {
						instantiator.forEachMapping(inst.getTask(), entity -> {
							serializeInto(entity, outputDir, generatedFiles, "inline task", false);
						});
					}
				}
			}
		}
	}

	/**
	 * Also serializes every specialization created during this transform. A specialization is filed under
	 * its TEMPLATE cx entity (InstantiatorData.mapSpecialized), so a cross-file specialization -- e.g. LoadKey
	 * specialized from a parameterized Expander in another file -- is keyed under a template NOT in this
	 * module, and the loop over {@code module.getEntities()} never reaches it. Left unserialized, its href in
	 * the parent .ir dangles and HDL emit fails with "Instance '...' has null entity". The single-file case
	 * works only because the template happens to share the module. The instantiator is fresh per generate, so
	 * mapSpecialized holds only this file's specializations.
	 */
	private void serializeSpecializations(String outputDir, List<String> generatedFiles) {
		instantiator.forEachSpecializedEntity(entity -> {
			serializeInto(entity, outputDir, generatedFiles, "specialized entity", true);
		});
	}

	/** Serializes one entity into {@code generatedFiles}; a failure is logged and never stops the others. */
	private void serializeInto(Entity entity, String outputDir, List<String> generatedFiles, String what,
			boolean skipKnownFiles) {
		if (entity == null) {
			return;
		}
		try {
			String irFile = serializer.serialize(entity, outputDir);
			boolean isNew = irFile != null && !(skipKnownFiles && generatedFiles.contains(irFile));
			if (isNew) {
				generatedFiles.add(irFile);
			}
		} catch (Exception e) {
			ServerUtils.debugLog("[IR] Error serializing " + what + ": " + e.getMessage());
		}
	}
}
