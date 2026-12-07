/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.resource.XtextResource;

import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.CompilerLock;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;

/**
 * Handles IR (Intermediate Representation) generation from C⏚ source files.
 */
public class IrGenerationHandler {

    private final IInstantiator instantiator;
    private final ResourceProvider resourceProvider;
    private final TransformationHandler transformationHandler;
    private ValidationHelper validationHelper;

    // Track serialized entities to prevent re-serialization
    private final Set<String> serializedEntityNames = new HashSet<>();

    @FunctionalInterface
    public interface ResourceProvider {
        XtextResource getResource(URI uri);
    }

    public IrGenerationHandler(IInstantiator instantiator, ResourceProvider resourceProvider) {
        this.instantiator = instantiator;
        this.resourceProvider = resourceProvider;
        this.transformationHandler = new TransformationHandler(instantiator);
        this.validationHelper = new ValidationHelper();
    }

    public void setValidationHelper(ValidationHelper helper) {
        this.validationHelper = helper;
    }

    /**
     * Entities whose transform threw during the last generation. The HDL pass uses this to
     * SKIP them rather than emit a module with the right ports and a body that drives
     * nothing (TRAPS T70). Empty when the last run was clean.
     */
    public java.util.Set<String> getFailedTransformEntities() {
        return transformationHandler.getFailedEntityNames();
    }

    /** Transform errors from the last generation, entity name included. See TRAPS T70. */
    public java.util.List<String> getTransformErrors() {
        return transformationHandler.getTransformErrors();
    }

    /**
     * TRAPS T31: run the request/reply checks once every file of the run is transformed -- a peer
     * task may live in a file compiled after the one that sends the request.
     */
    public void runRequestReplyChecks() {
        transformationHandler.runPendingRequestReplyChecks();
    }

    /** Hold transform crash lines until {@link #releaseTransformPrints}. TRAPS T180. */
    public void holdTransformPrints() {
        transformationHandler.holdPrints();
    }

    /** Print (true) or drop (false) the held transform crash lines. TRAPS T180. */
    public void releaseTransformPrints(boolean print) {
        transformationHandler.releasePrints(print);
    }

    /** Simulate's hold across its whole run, IR build and target check (TRAPS T307). */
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
        serializedEntityNames.clear();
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
        // The @Check pass updates the shared instantiator (CgValidator.checkModule): TRAPS T78, see CompilerLock.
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
            return new ValidationHelper.ValidationResult();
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
        org.eclipse.emf.ecore.resource.ResourceSet sharedRS = null;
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
                org.eclipse.emf.ecore.util.EcoreUtil.resolveAll(sharedRS);
            } catch (Exception e) {
                ServerUtils.debugLog("[IR] preloadAndResolve resolveAll failed: " + e.getMessage());
            }
        }
    }

    /**
     * Generate IR for all .cg files in a project.
     */
    public GenerateResult generateIR(GenerateIRParams params) {
        // TRAPS T78: every compile shares the instantiator and the resource set; see CompilerLock.
        return CompilerLock.call(() -> generateIRLocked(params));
    }

    private GenerateResult generateIRLocked(GenerateIRParams params) {
        GenerateResult result = new GenerateResult();
        List<String> generatedFiles = new ArrayList<>();

        try {
            clearTrackingState();
            ServerUtils.debugLog("[IR] generateIR() called");

            // Get the file URI to find project root
            String fileUri = params.getUri();
            if (fileUri == null || fileUri.isEmpty()) {
                if (params.getUris() != null && !params.getUris().isEmpty()) {
                    fileUri = params.getUris().get(0);
                } else if (params.getProjectUri() != null && !params.getProjectUri().isEmpty()) {
                    fileUri = params.getProjectUri();
                }
            }

            if (fileUri == null || fileUri.isEmpty()) {
                result.setSuccess(false);
                result.setMessage("No file or project URI provided");
                return result;
            }

            // The single .cg the caller asked about, if any -- a directory/project run has
            // no one target, so the @Check pass below is skipped there.
            String targetFileUri = (params.getUri() != null && !params.getUri().isEmpty()
                    && params.getUri().endsWith(".cg")) ? params.getUri() : null;

            String filePath = ServerUtils.convertUriToPath(fileUri);
            if (filePath == null) {
                result.setSuccess(false);
                result.setMessage("Invalid URI");
                return result;
            }

            // Find all .cg files starting from the workspace folder
            Path searchPath = Paths.get(filePath);
            if (!Files.isDirectory(searchPath)) {
                searchPath = projectOrParent(searchPath);
            }

            List<String> allCgUris = ServerUtils.walkCgUris(searchPath);

            ServerUtils.debugLog("[IR] Found " + allCgUris.size() + " .cg files starting from " + searchPath);

            if (allCgUris.isEmpty()) {
                result.setSuccess(false);
                result.setMessage("No .cg files found in project");
                return result;
            }

            // A directory that is no project itself but holds several (a workspace folder such as
            // the cores repo): the root below came from whichever file the walk met first, so that
            // one project got its IR and every other was left out behind "Success!" (TRAPS T191).
            if (Files.isDirectory(searchPath) && !ServerUtils.inProject(searchPath)) {
                List<String> roots = ServerUtils.projectRootsOf(allCgUris);
                if (roots.size() > 1) {
                    return generateEachProject(roots);
                }
            }

            // Use first .cg file to determine project root
            String firstCgPath = ServerUtils.convertUriToPath(allCgUris.get(0));
            String projectRoot = ServerUtils.findProjectRoot(firstCgPath);
            ServerUtils.debugLog("[IR] Project root: " + projectRoot);

            if (projectRoot == null) {
                result.setSuccess(false);
                result.setMessage("No valid C⏚ project found.");
                return result;
            }

            // IR output directory is at project root
            String outputDir = projectRoot + File.separator + ".ir";
            ServerUtils.debugLog("[IR] Output directory: " + outputDir);

            // Clean the .ir directory before regenerating
            ServerUtils.cleanDirectory(outputDir);
            Files.createDirectories(Paths.get(outputDir));

            // What to compile: the project's files when the walk began at its root (simulate's
            // projectUri, a project folder, a file in a marked project), else the walked subtree;
            // plus every cg.deps root's files either way.
            List<String> urisToProcess;
            if (CgSourceSet.realPath(projectRoot).equals(CgSourceSet.realPath(searchPath.toString()))) {
                // The walk began AT the project root: its files plus the cg.deps roots' are exactly
                // the source set generate and simulate build (REFACTOR 2.1c).
                urisToProcess = new ArrayList<>(CgSourceSet.forRoot(projectRoot).uris());
            } else {
                urisToProcess = subtreeAndDeps(allCgUris, projectRoot);
            }

            ServerUtils.debugLog("[IR] Compiling " + urisToProcess.size() + " .cg files");

            // Pre-load every .cg file into the shared resource set BEFORE running
            // per-file transformation. Cross-file references (e.g. `import` of a
            // bundle's constants from a sibling file) are resolved by the Xtext
            // scope provider searching the resource set; if a target file hasn't
            // been loaded yet when a source file is validated/transformed, the
            // proxy stays unresolved and downstream scheduling NPEs because
            // `VarRef.getVariable()` returns null.
            preloadAndResolve(urisToProcess);

            // Process each file and collect validation errors/warnings
            List<String> allErrors = new ArrayList<>();
            List<String> allWarnings = new ArrayList<>();
            // Transform errors (per-entity IR-gen failures) were previously only
            // printed to stderr and lost — collect them so callers (simulate,
            // generateIR) can surface them instead of "succeeding" on a broken IR.
            transformationHandler.clearTransformErrors();
            // The target's @Check below runs AFTER its IR -- running it first broke cross-file and
            // builtin (`classpath:/builtin-cg/Mem.cg`) resolution in 140 of 246 core files, TRAPS
            // T180 -- so a transform crash on code that check then refuses would be printed FIRST.
            // Its lines are held until the check has run. No target (simulate): nothing held.
            if (targetFileUri != null) {
                transformationHandler.holdPrints();
            }

            for (String uri : urisToProcess) {
                try {
                    // Cheap per-file check only (syntax/link). The expensive
                    // declarative @Check validation (which monomorphizes the
                    // whole design) runs ONCE on the target file via
                    // validateFileResult — running it per file hangs simulate on
                    // a large multi-core project.
                    URI emfUri = URI.createURI(uri);
                    XtextResource resource = resourceProvider.getResource(emfUri);
                    if (resource != null && validationHelper != null) {
                        ValidationHelper.ValidationResult validationResult = validationHelper.validateSyntaxOnly(resource);
                        allErrors.addAll(validationResult.getErrors());
                        allWarnings.addAll(validationResult.getWarnings());
                        // A file that does not parse or link has no IR to generate. Generating
                        // anyway walked its unresolved references and died on a null, printed
                        // after the correct "cannot be resolved" diagnostics. The errors are
                        // already collected; callers report them.
                        if (!validationResult.getErrors().isEmpty()) {
                            ServerUtils.debugLog("[IR] Skipping IR for " + uri + ": "
                                    + validationResult.getErrors().size() + " syntax/link error(s)");
                            continue;
                        }
                    }

                    // Generate IR
                    List<String> generated = generateIRForFile(uri, outputDir);
                    generatedFiles.addAll(generated);
                    ServerUtils.debugLog("[IR] Generated " + generated.size() + " IR files for " + uri);
                } catch (Exception e) {
                    allErrors.add("Error processing " + uri + ": " + e.getMessage());
                    ServerUtils.debugLog("[IR] Error generating IR for " + uri + ": " + e.getMessage());
                }
            }

            // TRAPS T31: the request/reply checks need every file transformed (a peer task may
            // live in a file compiled after the one that sends the request).
            transformationHandler.runPendingRequestReplyChecks();

            // Fold in any transform errors collected during IR generation.
            allErrors.addAll(transformationHandler.getTransformErrors());

            // Set result with validation info
            result.setErrors(allErrors);
            // Run the full declarative @Check pass on the TARGET file, exactly as the
            // generate and simulate handlers do. Without this `cg_check`/generate-ir saw
            // ONLY syntax and linking: a program the IDE flags -- `bool == 1`, assigning
            // to a const -- came back clean, so a model was told its code was fine by the
            // very call meant to tell it otherwise. Bounded to the one target file, which
            // is why it is safe here: it is the per-FILE @Check over a whole project that
            // hangs simulate, not this.
            if (targetFileUri != null) {
                ValidationHelper.ValidationResult targetValidation = validateFileResult(targetFileUri);
                for (String warn : targetValidation.getWarnings()) {
                    if (!allWarnings.contains(warn)) {
                        allWarnings.add(warn);
                        Diagnostics.warning(warn);
                    }
                }
                for (String err : targetValidation.getErrors()) {
                    if (!allErrors.contains(err)) {
                        allErrors.add(err);
                    }
                }
                // A blocking error in the target: its transform crash is that code's consequence, not
                // a second error, and a model read the NullPointerException as its error (T180).
                boolean refused = !targetValidation.getErrors().isEmpty();
                if (refused) {
                    allErrors.removeAll(transformationHandler.getTransformErrors());
                }
                transformationHandler.releasePrints(!refused);
            }

            result.setWarnings(allWarnings);
            result.setSuccess(allErrors.isEmpty());
            result.setIrWarnings(transformationHandler.getIrWarnings());

            // Surface the collected errors on stderr so the CLI ("Generation
            // completed with N error(s)") is actionable instead of opaque.
            // Not the transform crash lines: TransformationHandler has already printed (or held, or
            // deliberately withheld, T261) each of them, and printing them again here showed every
            // crash twice in simulate (TRAPS T307).
            for (String err : allErrors) {
                if (!transformationHandler.getTransformErrors().contains(err)) {
                    Diagnostics.print(err);
                }
            }

            if (allErrors.isEmpty()) {
                result.setMessage("Generated " + generatedFiles.size() + " IR file(s)" +
                    (allWarnings.isEmpty() ? "" : " with " + allWarnings.size() + " warning(s)"));
            } else {
                result.setMessage("Generation completed with " + allErrors.size() + " error(s)");
            }
            result.setGeneratedFiles(generatedFiles);
            ServerUtils.debugLog("[IR] generateIR() completed: " + generatedFiles.size() + " files, " +
                allErrors.size() + " errors, " + allWarnings.size() + " warnings");

        } catch (Exception e) {
            result.setSuccess(false);
            result.setMessage("Error generating IR: " + e.getMessage());
            e.printStackTrace();
        } finally {
            // no-op unless a path out of the try skipped the release after the target check
            transformationHandler.releasePrints(true);
        }

        return result;
    }

    /**
     * Transforms {@code fileUri} to IR in memory (no files written), then runs {@code read} on its module
     * (null when the file is not one) under the SAME hold of the lock: what {@code read} looks up in the
     * instantiator, the next compile replaces (TRAPS T78). The FSM and Graph views read through it. It
     * returned the module until REFACTOR 2.4, so its caller read the mappings outside the lock unless it
     * took the lock itself.
     */
    public <T> T readInMemory(String fileUri, java.util.function.Function<Module, T> read) {
        return CompilerLock.call(() -> read.apply(transformInMemoryLocked(fileUri)));
    }

    private Module transformInMemoryLocked(String fileUri) {
        // Preload every sibling .cg file in the project and resolve cross-file
        // proxies BEFORE transforming, exactly as generateIR does. Without this,
        // a file that `import`s another (e.g. a network instantiating a task
        // from a sibling file) leaves the imported entity an unresolved proxy
        // and scheduling NPEs on VarRef.getVariable() == null.
        try {
            List<String> projectUris = collectProjectCgUris(fileUri);
            if (!projectUris.isEmpty()) {
                preloadAndResolve(projectUris);
            }
        } catch (Exception e) {
            ServerUtils.debugLog("[IR] transformInMemory preload failed: " + e.getMessage());
        }

        URI uri = URI.createURI(fileUri);
        XtextResource resource = resourceProvider.getResource(uri);
        if (resource == null || resource.getContents().isEmpty()) {
            return null;
        }
        EObject root = resource.getContents().get(0);
        if (!(root instanceof Module)) {
            return null;
        }
        Module module = (Module) root;
        try {
            org.eclipse.emf.ecore.util.EcoreUtil.resolveAll(resource.getResourceSet());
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

    /**
     * Collect every {@code .cg} file URI in the project that owns {@code fileUri}
     * (project root resolved via {@link ServerUtils#findProjectRoot}, falling
     * back to the file's directory). Mirrors generateIR's discovery.
     */
    private List<String> collectProjectCgUris(String fileUri) throws IOException {
        String filePath = ServerUtils.convertUriToPath(fileUri);
        if (filePath == null) {
            return new ArrayList<>();
        }
        Path searchPath = Paths.get(filePath);
        if (!Files.isDirectory(searchPath)) {
            searchPath = searchPath.getParent();
        }
        String projectRoot = ServerUtils.findProjectRoot(filePath);
        Path base = (projectRoot != null) ? Paths.get(projectRoot) : searchPath;
        if (base == null) {
            return new ArrayList<>();
        }
        return ServerUtils.walkCgUris(base);
    }

    /**
     * A walk that began BELOW the project root (a loose file's folder, a sub-directory): the walked
     * files inside the root, then every cg.deps root's files -- an `import` of a sibling project's
     * package then resolves like an intra-project import.
     */
    private static List<String> subtreeAndDeps(List<String> walked, String projectRoot) {
        Path projectPath = Paths.get(projectRoot);
        List<String> uris = walked.stream()
            .filter(uri -> {
                String uriPath = ServerUtils.convertUriToPath(uri);
                return uriPath != null && Paths.get(uriPath).startsWith(projectPath);
            })
            .collect(java.util.stream.Collectors.toList());
        List<String> sourceRoots = ServerUtils.resolveSourceRoots(projectRoot);
        if (sourceRoots.size() > 1) {
            List<String> depRoots = new ArrayList<>(sourceRoots.subList(1, sourceRoots.size()));
            for (String depUri : ServerUtils.collectCgUris(depRoots)) {
                if (!uris.contains(depUri)) {
                    uris.add(depUri);
                }
            }
            ServerUtils.debugLog("[IR] Added dependency roots: " + depRoots);
        }
        return uris;
    }

    /** generateIR for each project in turn, each into its own .ir; one result for them all. */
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
            GenerateResult r = generateIRLocked(one);
            if (r.getGeneratedFiles() != null) {
                files.addAll(r.getGeneratedFiles());
            }
            if (r.getErrors() != null) {
                errors.addAll(r.getErrors());
            }
            if (r.getWarnings() != null) {
                warnings.addAll(r.getWarnings());
            }
            if (r.getIrWarnings() != null) {
                irWarnings.addAll(r.getIrWarnings());
            }
            if (!r.isSuccess()) {
                failed.add(Paths.get(root).getFileName() + ": " + r.getMessage());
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
     * Where a FILE target's .cg walk starts: its project root, as generate does. It was the file's
     * own directory, so a reference into a parent or sibling package never resolved -- 144 of 246
     * core files failed `generate-ir <file>`, and every save in the editor refilled .ir from that
     * subtree only (TRAPS T182). Only a root marked by `.project` or by the file's `src/` ancestor
     * counts: the package-declaration fallback can name a directory far above a loose file (the
     * kit's flat temp folder), and walking that is wrong.
     */
    private static Path projectOrParent(Path file) {
        Path parent = file.toAbsolutePath().normalize().getParent();
        String root = ServerUtils.findProjectRoot(file.toString());
        if (root != null) {
            Path r = Paths.get(root).toAbsolutePath().normalize();
            if (Files.exists(r.resolve(".project")) || parent.startsWith(r.resolve("src"))) {
                return r;
            }
        }
        return parent;
    }

    /**
     * Generate IR for a single C⏚ file.
     */
    public List<String> generateIRForFile(String fileUri, String outputDir) throws IOException {
        // TRAPS T78: clears the shared instantiator, then serializes from it; see CompilerLock.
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
        ServerUtils.debugLog("[IR] Module package: " + com.neosyn.cg.CgUtil.packageOf(module));

        // Clear and update instantiator
        instantiator.clearData();
        instantiator.updateDirect(module);

        // Run transformation pipeline
        transformationHandler.transformModule(module);

        // Serialize IR for each entity
        for (CgEntity cxEntity : module.getEntities()) {
            ServerUtils.debugLog("[IR] Processing CgEntity: " + cxEntity.getName());
            instantiator.forEachMapping(cxEntity, entity -> {
                if (entity == null) return;
                try {
                    String irFile = serializeEntity(entity, outputDir);
                    if (irFile != null) {
                        generatedFiles.add(irFile);
                    }
                } catch (Exception e) {
                    ServerUtils.debugLog("[IR] Error serializing entity: " + e.getMessage());
                }
            });

            // Process inline tasks inside networks
            if (cxEntity instanceof Network) {
                Network network = (Network) cxEntity;
                for (Inst inst : network.getInstances()) {
                    if (inst.getEntity() == null && inst.getTask() != null) {
                        Task inlineTask = inst.getTask();
                        instantiator.forEachMapping(inlineTask, entity -> {
                            if (entity == null) return;
                            try {
                                String irFile = serializeEntity(entity, outputDir);
                                if (irFile != null) {
                                    generatedFiles.add(irFile);
                                }
                            } catch (Exception e) {
                                ServerUtils.debugLog("[IR] Error serializing inline task: " + e.getMessage());
                            }
                        });
                    }
                }
            }
        }

        // Also serialize every specialization created during this transform. A
        // specialization is filed under its TEMPLATE cx entity (InstantiatorData.
        // mapSpecialized), so a cross-file specialization -- e.g. LoadKey specialized
        // from a parameterized Expander in another file -- is keyed under a template
        // NOT in this module, and the loop above (over module.getEntities()) never
        // reaches it. Left unserialized, its href in the parent .ir dangles and HDL
        // emit fails with "Instance '...' has null entity". The single-file case works
        // only because the template happens to share the module. Fresh instantiator per
        // generate, so mapSpecialized holds only this file's specializations.
        instantiator.forEachSpecializedEntity(entity -> {
            if (entity == null) return;
            try {
                String irFile = serializeEntity(entity, outputDir);
                if (irFile != null && !generatedFiles.contains(irFile)) {
                    generatedFiles.add(irFile);
                }
            } catch (Exception e) {
                ServerUtils.debugLog("[IR] Error serializing specialized entity: " + e.getMessage());
            }
        });

        return generatedFiles;
    }

    /**
     * Serialize an IR entity to a file.
     */
    public String serializeEntity(Entity entity, String outputDir) {
        if (entity == null || entity.eResource() == null) {
            return null;
        }

        String entityName = entity.getName();
        if (entityName == null || entityName.isEmpty()) {
            entityName = "unknown";
        }

        // Skip if already serialized
        if (serializedEntityNames.contains(entityName)) {
            String relativePath = entityName.replace('.', File.separatorChar) + ".ir";
            return Paths.get(outputDir, relativePath).toString();
        }

        try {
            // Log pre-serialization instruction count
            if (entity instanceof com.neosyn.models.dpn.Actor) {
                com.neosyn.models.dpn.Actor actor = (com.neosyn.models.dpn.Actor) entity;
                int total = 0;
                for (com.neosyn.models.dpn.Action action : actor.getActions()) {
                    for (com.neosyn.models.ir.Block block : action.getBody().getBlocks()) {
                        if (block instanceof com.neosyn.models.ir.BlockBasic) {
                            total += ((com.neosyn.models.ir.BlockBasic) block).getInstructions().size();
                        }
                    }
                }
                ServerUtils.debugLog("[IR] Pre-serialize instructions: " + total + " for " + entityName);
            }

            // Ensure all references are contained
            ensureAllReferencesContained(entity);
            com.neosyn.cg.internal.compiler.passes.InstanceEntityTypes.record(entity);

            // Log post-cleanup instruction count
            if (entity instanceof com.neosyn.models.dpn.Actor) {
                com.neosyn.models.dpn.Actor actor = (com.neosyn.models.dpn.Actor) entity;
                int total = 0;
                for (com.neosyn.models.dpn.Action action : actor.getActions()) {
                    for (com.neosyn.models.ir.Block block : action.getBody().getBlocks()) {
                        if (block instanceof com.neosyn.models.ir.BlockBasic) {
                            total += ((com.neosyn.models.ir.BlockBasic) block).getInstructions().size();
                        }
                    }
                }
                ServerUtils.debugLog("[IR] Post-cleanup instructions: " + total + " for " + entityName);
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            java.util.Map<Object, Object> saveOptions = new java.util.HashMap<>();
            saveOptions.put(org.eclipse.emf.ecore.xmi.XMLResource.OPTION_PROCESS_DANGLING_HREF,
                           org.eclipse.emf.ecore.xmi.XMLResource.OPTION_PROCESS_DANGLING_HREF_DISCARD);
            entity.eResource().save(baos, saveOptions);

            String relativePath = entityName.replace('.', File.separatorChar) + ".ir";
            Path outputPath = Paths.get(outputDir, relativePath);
            Files.createDirectories(outputPath.getParent());

            try (OutputStream fos = new FileOutputStream(outputPath.toFile())) {
                fos.write(baos.toByteArray());
            }

            serializedEntityNames.add(entityName);
            ServerUtils.debugLog("[IR] Serialized: " + outputPath);
            return outputPath.toString();

        } catch (Exception e) {
            ServerUtils.debugLog("[IR] Serialize error: " + e.getMessage());
            return null;
        }
    }

    /**
     * Ensure all Uses/Defs are properly contained to avoid serialization issues.
     */
    private void ensureAllReferencesContained(Entity entity) {
        List<com.neosyn.models.ir.Var> allVars = new ArrayList<>();
        allVars.addAll(entity.getInputs());
        allVars.addAll(entity.getOutputs());
        allVars.addAll(entity.getVariables());

        for (com.neosyn.models.ir.Procedure proc : entity.getProcedures()) {
            allVars.addAll(proc.getLocals());
            allVars.addAll(proc.getParameters());
        }

        if (entity instanceof com.neosyn.models.dpn.DPN) {
            com.neosyn.models.dpn.DPN dpn = (com.neosyn.models.dpn.DPN) entity;
            for (com.neosyn.models.dpn.Instance instance : dpn.getInstances()) {
                for (com.neosyn.models.dpn.Argument arg : instance.getArguments()) {
                    if (arg.getVariable() != null) {
                        allVars.add(arg.getVariable());
                    }
                }
            }
        }

        for (com.neosyn.models.ir.Var var : allVars) {
            List<com.neosyn.models.ir.Use> usesToCheck = new ArrayList<>(var.getUses());
            for (com.neosyn.models.ir.Use use : usesToCheck) {
                if (use.eResource() == null && use.eContainer() == null) {
                    var.getUses().remove(use);
                }
            }

            List<com.neosyn.models.ir.Def> defsToCheck = new ArrayList<>(var.getDefs());
            for (com.neosyn.models.ir.Def def : defsToCheck) {
                if (def.eResource() == null && def.eContainer() == null) {
                    var.getDefs().remove(def);
                }
            }
        }
    }

}
