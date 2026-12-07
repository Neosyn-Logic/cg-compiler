/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;

import com.neosyn.cg.instantiation.CompilerLock;
import com.neosyn.core.ICodeGenerator;
import com.neosyn.core.util.SimTargetSelector;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Unit;

/**
 * Handles HDL (Verilog/VHDL) generation from IR files.
 */
public class HdlGenerationHandler {

    private final ICodeGenerator verilogGenerator;
    private final IrGenerationHandler irHandler;
    private final IrLoader irLoader;
    private final CompilePipeline pipeline;

    @FunctionalInterface
    public interface IrLoader {
        org.eclipse.emf.ecore.resource.ResourceSet loadAllIrEntities(String irDir);
    }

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
        // TRAPS T78: the compile and the printers share the instantiator, the resource set and the generators'
        // per-run fields with every other request; see CompilerLock. Taken here, not by the caller (REFACTOR 2.4).
        return CompilerLock.call(() -> generateLocked(params));
    }

    private GenerateResult generateLocked(GenerateParams params) {
        GenerateResult result = new GenerateResult();
        List<String> generatedFiles = new ArrayList<>();

        try {
            irHandler.clearTrackingState();
            ServerUtils.debugLog("[HDL] generate() called for: " + params.getUri());

            // Select generator
            String target = params.getTarget();
            if (target == null || target.isEmpty()) {
                target = "verilog";
            }
            target = target.toLowerCase();

            if ("vhdl".equals(target)) {
                result.setSuccess(false);
                result.setMessage("VHDL output is part of the commercial Neosyn "
                        + "distribution. The open-source compiler targets Verilog.");
                return result;
            }
            ICodeGenerator generator = verilogGenerator;

            if (generator == null) {
                result.setSuccess(false);
                result.setMessage("Generator not available for target: " + target);
                return result;
            }

            // Target vendor (S181): vendor-specific generation rules. Absent = generic = today's HDL.
            String targetVendor = params.getTargetVendor();
            targetVendor = targetVendor == null || targetVendor.isEmpty()
                    ? ICodeGenerator.TARGET_GENERIC : targetVendor.toLowerCase();
            if (!ICodeGenerator.TARGET_VENDORS.contains(targetVendor)) {
                result.setSuccess(false);
                result.setMessage("Unknown target vendor: " + params.getTargetVendor()
                        + " (expected one of " + String.join(", ", ICodeGenerator.TARGET_VENDORS) + ")");
                return result;
            }

            // Clock periods for the constraints file (#252): the CLI checks its own spelling, the editor's
            // setting arrives as a JSON object and is checked here.
            String badPeriod = ClockConstraints.invalid(params.getClockPeriods());
            if (badPeriod != null) {
                result.setSuccess(false);
                result.setMessage(badPeriod);
                return result;
            }

            // Get file path and project root
            String fileUri = params.getUri();
            if (fileUri == null || fileUri.isEmpty()) {
                result.setSuccess(false);
                result.setMessage("No file URI provided");
                return result;
            }

            String filePath = ServerUtils.convertUriToPath(fileUri);
            if (filePath == null) {
                result.setSuccess(false);
                result.setMessage("Invalid file URI");
                return result;
            }

            // A directory that is no project itself but holds several (a workspace folder): no marker at
            // or above it, so the root fell back to its PARENT and every project was built into
            // `<parent>/verilog-gen`, outside the folder named (TRAPS T192). Each project now generates
            // on its own, into its own output, as generate-ir does (T191).
            Path asked = Paths.get(filePath);
            if (Files.isDirectory(asked) && !ServerUtils.inProject(asked)) {
                List<String> roots = ServerUtils.projectRootsOf(ServerUtils.walkCgUris(asked));
                if (roots.size() > 1) {
                    return generateEachProject(params, roots);
                }
            }

            CgSourceSet sources = CgSourceSet.forPath(filePath);
            String projectRoot = sources.root();
            ServerUtils.debugLog("[HDL] Project root: " + projectRoot);

            // Honor --output / outputDirectory if the caller supplied one;
            // otherwise default to <projectRoot>/{verilog,vhdl}-gen via the
            // generator's internal `<target>-gen/` suffix on projectRoot.
            String hdlOutputDir;
            String overrideDir = params.getOutputDirectory();
            if (overrideDir != null && !overrideDir.isEmpty()) {
                File overrideFile = new File(overrideDir);
                if (!overrideFile.isAbsolute()) {
                    overrideFile = new File(projectRoot, overrideDir);
                }
                hdlOutputDir = overrideFile.getAbsolutePath();
                ServerUtils.debugLog("[HDL] Output dir override: " + hdlOutputDir);
            } else {
                hdlOutputDir = projectRoot;
            }

            // Clean existing HDL output
            String targetGenDir = hdlOutputDir + File.separator + target + "-gen";
            ServerUtils.cleanDirectory(targetGenDir);

            generator.setOutputFolder(hdlOutputDir);

            // IR for the whole source set, then the blocking check over what this run emits
            // (REFACTOR 2.3a: the steps, and why each is where it is, live in CompilePipeline).
            CompileOutcome compiled = pipeline.compile(sources, filePath);
            String irDir = compiled.irDir;
            List<String> allIrFiles = compiled.irFiles;
            if (compiled.refused()) {
                List<String> targetErrors = compiled.errors;
                Set<String> filesWithErrors = compiled.filesWithErrors;
                String named = compiled.target.getFileName().toString();
                boolean onlyNamed = compiled.namedUri != null && filesWithErrors.size() == 1
                        && filesWithErrors.contains(named);
                result.setSuccess(false);
                result.setErrors(new ArrayList<>(targetErrors));
                result.setMessage(onlyNamed
                        ? "Cannot generate HDL for " + named + ": " + targetErrors.size()
                          + " compile error(s) — fix them first."
                        : "Cannot generate HDL: " + targetErrors.size() + " compile error(s) in "
                          + filesWithErrors.size() + " file(s) (" + String.join(", ", filesWithErrors)
                          + ") — fix them first"
                          + (compiled.namedUri != null ? "; generate builds every file of the project." : "."));
                for (String err : targetErrors) {
                    Diagnostics.print(err);
                }
                ServerUtils.debugLog("[HDL] Aborting: " + targetErrors.size()
                        + " compile error(s) in " + filesWithErrors.size() + " file(s)");
                return result;
            }

            // After the compile-error check, not before it: with no IR at all, the message used to be only
            // "No IR files generated - check for compilation errors" and the errors themselves were never
            // printed (TRAPS T61: `y cannot be resolved` went unsaid).
            if (allIrFiles.isEmpty()) {
                // The compile errors were reported above, so this is a source set with nothing to emit: only
                // constants or types, no task or network (S231, found while measuring T90). It said "check
                // for compilation errors" -- there were none -- and the kit's hint for that wording says
                // the design failed to compile.
                result.setSuccess(false);
                result.setMessage("Nothing to generate: "
                        + (compiled.namedUri != null ? compiled.target.getFileName() + " declares" : "these files declare")
                        + " no task or network, only constants or types. They are written with a design that uses them:"
                        + " generate that design's file.");
                return result;
            }

            // Load all IR entities
            org.eclipse.emf.ecore.resource.ResourceSet sharedResourceSet = irLoader.loadAllIrEntities(irDir);

            // Collect entities and units
            Set<Entity> allEntities = new LinkedHashSet<>();
            Set<Unit> units = new LinkedHashSet<>();

            for (Resource res : sharedResourceSet.getResources()) {
                if (!res.getContents().isEmpty()) {
                    EObject obj = res.getContents().get(0);
                    if (obj instanceof Unit) {
                        units.add((Unit) obj);
                    } else if (obj instanceof Entity) {
                        allEntities.add((Entity) obj);
                    }
                }
            }

            ServerUtils.debugLog("[HDL] Found " + allEntities.size() + " entities, " + units.size() + " units");

            // A C⏚ entity is namespaced by its package, but Verilog has ONE FLAT
            // global module namespace (and VHDL one entity namespace per library), and
            // both backends name the emitted module by SIMPLE name. Two entities with
            // the same simple name in different packages therefore emit two different
            // `module Foo` into a single output tree — a deliverable no Verilog tool
            // will compile: verilator binds one and reports PINNOTFOUND on the other's
            // pins; iverilog reports "already been declared in this scope". Until now
            // that shipped silently behind "Success! Generated N files."
            //
            // This is the only point that sees every name about to be emitted with
            // nothing yet written, so the check belongs here rather than in a backend.
            // It also catches ghost entities resurrected from stale .ir whose source no
            // longer exists, which is how the collision reached three shipped IP cores.
            Map<String, Set<String>> bySimpleName = new LinkedHashMap<>();
            for (Entity entity : allEntities) {
                String simple = entity.getSimpleName();
                String qualified = entity.getName();
                if (simple == null || qualified == null) {
                    continue;
                }
                bySimpleName.computeIfAbsent(simple, k -> new LinkedHashSet<>()).add(qualified);
            }
            List<String> nameCollisions = new ArrayList<>();
            for (Map.Entry<String, Set<String>> entry : bySimpleName.entrySet()) {
                if (entry.getValue().size() > 1) {
                    nameCollisions.add(entry.getKey() + "': " + String.join(", ", entry.getValue()));
                }
            }
            if (!nameCollisions.isEmpty()) {
                List<String> collisionErrors = new ArrayList<>();
                for (String collision : nameCollisions) {
                    String msg = "Duplicate HDL module name '" + collision
                            + ". C⏚ namespaces these by package, but Verilog and VHDL do not: "
                            + "both would emit the same module name into one output tree, which no "
                            + "Verilog tool can compile. Rename one of the entities. (If one of the "
                            + "names above has no source file any more, delete the project's .ir "
                            + "directory \u2014 it is being re-emitted from stale IR.)";
                    collisionErrors.add(msg);
                    Diagnostics.print(msg);
                }
                result.setSuccess(false);
                result.setErrors(collisionErrors);
                result.setMessage("Cannot generate HDL: " + nameCollisions.size()
                        + " duplicate module name(s) across packages \u2014 the output would not compile.");
                ServerUtils.debugLog("[HDL] Aborting: " + nameCollisions.size() + " module-name collision(s)");
                return result;
            }

            // `top`: resolve it before anything is written, so a wrong name costs nothing
            String topName = null;
            if (params.getTop() != null && !params.getTop().isEmpty()) {
                String wanted = params.getTop();
                List<String> matches = new ArrayList<>();
                for (Entity entity : allEntities) {
                    String qualified = entity.getName();
                    if (qualified != null && (qualified.equals(wanted) || qualified.endsWith("." + wanted))) {
                        matches.add(qualified);
                    }
                }
                if (matches.size() != 1) {
                    List<String> names = new ArrayList<>();
                    for (Entity entity : allEntities) {
                        if (entity.getName() != null && !entity.getName().startsWith("std.")) {
                            names.add(entity.getSimpleName());
                        }
                    }
                    java.util.Collections.sort(names);
                    String msg = matches.isEmpty()
                            ? "No entity named '" + wanted + "' to use as top. Entities: " + String.join(", ", names)
                            : "'" + wanted + "' names several entities: " + String.join(", ", matches)
                                    + " \u2014 give the qualified name";
                    result.setSuccess(false);
                    result.getErrors().add(msg);
                    result.setMessage("Cannot generate HDL: " + msg);
                    return result;
                }
                topName = matches.get(0);
            }

            // Up-front backend hook (as fullBuild does): mark direct held-producer stream links
            // across every network BEFORE transforming any entity — here the entities are a flat
            // set, so a leaf actor can be transformed before its parent network. prepare() only
            // acts on DPNs and is idempotent, so calling it for every entity is safe.
            for (Entity entity : allEntities) {
                generator.prepare(entity);
            }
            // TRAPS T206: a design's own stream outputs face a standard valid/ready consumer
            generator.prepareRoots(allEntities);

            // TRAPS T224: a ring of held stream links (a request/answer pair between two tasks) makes
            // the generated `ready` signals a combinational loop -- an HDL simulator never advances
            // time and synthesis rejects it, while the bytecode simulator passes. Refuse it before
            // anything is written, with the fix, rather than emit HDL that cannot work. The founder
            // chose an explicit FIFO over a hidden buffer or a slower handshake (2026-11-07).
            List<String> readyLoops = generator.checkRoots(allEntities);
            if (!readyLoops.isEmpty()) {
                for (String msg : readyLoops) {
                    Diagnostics.print(msg);
                }
                result.setSuccess(false);
                result.setErrors(new ArrayList<>(readyLoops));
                // The whole text, not a count: the `Error:` line is what the kit passes to a model,
                // and without the port names and the fix it cannot act on it.
                result.setMessage("Cannot generate HDL: " + String.join(" ", readyLoops));
                ServerUtils.debugLog("[HDL] Aborting: " + readyLoops.size() + " ready loop(s)");
                return result;
            }

            // TRAPS T70. An entity whose TRANSFORM threw is half-built: the backend will
            // happily print it as a module with the right ports and a body that drives
            // nothing, which elaborates, synthesises and computes nothing -- the same shape
            // as the SHA256 steps found in S173. The IR pass already knows which entities
            // those are; before this it told nobody, so `generate` emitted the dead module
            // and reported "Success! Generated N files." with exit 0.
            //
            // Note this catches a DIFFERENT class from the compile-error hard-fail above
            // (T62): that one rejects the SOURCE before generation, this one rejects an
            // entity that parsed and validated but failed to lower. The guard existed at
            // one site and not its sibling, which is the fourth instance of that pattern
            // this week (T59, T72, T74).
            // Design roots: non-test networks no other non-test entity instantiates. A vendor rule (the reset
            // release synchronizer) changes only these -- never a sub-network, never a testbench. Set on every
            // run, generic included: the generators are reused across requests. "Test" is SimTargetSelector.isTest
            // (property, name, or test package): checking the property alone put synchronizers into TopTest,
            // TestSha, net/tests/TestPhy and the test-only helper intel8088/test/InnerNet.
            Set<String> instantiated = new LinkedHashSet<>();
            for (Entity entity : allEntities) {
                if (entity instanceof com.neosyn.models.dpn.DPN
                        && !com.neosyn.core.util.SimTargetSelector.isTest(entity)) {
                    for (com.neosyn.models.dpn.Instance instance : ((com.neosyn.models.dpn.DPN) entity).getInstances()) {
                        String child = com.neosyn.models.util.BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
                        if (child != null) {
                            instantiated.add(child);
                        } else {
                            ServerUtils.debugLog("[HDL] design roots: unresolved instance "
                                    + instance.getName() + " in " + entity.getName());
                        }
                    }
                }
            }
            Set<String> designRoots = new LinkedHashSet<>();
            for (Entity entity : allEntities) {
                if (entity instanceof com.neosyn.models.dpn.DPN
                        && !com.neosyn.core.util.SimTargetSelector.isTest(entity)
                        && !instantiated.contains(entity.getName())) {
                    designRoots.add(entity.getName());
                }
            }
            // T312 (founder 11-28): DpnPrinter.resetActual gives an instance spanning 2+ clock domains the RAW reset
            // (no single domain is right for all of its flip-flops). Such a sub-network then synchronizes the
            // release itself, once per clock it uses, exactly like a root -- before this, every flip-flop inside
            // a multi-clock sub-network (MinerTi60's RgmiiMac) left reset asynchronously. Transitive: a multi-clock
            // instance inside it gets the same rule. Only networks of this run (a DPN in allEntities); built-ins
            // (AsynchronousFIFO, SynchronizerFF) keep their own reset handling. Generic: synchronizesResets is
            // false for every entity whatever this set holds, so the generic output is unchanged.
            Map<String, com.neosyn.models.dpn.DPN> networks = new HashMap<>();
            for (Entity entity : allEntities) {
                if (entity instanceof com.neosyn.models.dpn.DPN) {
                    networks.put(entity.getName(), (com.neosyn.models.dpn.DPN) entity);
                }
            }
            java.util.Deque<String> toVisit = new java.util.ArrayDeque<>(designRoots);
            while (!toVisit.isEmpty()) {
                com.neosyn.models.dpn.DPN parent = networks.get(toVisit.pop());
                if (parent == null) {
                    continue;
                }
                for (com.neosyn.models.dpn.Instance instance : parent.getInstances()) {
                    String child = com.neosyn.models.util.BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
                    com.google.gson.JsonObject clocks = instance.getProperties() == null ? null
                            : instance.getProperties().getAsJsonObject(com.neosyn.core.IProperties.PROP_CLOCKS);
                    if (child == null || clocks == null || !networks.containsKey(child)
                            || com.neosyn.core.util.SimTargetSelector.isTest(networks.get(child))) {
                        continue;
                    }
                    Set<String> domains = new HashSet<>();
                    clocks.entrySet().forEach(e -> domains.add(e.getValue().getAsString()));
                    if (domains.size() > 1 && designRoots.add(child)) {
                        toVisit.push(child);
                    }
                }
            }
            generator.setTarget(targetVendor, designRoots);
            ServerUtils.debugLog("[HDL] target vendor " + targetVendor + ", synchronizing networks (roots + T312 multi-clock sub-networks) " + designRoots);

            java.util.Set<String> transformFailed = irHandler.getFailedTransformEntities();
            List<String> failedEntities = new ArrayList<>();
            for (String err : irHandler.getTransformErrors()) {
                if (!result.getErrors().contains(err)) {
                    result.getErrors().add(err);
                }
            }
            for (Entity entity : allEntities) {
                if (transformFailed.contains(entity.getName())) {
                    String summary = entity.getName() + ": skipped — its transform failed "
                        + "(emitting it would produce a module that drives nothing)";
                    Diagnostics.print(summary);
                    failedEntities.add(summary);
                    continue;
                }
                try {
                    generator.transform(entity);
                    generator.print(entity);

                    String hdlPath = hdlOutputDir + File.separator +
                        generator.getName().toLowerCase() + "-gen" + File.separator +
                        entity.getName().replace('.', File.separatorChar) + "." +
                        generator.getFileExtension();
                    generatedFiles.add(hdlPath);

                    // Generate testbench for test entities.
                    //
                    // TRAPS T108. This was `simpleName.contains("Test")` -- a substring match on
                    // the NAME, failing open and silently. A design declaring
                    // `properties { test: { terminate: ... } }` under any other name generated
                    // its design files, NO testbench at all, and reported
                    // "Success! Generated N files."
                    //
                    // That refused the product's OWN documented convention: the canonical
                    // testbench pattern names the network `<Design>_test`, which contains no
                    // capital-T "Test". Measured 2026-09-20: 38 such networks across cg-ip-cores
                    // and tools/cg-agent-kit, including all 18 agent-kit example networks, could
                    // not produce a testbench on any released build -- so their iverilog leg had
                    // never run. `Counter_test`, which declares a `test` property AND follows the
                    // convention, produced 8 files and zero .tb.v.
                    //
                    // SimTargetSelector already encodes the rule the rest of the product uses;
                    // the HDL path simply never called it. Deliberately NOT isTest(), whose third
                    // convention (a `test`/`tests` package segment) would emit a testbench for
                    // every helper entity that only lives beside one.
                    if (SimTargetSelector.isTestbench(entity) || SimTargetSelector.isTestByName(entity)) {
                        generator.printTestbench(entity);
                        // TRAPS T76. This used to REBUILD the path by convention --
                        // `<out>/verilog-gen/<entity>.tb.v` -- while printTestbench actually
                        // writes to `<out>/testbench/<entity>.tb.v`. Measured on cg-ip-cores:
                        // 0 *.tb.v under any verilog-gen/, 451 under testbench/. So every
                        // testbench in "Generated N HDL file(s)" was a path that did not
                        // exist, and the IDE's iverilog/GHDL lookup searched the reported
                        // tree and found nothing. Report where it IS; if that ever moves,
                        // the existsSync check makes the report follow rather than lie.
                        String tbRel = entity.getName().replace('.', File.separatorChar)
                            + ".tb." + generator.getFileExtension();
                        String tbInTestbench = hdlOutputDir + File.separator + "testbench"
                            + File.separator + tbRel;
                        String tbInGenDir = hdlOutputDir + File.separator +
                            generator.getName().toLowerCase() + "-gen" + File.separator + tbRel;
                        generatedFiles.add(new java.io.File(tbInTestbench).exists()
                            ? tbInTestbench : tbInGenDir);
                    }
                } catch (Exception e) {
                    ServerUtils.debugLog("[HDL] Error processing " + entity.getName() + ": " + e.getMessage());
                    // Without this, "Success! Generated N files." hides the fact
                    // that some entities silently produced no .v / .vhd — and the
                    // network instantiating them ends up with phantom modules.
                    String summary = entity.getName() + ": " + e.getClass().getSimpleName()
                            + " — " + e.getMessage();
                    Diagnostics.print("HDL emit error in " + summary);
                    if (System.getProperty("neosyn.debug.hdl") != null) {
                        e.printStackTrace();
                    }
                    failedEntities.add(summary);
                    result.getErrors().add(summary);
                }
            }

            // Process units
            for (Unit unit : units) {
                // TRAPS T90: a unit (a file's constants, a bundle) was written and never listed, so
                // "Generated N files" did not match the tree; list it with the entities.
                try {
                    generator.transform(unit);
                    generator.print(unit);
                    String unitPath = targetGenDir + File.separator
                        + unit.getName().replace('.', File.separatorChar) + "." + generator.getFileExtension();
                    if (!generatedFiles.contains(unitPath)) {
                        generatedFiles.add(unitPath);
                    }
                } catch (Exception e) {
                    ServerUtils.debugLog("[HDL] Error processing unit: " + e.getMessage());
                }
            }

            generator.copyLibraries();
            if (topName != null) {
                List<String> written = new ArrayList<>();
                for (Entity entity : allEntities) {
                    written.add(entity.getName());
                }
                for (Unit unit : units) {
                    written.add(unit.getName());
                }
                pruneToTop(targetGenDir, generator.getFileExtension(), topName, written, generatedFiles);
            } else {
                pruneUnusedStdFiles(targetGenDir, hdlOutputDir + File.separator + "testbench", generatedFiles);
            }

            // Timing constraints beside each top's HDL (#252 step 1): a create_clock per clock port. A top is what
            // the vendor rule calls a design root -- non-test, no non-test network instantiates it (its testbench
            // may) -- for a task as well as a network, so a lone task file gets one too. The std library modules
            // are emitted whole (pruned later), never as tops.
            // An inline task of a test network (`m = new task {...}` -> <Net>_m) is part of that test, not a top.
            Set<String> testInline = new LinkedHashSet<>();
            for (Entity entity : allEntities) {
                if (entity instanceof com.neosyn.models.dpn.DPN && SimTargetSelector.isTest(entity)) {
                    for (com.neosyn.models.dpn.Instance instance : ((com.neosyn.models.dpn.DPN) entity).getInstances()) {
                        String child = com.neosyn.models.util.BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
                        if ((entity.getName() + "_" + instance.getName()).equals(child)) {
                            testInline.add(child);
                        }
                    }
                }
            }
            List<Entity> rootEntities = new ArrayList<>();
            for (Entity entity : allEntities) {
                if (!SimTargetSelector.isTest(entity) && !instantiated.contains(entity.getName())
                        && !testInline.contains(entity.getName())
                        && !entity.getName().startsWith("std.")      // the library (RAM, FIFO, ...) is never a top
                        && !transformFailed.contains(entity.getName())
                        && (topName == null || topName.equals(entity.getName()))) {   // --top: only that one
                    rootEntities.add(entity);
                }
            }
            // Step 2: the crossings are found by walking each top's instances down through its sub-networks.
            Map<String, Entity> byName = new HashMap<>();
            for (Entity entity : allEntities) {
                byName.put(entity.getName(), entity);
            }
            try {
                generatedFiles.addAll(ClockConstraints.write(targetGenDir, targetVendor, rootEntities,
                        params.getClockPeriods(), result.getWarnings(), byName::get));
            } catch (IOException e) {
                result.getErrors().add("constraints file: " + e.getMessage());
            }

            // TRAPS T28: list the included / used package files too, and say what the reading tool needs
            result.setNotes(HdlDependencies.complete(targetGenDir, "verilog".equals(target), generatedFiles));

            // Success now MIRRORS IrGenerationHandler:316 (`setSuccess(allErrors.isEmpty())`).
            // It used to be an unconditional `true`, so a run that skipped entities still
            // reported success and the CLI exited 0 over a design it had rejected (T70).
            result.setSuccess(result.getErrors().isEmpty() && failedEntities.isEmpty());
            String msg = "Generated " + generatedFiles.size() + " HDL file(s)";
            if (!failedEntities.isEmpty()) {
                msg += "; " + failedEntities.size() + " entity/entities skipped due to compiler errors (see stderr)";
            }
            result.setMessage(msg);
            result.setGeneratedFiles(generatedFiles);
            ServerUtils.debugLog("[HDL] Completed: " + generatedFiles.size() + " files, " + failedEntities.size() + " failed");

        } catch (Exception e) {
            result.setSuccess(false);
            result.setMessage("Error generating HDL: " + e.getMessage());
            ServerUtils.debugLog("[HDL] ERROR: " + e.getMessage());
            e.printStackTrace(System.err);
        } finally {
            // no-op unless a path out of the try skipped the release below the blocking check
            irHandler.releaseTransformPrints(true);
        }

        return result;
    }

    /**
     * generate for each project in turn, each into its own {@code <target>-gen/}; one result for them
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
            if (overrideDir != null && !overrideDir.isEmpty()) {
                one.setOutputDirectory(new File(overrideDir).isAbsolute()
                        ? new File(overrideDir, name).getPath() : overrideDir);
            }
            GenerateResult r = generate(one);
            if (r.getGeneratedFiles() != null) {
                files.addAll(r.getGeneratedFiles());
            }
            if (r.getErrors() != null) {
                errors.addAll(r.getErrors());
            }
            if (r.getWarnings() != null) {
                warnings.addAll(r.getWarnings());
            }
            if (r.getNotes() != null) {
                notes.addAll(r.getNotes());
            }
            if (!r.isSuccess()) {
                failed.add(name + ": " + r.getMessage());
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

    /**
     * Removes the standard-library files (under {@code <target>-gen/std/}) that the design does
     * not use. Every entity loaded into the project is printed, the built-in library declarations
     * included, and printing a built-in copies its RTL -- so every output carried SIX std/ files
     * even for a design that used none: (c) Neosyn files the customer did not need and could
     * redistribute by accident (user report), and noise in every file list.
     *
     * A std/ file is kept when its module name appears, as a whole word, in a design file, a
     * testbench, or another kept std/ file (a FIFO pulls in its RAM). A mention in a comment only
     * KEEPS a file, which is safe; a real reference can never be missed.
     *
     * A removed file also leaves {@code generatedFiles}: "Success! Generated N files." and the
     * list under it are read by people and by scripts, and they used to name std/ files that were
     * no longer on disk.
     */
    static void pruneUnusedStdFiles(String targetGenDir, String testbenchDir, List<String> generatedFiles) {
        Path gen = Paths.get(targetGenDir);
        Path std = gen.resolve("std");
        if (!Files.isDirectory(std)) {
            return;
        }
        try {
            List<Path> libs = new ArrayList<>();
            List<Path> roots = new ArrayList<>();
            try (java.util.stream.Stream<Path> all = Files.walk(gen)) {
                all.filter(Files::isRegularFile).forEach(f -> (f.startsWith(std) ? libs : roots).add(f));
            }
            Path tb = Paths.get(testbenchDir);
            if (Files.isDirectory(tb)) {
                try (java.util.stream.Stream<Path> all = Files.walk(tb)) {
                    all.filter(Files::isRegularFile).forEach(roots::add);
                }
            }
            java.util.Set<Path> kept = referenced(roots, libs);
            for (Path f : libs) {
                if (!kept.contains(f)) {
                    Files.deleteIfExists(f);
                    Path removed = f.toAbsolutePath().normalize();
                    generatedFiles.removeIf(s -> Paths.get(s).toAbsolutePath().normalize().equals(removed));
                    ServerUtils.debugLog("[HDL] Unused standard-library file removed: " + f);
                }
            }
            removeEmptyDirs(std, true);
        } catch (IOException e) {
            ServerUtils.debugLog("[HDL] std pruning skipped: " + e.getMessage());
        }
    }

    /**
     * {@code --top}: keeps the top entity's file and what it uses, as {@link #pruneUnusedStdFiles}
     * does for std/, and removes every other file THIS run wrote -- never a file it did not write,
     * since the output directory defaults to the project root. A testbench stays when its entity
     * does. The dropped files also leave {@code generatedFiles}.
     */
    static void pruneToTop(String targetGenDir, String extension, String topName, List<String> written,
            List<String> generatedFiles) {
        Path gen = Paths.get(targetGenDir);
        try {
            List<Path> candidates = new ArrayList<>();
            for (String name : written) {
                Path f = gen.resolve(name.replace('.', File.separatorChar) + "." + extension);
                if (Files.isRegularFile(f)) {
                    candidates.add(f);
                }
            }
            Path std = gen.resolve("std");
            if (Files.isDirectory(std)) {
                try (java.util.stream.Stream<Path> all = Files.walk(std)) {
                    all.filter(Files::isRegularFile).filter(f -> !candidates.contains(f)).forEach(candidates::add);
                }
            }
            Path top = gen.resolve(topName.replace('.', File.separatorChar) + "." + extension);
            java.util.Set<Path> kept = referenced(java.util.Collections.singletonList(top), candidates);
            kept.add(top);
            java.util.Set<String> keptModules = new java.util.HashSet<>();
            for (Path f : kept) {
                keptModules.add(moduleName(f));
            }
            for (Path f : candidates) {
                if (!kept.contains(f)) {
                    Files.deleteIfExists(f);
                }
            }
            // testbenches (<Entity>.tb.<ext>) follow their entity
            for (java.util.Iterator<String> it = generatedFiles.iterator(); it.hasNext();) {
                Path f = Paths.get(it.next());
                String module = moduleName(f);
                if (module.endsWith(".tb")) {
                    module = module.substring(0, module.length() - 3);
                }
                if (!keptModules.contains(module)) {
                    Files.deleteIfExists(f);
                    it.remove();
                }
            }
            removeEmptyDirs(gen, false);
        } catch (IOException e) {
            ServerUtils.debugLog("[HDL] top pruning skipped: " + e.getMessage());
        }
    }

    /**
     * The candidates whose module name appears as a whole word in a root or in another referenced
     * candidate (a FIFO pulls in its RAM). A mention in a comment only KEEPS a file, which is safe; a
     * real reference can never be missed. Module name = file name, as both back ends emit it.
     */
    private static java.util.Set<Path> referenced(List<Path> roots, List<Path> candidates) throws IOException {
        java.util.Map<String, List<Path>> byModule = new java.util.HashMap<>();
        for (Path f : candidates) {
            byModule.computeIfAbsent(moduleName(f), k -> new ArrayList<>()).add(f);
        }
        java.util.Set<Path> kept = new java.util.HashSet<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.Deque<Path> todo = new java.util.ArrayDeque<>(roots);
        while (!todo.isEmpty()) {
            Path next = todo.pop();
            if (!Files.isRegularFile(next)) {
                continue;
            }
            String text = new String(Files.readAllBytes(next), java.nio.charset.StandardCharsets.UTF_8);
            for (java.util.Map.Entry<String, List<Path>> e : byModule.entrySet()) {
                if (!seen.contains(e.getKey())
                        && java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(e.getKey()) + "\\b")
                                .matcher(text).find()) {
                    seen.add(e.getKey());
                    kept.addAll(e.getValue());
                    todo.addAll(e.getValue());          // a kept file may need others
                }
            }
        }
        return kept;
    }

    private static String moduleName(Path f) {
        return f.getFileName().toString().replaceFirst("\\.[^.]+$", "");
    }

    /** Drops now-empty directories under the given one, deepest first, and itself if asked. */
    private static void removeEmptyDirs(Path root, boolean itself) throws IOException {
        try (java.util.stream.Stream<Path> dirs = Files.walk(root)) {
            dirs.filter(Files::isDirectory).filter(d -> itself || !d.equals(root))
                    .sorted(java.util.Comparator.reverseOrder()).forEach(d -> {
                try (java.util.stream.Stream<Path> inside = Files.list(d)) {
                    if (!inside.findAny().isPresent()) {
                        Files.delete(d);
                    }
                } catch (IOException ignored) {
                    // leave it
                }
            });
        }
    }
}
