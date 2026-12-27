/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.core.ICodeGenerator;
import com.neosyn.core.util.SimTargetSelector;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Unit;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;

/**
 * One HDL generation request. Each step either lets the run go on (returns true) or has already put the
 * reason in the result (returns false), so {@link #execute} reads as the list of things that must hold
 * before and while the files are written.
 */
final class HdlGenerationRun {

	private final ICodeGenerator verilogGenerator;
	private final IrGenerationHandler irHandler;
	private final HdlGenerationHandler.IrLoader irLoader;
	private final CompilePipeline pipeline;
	private final GenerateParams params;
	private final GenerateResult result;
	private final List<String> generatedFiles = new ArrayList<>();
	private final List<String> failedEntities = new ArrayList<>();
	private final Set<Entity> allEntities = new LinkedHashSet<>();
	private final Set<Unit> units = new LinkedHashSet<>();

	private String target;
	private ICodeGenerator generator;
	private String targetVendor;
	private String filePath;
	private List<String> projectRoots;
	private CgSourceSet sources;
	private String projectRoot;
	private String hdlOutputDir;
	private String targetGenDir;
	private String irDir;
	private String topName;
	private HdlDesignRoots designRoots;
	private Set<String> transformFailed;

	HdlGenerationRun(ICodeGenerator verilogGenerator, IrGenerationHandler irHandler,
			HdlGenerationHandler.IrLoader irLoader, CompilePipeline pipeline, GenerateParams params,
			GenerateResult result) {
		this.verilogGenerator = verilogGenerator;
		this.irHandler = irHandler;
		this.irLoader = irLoader;
		this.pipeline = pipeline;
		this.params = params;
		this.result = result;
	}

	/**
	 * Returns the roots of the projects the request names when it points at a folder that holds several
	 * of them (each is then generated on its own), or null for an ordinary single-project request.
	 */
	List<String> projectRoots() {
		return projectRoots;
	}

	/** Runs the steps in order and leaves the verdict in the result. */
	void execute() throws Exception {
		irHandler.clearTrackingState();
		ServerUtils.debugLog("[HDL] generate() called for: " + params.getUri());

		// Everything up to here only looks at the request; nothing is written before it all holds.
		boolean requestIsValid = chooseGenerator() && checkTargetVendor() && checkClockPeriods() && locateProject();
		if (!requestIsValid || projectRoots != null) {
			return;
		}
		prepareOutputFolders();
		if (!compileSources()) {
			return;
		}

		loadIrEntities();
		boolean designIsSound = checkModuleNames() && resolveTop() && checkReadyLoops();
		if (!designIsSound) {
			return;
		}

		configureTargetVendor();
		emitEntities();
		emitUnits();
		generator.copyLibraries();
		pruneOutput();
		writeConstraints();

		// Listing the included / used package files too, and saying what the reading tool needs.
		result.setNotes(HdlDependencies.complete(targetGenDir, "verilog".equals(target), generatedFiles));
		recordVerdict();
	}

	/** Records an unsuccessful result and returns false, for the steps that refuse the request. */
	private boolean refuse(String message) {
		result.setSuccess(false);
		result.setMessage(message);
		return false;
	}

	// ---- 1. the request ----

	/** Verilog when the request names no target; VHDL is not part of this compiler. */
	private boolean chooseGenerator() {
		target = params.getTarget();
		if (target == null || target.isEmpty()) {
			target = "verilog";
		}
		target = target.toLowerCase();

		if ("vhdl".equals(target)) {
			return refuse("VHDL output is part of the commercial Neosyn distribution. "
					+ "The open-source compiler targets Verilog.");
		}
		generator = verilogGenerator;
		if (generator == null) {
			return refuse("Generator not available for target: " + target);
		}
		return true;
	}

	/** Reads the vendor-specific rule set; absent means generic, which is today's HDL. */
	private boolean checkTargetVendor() {
		targetVendor = params.getTargetVendor();
		targetVendor = targetVendor == null || targetVendor.isEmpty()
				? ICodeGenerator.TARGET_GENERIC : targetVendor.toLowerCase();
		if (!ICodeGenerator.TARGET_VENDORS.contains(targetVendor)) {
			return refuse("Unknown target vendor: " + params.getTargetVendor()
					+ " (expected one of " + String.join(", ", ICodeGenerator.TARGET_VENDORS) + ")");
		}
		return true;
	}

	/** Checks the clock periods for the constraints file: the editor's setting arrives as a JSON object. */
	private boolean checkClockPeriods() {
		String badPeriod = ClockConstraints.invalid(params.getClockPeriods());
		return badPeriod == null || refuse(badPeriod);
	}

	/** Finds the file, and the project it belongs to; notes a folder that holds several projects instead. */
	private boolean locateProject() throws IOException {
		String fileUri = params.getUri();
		if (fileUri == null || fileUri.isEmpty()) {
			return refuse("No file URI provided");
		}

		filePath = ServerUtils.convertUriToPath(fileUri);
		if (filePath == null) {
			return refuse("Invalid file URI");
		}

		// A directory that is no project itself but holds several (a workspace folder): no marker at
		// or above it, so the root fell back to its PARENT and every project was built into
		// `<parent>/verilog-gen`, outside the folder named. Each project now generates
		// on its own, into its own output, as generate-ir does.
		Path asked = Paths.get(filePath);
		if (Files.isDirectory(asked) && !ServerUtils.inProject(asked)) {
			List<String> roots = ServerUtils.projectRootsOf(ServerUtils.walkCgUris(asked));
			if (roots.size() > 1) {
				projectRoots = roots;
				return true;
			}
		}

		sources = CgSourceSet.forPath(filePath);
		projectRoot = sources.root();
		ServerUtils.debugLog("[HDL] Project root: " + projectRoot);
		return true;
	}

	// ---- 2. output folders and the compile ----

	/** Cleans what the last run wrote and points the generator at the output folder. */
	private void prepareOutputFolders() {
		// Honor --output / outputDirectory if the caller supplied one; otherwise default to
		// <projectRoot>/{verilog,vhdl}-gen via the generator's internal `<target>-gen/` suffix on projectRoot.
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

		targetGenDir = hdlOutputDir + File.separator + target + "-gen";
		ServerUtils.cleanDirectory(targetGenDir);
		// The source maps of the last run describe HDL that is gone (they are written when asked: --hdl-map).
		ServerUtils.cleanDirectory(hdlOutputDir + File.separator + ".hdlmap" /* SourceMap.HDLMAP_FOLDER */
				+ File.separator + target);

		generator.setOutputFolder(hdlOutputDir);
	}

	/** Makes IR for the whole source set, then refuses when anything this run emits has a blocking error. */
	private boolean compileSources() throws IOException {
		// The steps, and why each is where it is, live in CompilePipeline.
		CompileOutcome compiled = pipeline.compile(sources, filePath);
		irDir = compiled.irDir;
		if (compiled.refused()) {
			reportCompileErrors(compiled);
			return false;
		}

		// After the compile-error check, not before it: with no IR at all, the message used to be only
		// "No IR files generated - check for compilation errors" and the errors themselves were never
		// printed (`y cannot be resolved` went unsaid).
		if (compiled.irFiles.isEmpty()) {
			// The compile errors were reported above, so this is a source set with nothing to emit: only
			// constants or types, no task or network. It said "check for compilation errors" -- there were
			// none -- and the kit's hint for that wording says the design failed to compile.
			String subject = compiled.namedUri != null
					? compiled.target.getFileName() + " declares" : "these files declare";
			return refuse("Nothing to generate: " + subject
					+ " no task or network, only constants or types. They are written with a design that uses them:"
					+ " generate that design's file.");
		}
		return true;
	}

	/** Reports the blocking errors that stopped the run: in the result, and on the error stream. */
	private void reportCompileErrors(CompileOutcome compiled) {
		List<String> targetErrors = compiled.errors;
		Set<String> filesWithErrors = compiled.filesWithErrors;
		String named = compiled.target.getFileName().toString();
		boolean onlyNamed = compiled.namedUri != null && filesWithErrors.size() == 1
				&& filesWithErrors.contains(named);

		String message;
		if (onlyNamed) {
			message = "Cannot generate HDL for " + named + ": " + targetErrors.size()
					+ " compile error(s) — fix them first.";
		} else {
			String scope = compiled.namedUri != null ? "; generate builds every file of the project." : ".";
			message = "Cannot generate HDL: " + targetErrors.size() + " compile error(s) in "
					+ filesWithErrors.size() + " file(s) (" + String.join(", ", filesWithErrors)
					+ ") — fix them first" + scope;
		}
		result.setSuccess(false);
		result.setErrors(new ArrayList<>(targetErrors));
		result.setMessage(message);
		for (String error : targetErrors) {
			Diagnostics.print(error);
		}
		ServerUtils.debugLog("[HDL] Aborting: " + targetErrors.size()
				+ " compile error(s) in " + filesWithErrors.size() + " file(s)");
	}

	// ---- 3. the design ----

	/** Loads the IR the compile wrote and sorts what it holds into entities and units. */
	private void loadIrEntities() {
		ResourceSet sharedResourceSet = irLoader.loadAllIrEntities(irDir);
		for (Resource resource : sharedResourceSet.getResources()) {
			if (!resource.getContents().isEmpty()) {
				EObject root = resource.getContents().get(0);
				if (root instanceof Unit) {
					units.add((Unit) root);
				} else if (root instanceof Entity) {
					allEntities.add((Entity) root);
				}
			}
		}
		ServerUtils.debugLog("[HDL] Found " + allEntities.size() + " entities, " + units.size() + " units");
	}

	/**
	 * Refuses two entities with the same simple name in different packages. A C⏚ entity is namespaced by its
	 * package, but Verilog has ONE FLAT global module namespace (and VHDL one entity namespace per library),
	 * and both backends name the emitted module by SIMPLE name. The two would emit two different `module Foo`
	 * into a single output tree, which no Verilog tool will compile: verilator binds one and reports
	 * PINNOTFOUND on the other's pins; iverilog reports "already been declared in this scope". That once
	 * shipped silently behind "Success! Generated N files."
	 *
	 * <p>This is the only point that sees every name about to be emitted with nothing yet written, so the
	 * check belongs here rather than in a backend. It also catches ghost entities resurrected from stale .ir
	 * whose source no longer exists, which is how the collision reached three shipped IP cores.
	 */
	private boolean checkModuleNames() {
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
		if (nameCollisions.isEmpty()) {
			return true;
		}

		List<String> collisionErrors = new ArrayList<>();
		for (String collision : nameCollisions) {
			String message = "Duplicate HDL module name '" + collision
					+ ". C⏚ namespaces these by package, but Verilog and VHDL do not: "
					+ "both would emit the same module name into one output tree, which no "
					+ "Verilog tool can compile. Rename one of the entities. (If one of the "
					+ "names above has no source file any more, delete the project's .ir "
					+ "directory — it is being re-emitted from stale IR.)";
			collisionErrors.add(message);
			Diagnostics.print(message);
		}
		result.setSuccess(false);
		result.setErrors(collisionErrors);
		result.setMessage("Cannot generate HDL: " + nameCollisions.size()
				+ " duplicate module name(s) across packages — the output would not compile.");
		ServerUtils.debugLog("[HDL] Aborting: " + nameCollisions.size() + " module-name collision(s)");
		return false;
	}

	/** Resolves {@code top} before anything is written, so a wrong name costs nothing. */
	private boolean resolveTop() {
		String wanted = params.getTop();
		if (wanted == null || wanted.isEmpty()) {
			return true;
		}

		List<String> matches = new ArrayList<>();
		for (Entity entity : allEntities) {
			String qualified = entity.getName();
			if (qualified != null && (qualified.equals(wanted) || qualified.endsWith("." + wanted))) {
				matches.add(qualified);
			}
		}
		if (matches.size() == 1) {
			topName = matches.get(0);
			return true;
		}

		String message = matches.isEmpty()
				? "No entity named '" + wanted + "' to use as top. Entities: " + String.join(", ", userEntityNames())
				: "'" + wanted + "' names several entities: " + String.join(", ", matches)
						+ " — give the qualified name";
		result.setSuccess(false);
		result.getErrors().add(message);
		result.setMessage("Cannot generate HDL: " + message);
		return false;
	}

	/** Returns the sorted simple names of the entities that are not part of the standard library. */
	private List<String> userEntityNames() {
		List<String> names = new ArrayList<>();
		for (Entity entity : allEntities) {
			if (entity.getName() != null && !entity.getName().startsWith("std.")) {
				names.add(entity.getSimpleName());
			}
		}
		Collections.sort(names);
		return names;
	}

	/**
	 * Marks the stream links of every network, then refuses a ring of held links. The marking is an
	 * up-front backend hook (as fullBuild does) that must come BEFORE transforming any entity: the entities are
	 * a flat set here, so a leaf actor can be transformed before its parent network. It only acts on DPNs and
	 * is idempotent, so calling it for every entity is safe.
	 *
	 * <p>A ring of held stream links (a request/answer pair between two tasks) makes the generated `ready`
	 * signals a combinational loop: an HDL simulator never advances time and synthesis rejects it, while the
	 * bytecode simulator passes. The run is refused before anything is written, with the fix, rather than
	 * emitting HDL that cannot work. The choice was an explicit FIFO over a hidden buffer or a slower
	 * handshake (2026-11-07).
	 */
	private boolean checkReadyLoops() {
		for (Entity entity : allEntities) {
			generator.prepare(entity);
		}
		// A design's own stream outputs face a standard valid/ready consumer.
		generator.prepareRoots(allEntities);

		List<String> readyLoops = generator.checkRoots(allEntities);
		if (readyLoops.isEmpty()) {
			return true;
		}
		for (String message : readyLoops) {
			Diagnostics.print(message);
		}
		result.setSuccess(false);
		result.setErrors(new ArrayList<>(readyLoops));
		// The whole text, not a count: the `Error:` line is what the kit passes to a model,
		// and without the port names and the fix it cannot act on it.
		result.setMessage("Cannot generate HDL: " + String.join(" ", readyLoops));
		ServerUtils.debugLog("[HDL] Aborting: " + readyLoops.size() + " ready loop(s)");
		return false;
	}

	/**
	 * Tells the generator which networks a vendor rule applies to. Set on every run, generic included: the
	 * generators are reused across requests.
	 */
	private void configureTargetVendor() {
		designRoots = new HdlDesignRoots(allEntities);
		Set<String> synchronizing = designRoots.designRoots();
		generator.setTarget(targetVendor, synchronizing);
		generator.setSourceMaps(params.isSourceMap());
		ServerUtils.debugLog("[HDL] target vendor " + targetVendor
				+ ", synchronizing networks (roots + multi-clock sub-networks) " + synchronizing);
	}

	// ---- 4. the files ----

	/**
	 * Transforms and prints every entity. An entity whose TRANSFORM threw is half-built: the backend would
	 * happily print it as a module with the right ports and a body that drives nothing, which elaborates,
	 * synthesises and computes nothing, as a SHA256 step once did. The IR pass already knows which entities
	 * those are, so they are skipped here and named, rather than emitted as dead modules behind a
	 * "Success! Generated N files." with exit 0. This catches a DIFFERENT class from the compile-error
	 * hard-fail above: that one rejects the SOURCE before generation, this one rejects an entity that parsed
	 * and validated but failed to lower.
	 */
	private void emitEntities() {
		transformFailed = irHandler.getFailedTransformEntities();
		for (String error : irHandler.getTransformErrors()) {
			if (!result.getErrors().contains(error)) {
				result.getErrors().add(error);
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
				emitEntity(entity);
			} catch (Exception e) {
				recordEmitFailure(entity, e);
			}
		}
	}

	/** Transforms and prints one entity, and its testbench when it is a test. */
	private void emitEntity(Entity entity) throws Exception {
		generator.transform(entity);
		generator.print(entity);

		generatedFiles.add(genDirPath() + entity.getName().replace('.', File.separatorChar)
				+ "." + generator.getFileExtension());

		// A test is decided by SimTargetSelector, the rule the rest of the product uses. It was a substring
		// match on the NAME (`contains("Test")`), which failed open and silently: a design declaring
		// `properties { test: { terminate: ... } }` under any other name, or following the documented
		// `<Design>_test` convention, got its design files, NO testbench, and "Success! Generated N files."
		// Deliberately NOT isTest(), whose third convention (a `test`/`tests` package segment) would emit a
		// testbench for every helper entity that only lives beside one.
		if (SimTargetSelector.isTestbench(entity) || SimTargetSelector.isTestByName(entity)) {
			generator.printTestbench(entity);
			generatedFiles.add(testbenchPath(entity));
		}
	}

	/** Returns the folder the generator writes design files to, with a trailing separator. */
	private String genDirPath() {
		return hdlOutputDir + File.separator + generator.getName().toLowerCase() + "-gen" + File.separator;
	}

	/**
	 * Returns where the testbench of {@code entity} is. printTestbench writes to {@code <out>/testbench/},
	 * not to the {@code <out>/verilog-gen/} the path used to be rebuilt in by convention, so every testbench
	 * in "Generated N HDL file(s)" named a file that did not exist and the IDE's iverilog/GHDL lookup found
	 * nothing. The existence check makes the report follow the file if it ever moves, rather than lie.
	 */
	private String testbenchPath(Entity entity) {
		String relative = entity.getName().replace('.', File.separatorChar) + ".tb." + generator.getFileExtension();
		String inTestbenchDir = hdlOutputDir + File.separator + "testbench" + File.separator + relative;
		String inGenDir = genDirPath() + relative;
		return new File(inTestbenchDir).exists() ? inTestbenchDir : inGenDir;
	}

	/**
	 * Records an entity that failed to emit. Without it, "Success! Generated N files." hides the fact that
	 * some entities silently produced no .v / .vhd, and the network instantiating them ends up with phantom
	 * modules.
	 */
	private void recordEmitFailure(Entity entity, Exception e) {
		ServerUtils.debugLog("[HDL] Error processing " + entity.getName() + ": " + e.getMessage());
		String summary = entity.getName() + ": " + e.getClass().getSimpleName() + " — " + e.getMessage();
		Diagnostics.print("HDL emit error in " + summary);
		if (System.getProperty("neosyn.debug.hdl") != null) {
			e.printStackTrace();
		}
		failedEntities.add(summary);
		result.getErrors().add(summary);
	}

	/** Prints the units (a file's constants, a bundle) and lists them, so the count matches the tree. */
	private void emitUnits() {
		for (Unit unit : units) {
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
	}

	/** Drops the files the design does not need: all but {@code top}'s tree, or the unused std modules. */
	private void pruneOutput() {
		if (topName == null) {
			HdlPruner.pruneUnusedStdFiles(targetGenDir, hdlOutputDir + File.separator + "testbench", generatedFiles);
			return;
		}
		List<String> written = new ArrayList<>();
		for (Entity entity : allEntities) {
			written.add(entity.getName());
		}
		for (Unit unit : units) {
			written.add(unit.getName());
		}
		HdlPruner.pruneToTop(targetGenDir, generator.getFileExtension(), topName, written, generatedFiles);
	}

	/**
	 * Writes the timing constraints beside each top's HDL: a create_clock per clock port. The crossings are
	 * found by walking each top's instances down through its sub-networks.
	 */
	private void writeConstraints() {
		List<Entity> tops = designRoots.topEntities(topName, transformFailed);
		Map<String, Entity> byName = new HashMap<>();
		for (Entity entity : allEntities) {
			byName.put(entity.getName(), entity);
		}
		try {
			generatedFiles.addAll(ClockConstraints.write(targetGenDir, targetVendor, tops,
					params.getClockPeriods(), result.getWarnings(), byName::get));
		} catch (IOException e) {
			result.getErrors().add("constraints file: " + e.getMessage());
		}
	}

	/**
	 * Success mirrors the IR generation: it is false when any entity was skipped or failed. It used to be an
	 * unconditional true, so a run that skipped entities still reported success and the CLI exited 0 over a
	 * design it had rejected.
	 */
	private void recordVerdict() {
		result.setSuccess(result.getErrors().isEmpty() && failedEntities.isEmpty());
		String message = "Generated " + generatedFiles.size() + " HDL file(s)";
		if (!failedEntities.isEmpty()) {
			message += "; " + failedEntities.size() + " entity/entities skipped due to compiler errors (see stderr)";
		}
		result.setMessage(message);
		result.setGeneratedFiles(generatedFiles);
		ServerUtils.debugLog("[HDL] Completed: " + generatedFiles.size() + " files, "
				+ failedEntities.size() + " failed");
	}
}
