/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import static com.neosyn.core.ICoreConstants.FILE_EXT_IR;

import com.google.inject.Inject;
import com.google.inject.Provider;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.instantiation.CompilerLock;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.core.ICodeGenerator;
import com.neosyn.models.dpn.DpnPackage;
import com.neosyn.models.ir.impl.IrResourceFactoryImpl;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InlayHint;
import org.eclipse.lsp4j.InlayHintParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.SignatureHelpOptions;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.xtext.ide.server.LanguageServerImpl;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.resource.XtextResourceSet;

/**
 * Extended Language Server implementation with Neosyn-specific methods.
 * Provides FSM/Graph data for visualization and HDL/IR/Simulation capabilities.
 */
@Singleton
public class CgLanguageServerImpl extends LanguageServerImpl implements CgLanguageServer {

	// Static initialization
	static {
		Map<String, Object> extToFactoryMap = Resource.Factory.Registry.INSTANCE
				.getExtensionToFactoryMap();
		if (extToFactoryMap.get(FILE_EXT_IR) == null) {
			extToFactoryMap.put(FILE_EXT_IR, new IrResourceFactoryImpl());
		}
		@SuppressWarnings("unused")
		Object dpnPackage = DpnPackage.eINSTANCE;
	}

	@Inject
	private IInstantiator instantiator;

	@Inject
	@Named("Verilog")
	private ICodeGenerator verilogGenerator;

	@Inject
	private Provider<XtextResourceSet> resourceSetProvider;

	@Inject
	private org.eclipse.xtext.validation.IResourceValidator resourceValidator;

	@Inject
	private Provider<org.eclipse.xtext.validation.EValidatorRegistrar> eValidatorRegistrarProvider;

	@Inject
	private Provider<com.neosyn.cg.validation.CgValidator> cgValidatorProvider;

	@Inject
	@Named(org.eclipse.xtext.Constants.LANGUAGE_NAME)
	private String languageName;

	// The standalone CLI injector registers the EMF package but NOT the
	// declarative validator, so the injected ResourceValidatorImpl's
	// diagnostician consults a registry with no CgValidator and runs zero
	// @Checks — a port-width mismatch, generic-arg error, type error etc.
	// silently produced wrong HDL / a passing sim on `generate`/`simulate`.
	// (The LSP server uses a different launcher whose build pipeline registers
	// validators, so editor squiggles were unaffected.) buildCgDiagnostician()
	// constructs a language-aware diagnostician over a registry that has
	// CgValidator; this flag makes that one-time build idempotent.
	private boolean validatorWired = false;

	// Handlers (lazy initialization)
	private IrGenerationHandler irHandler;
	private HdlGenerationHandler hdlHandler;
	private LanguageClient languageClient;

	// The language server only: the compiler of generate, simulate and the views. It is a second instance
	// of this class from a second injector, so it shares no instantiator, validator, generator or resource
	// set with the editor. Null on the command line, which compiles with this instance.
	private Supplier<CgLanguageServerImpl> compilerFactory;
	private CgLanguageServerImpl compiler;

	// The sources of the request running on this thread, set in the compiler only (see CompileSnapshot).
	private final ThreadLocal<XtextResourceSet> requestResources = new ThreadLocal<>();

	@Inject
	private IResourceFactory resourceFactory;

	// Shared XtextResourceSet for the fallback resource path. A single set lets
	// Xtext resolve cross-file proxies (e.g. imported bundle constants); a fresh
	// per-call set leaves every file isolated and cross-file refs unresolved.
	private XtextResourceSet sharedFallbackResourceSet;

	@Override
	public void connect(LanguageClient client) {
		super.connect(client);
		this.languageClient = client;
	}

	/** Compiles the requests of the editor with the server that {@code factory} creates on first use. */
	void compileWith(Supplier<CgLanguageServerImpl> factory) {
		this.compilerFactory = factory;
	}

	private synchronized CgLanguageServerImpl compiler() {
		if (compiler == null) {
			compiler = compilerFactory.get();
			compiler.connect(languageClient);
		}
		return compiler;
	}

	/**
	 * Runs {@code job} with the compiler. In the language server: after the pending edits are applied, on a
	 * copy of the open documents taken then, so an edit made meanwhile neither fails the job nor changes it.
	 */
	private <T> CompletableFuture<T> compile(Function<CgLanguageServerImpl, T> job) {
		if (compilerFactory == null) {
			return afterPendingBuild().thenApplyAsync(x -> job.apply(this));
		}
		return afterPendingBuild().thenApply(x -> ((CgWorkspaceManager) getWorkspaceManager()).openTexts())
				.thenApplyAsync(texts -> compiler().onSources(texts, job));
	}

	private <T> T onSources(Map<URI, String> openTexts, Function<CgLanguageServerImpl, T> job) {
		requestResources.set(CompileSnapshot.resourceSet(resourceSetProvider.get(), resourceFactory, openTexts));
		try {
			return job.apply(this);
		} finally {
			requestResources.remove();
			// Frees what the compile mapped. When another compile holds the lock, it replaces it anyway.
			if (CompilerLock.tryLock()) {
				try {
					instantiator.clearData();
				} finally {
					CompilerLock.unlock();
				}
			}
		}
	}

	private synchronized IrGenerationHandler getIrHandler() {
		if (irHandler == null) {
			irHandler = new IrGenerationHandler(instantiator, this::getResource);
			// Set up validation helper with the injected validator, plus a
			// language-aware diagnostician so the CLI path actually runs @Checks.
			ValidationHelper validationHelper = new ValidationHelper(resourceValidator);
			Diagnostician d = buildCgDiagnostician();
			if (d != null) {
				validationHelper.setDiagnostician(d);
			}
			irHandler.setValidationHelper(validationHelper);
		}
		return irHandler;
	}

	/**
	 * Build a {@link Diagnostician} that runs the declarative
	 * {@link com.neosyn.cg.validation.CgValidator} (and its @ComposedChecks:
	 * ImportUri / NamesAreUnique / Expression / Structural / Warning) on a C⏚
	 * model. See {@link #validatorWired}. The same one the editor uses
	 * ({@link CgDiagnostician}: private nsURI-tolerant registry + a context
	 * carrying {@code CURRENT_LANGUAGE_NAME}, the reason
	 * {@code IResourceValidator} returned zero issues on the CLI path).
	 * Cached after first build; best-effort — a failure returns null and the
	 * ValidationHelper falls back to its (no-@Check) legacy path rather than
	 * breaking {@code generate}/{@code simulate}.
	 */
	private Diagnostician cgDiagnostician;

	private Diagnostician buildCgDiagnostician() {
		if (validatorWired) {
			return cgDiagnostician;
		}
		validatorWired = true;
		try {
			cgDiagnostician = CgDiagnostician.create(eValidatorRegistrarProvider.get(),
					cgValidatorProvider.get(), languageName);
		} catch (Exception e) {
			ServerUtils.debugLog("[Validation] could not build CgValidator diagnostician: " + e.getMessage());
			cgDiagnostician = null;
		}
		return cgDiagnostician;
	}

	private synchronized HdlGenerationHandler getHdlHandler() {
		if (hdlHandler == null) {
			hdlHandler = new HdlGenerationHandler(verilogGenerator,
					getIrHandler(), this::loadAllIrEntities);
		}
		return hdlHandler;
	}

	private final CgInlayHintService inlayHintService = new CgInlayHintService();

	@Override
	public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
		return super.initialize(params).thenApply(result -> {
			ServerCapabilities caps = result.getCapabilities();
			// E1: advertise inlay hints (eager labels, no resolve round-trip).
			caps.setInlayHintProvider(Either.forLeft(Boolean.TRUE));
			// Signature help for calls to C⏚ functions (CgSignatureHelpService).
			// E1.5 had switched the Xtext default off: its no-op service answered
			// every "(" / "," with an EMPTY SignatureHelp, i.e. an empty popup.
			// The C⏚ service answers null (no popup) everywhere except inside the
			// argument list of a call that resolves to a function.
			SignatureHelpOptions sigHelp = new SignatureHelpOptions(Arrays.asList("(", ","));
			sigHelp.setRetriggerCharacters(Arrays.asList(","));
			caps.setSignatureHelpProvider(sigHelp);
			return result;
		});
	}

	@Override
	public CompletableFuture<List<InlayHint>> inlayHint(InlayHintParams params) {
		return CompletableFuture.supplyAsync(() -> {
			try {
				URI uri = URI.createURI(params.getTextDocument().getUri());
				XtextResource resource = getResource(uri);
				if (resource == null) {
					return Collections.<InlayHint>emptyList();
				}
				return inlayHintService.computeInlayHints(resource);
			} catch (Exception e) {
				return Collections.<InlayHint>emptyList();
			}
		});
	}

	// ========== FSM View ==========
	//
	// Every custom request below compiles through the SHARED instantiator, resource set and
	// generators, and each runs on its own pool thread: an FSM or Graph view refresh used to wipe the
	// mappings of an IR generation in progress. The handlers take CompilerLock for their compiler work
	// (that is the ONE layer that does); a view reads the mappings inside readInMemory,
	// under the same hold as the compile that filled them.

	@Override
	public CompletableFuture<FsmData> getFsm(GetFsmParams params) {
		return compile(server -> {
			try {
				return server.getIrHandler().readInMemory(params.getUri(), module -> server.fsmOf(module, params));
			} catch (Exception e) {
				FsmData result = new FsmData();
				result.setError("Error extracting FSM: " + e.getMessage());
				return result;
			}
		});
	}

	private FsmData fsmOf(Module module, GetFsmParams params) {
		FsmData result = new FsmData();
		try {
			// Compile the file to IR in memory and read the REAL FSM the HDL
			// backend emits, so the FSM View matches the generated Verilog
			// state-for-state. (The legacy AST heuristic only ever guessed a
			// setup+loop pair and missed scheduler-split states.)
			if (module == null) {
				result.setError("Not a C⏚ module: " + params.getUri());
				return result;
			}

			Task targetTask = findTask(module, params.getTaskName());
			if (targetTask == null) {
				result.setError("No task found"
						+ (params.getTaskName() != null ? " with name: " + params.getTaskName() : ""));
				return result;
			}
			result.setTaskName(params.getTaskName());

			// Map the task AST node to its compiled Actor and extract the FSM.
			com.neosyn.models.dpn.Actor[] actorHolder = new com.neosyn.models.dpn.Actor[1];
			instantiator.forEachMapping(targetTask, entity -> {
				if (entity instanceof com.neosyn.models.dpn.Actor) {
					actorHolder[0] = (com.neosyn.models.dpn.Actor) entity;
				}
			});

			if (actorHolder[0] == null) {
				// Could not resolve a compiled actor; signal an error so the
				// client can fall back to its local source view.
				result.setError("Could not compile task to IR");
				return result;
			}

			// Populates states/transitions from the real FSM. An actor with
			// no FSM leaves them empty — the correct "No FSM" outcome.
			FsmGraphExtractor.extractFsmFromActor(actorHolder[0], result);

		} catch (Exception e) {
			result.setError("Error extracting FSM: " + e.getMessage());
		}
		return result;
	}

	// ========== Graph View ==========

	@Override
	public CompletableFuture<GraphData> getGraph(GetGraphParams params) {
		return compile(server -> {
			try {
				return server.getIrHandler().readInMemory(params.getUri(), module -> server.graphOf(module, params));
			} catch (Exception e) {
				GraphData result = new GraphData();
				result.setError("Error extracting graph: " + e.getMessage());
				return result;
			}
		});
	}

	private GraphData graphOf(Module module, GetGraphParams params) {
		GraphData result = new GraphData();
		try {
			// Compile the file to IR in memory and read the REAL compiled
			// DPN (the same network the HDL backend traverses), so the
			// Network View matches the generated Verilog instead of
			// approximating connections from source text. The legacy AST
			// path dropped multi-line reads(...)/writes(...) and could not
			// resolve named-entity ports; the client falls back to its
			// local source view if this path reports an error.
			if (module == null) {
				result.setError("Not a C⏚ module: " + params.getUri());
				return result;
			}

			Network targetNetwork = findNetwork(module, params.getNetworkName());
			if (targetNetwork == null) {
				String withName = params.getNetworkName() != null ? " with name: " + params.getNetworkName() : "";
				result.setError("No network found" + withName);
				return result;
			}
			result.setNetworkName(targetNetwork.getName());

			// Map the network AST node to its compiled DPN.
			com.neosyn.models.dpn.DPN[] dpnHolder = new com.neosyn.models.dpn.DPN[1];
			instantiator.forEachMapping(targetNetwork, entity -> {
				if (entity instanceof com.neosyn.models.dpn.DPN) {
					dpnHolder[0] = (com.neosyn.models.dpn.DPN) entity;
				}
			});

			if (dpnHolder[0] == null) {
				result.setError("Could not compile network to IR");
				return result;
			}

			FsmGraphExtractor.extractGraphFromDpn(dpnHolder[0], targetNetwork, result);

		} catch (Exception e) {
			result.setError("Error extracting graph: " + e.getMessage());
		}
		return result;
	}

	// ========== HDL Generation ==========

	@Override
	public CompletableFuture<GenerateResult> generate(GenerateParams params) {
		return compile(server -> server.getHdlHandler().generate(params));
	}

	/**
	 * Completes once the builds already queued (didOpen / didChange) have run; used by
	 * generate, generateIR, simulate and the FSM / graph views. A generate sent right after opening a
	 * project's files ran beside the build and reported compile errors in files that have none
	 * ("7 compile error(s) in 2 file(s) (CPU.cg, ...)" on Intel-8088). Only the WAIT goes through the request manager:
	 * an empty read is queued behind the pending writes; the work itself stays outside it, because a later write (an
	 * edit) cancels running reads. A cancelled wait still lets the work run, as before.
	 */
	private CompletableFuture<Object> afterPendingBuild() {
		return getRequestManager().runRead(cancel -> (Object) null).handle((x, e) -> null);
	}

	// ========== IR Generation ==========

	@Override
	public CompletableFuture<GenerateResult> generateIR(GenerateIRParams params) {
		return compile(server -> server.getIrHandler().generateIR(params));
	}

	// ========== Simulation ==========

	@Override
	public CompletableFuture<SimulateResult> simulate(SimulateParams params) {
		// The fast (bytecode) simulator is part of the commercial Neosyn distribution and is not included
		// in the open-source Verilog compiler.
		return CompletableFuture.completedFuture(new SimulateResult(false,
				"Fast simulation is part of the commercial Neosyn distribution and "
						+ "is not available in the open-source Verilog compiler. "
						+ "Use 'generate' to produce Verilog and simulate with your "
						+ "own tool (e.g. Icarus Verilog, Verilator)."));
	}

	// ========== Helper Methods ==========

	/**
	 * Find a task in the module by name.
	 */
	private Task findTask(Module module, String taskName) {
		for (CgEntity entity : module.getEntities()) {
			if (entity instanceof Task) {
				Task task = (Task) entity;
				if (taskName == null || taskName.equals(task.getName())) {
					return task;
				}
			}
			if (entity instanceof Network) {
				Network network = (Network) entity;
				for (Inst inst : network.getInstances()) {
					if (inst.getTask() != null) {
						Task task = inst.getTask();
						if (taskName == null || taskName.equals(inst.getName())) {
							return task;
						}
					}
				}
			}
		}
		return null;
	}

	/**
	 * Find a network in the module by name.
	 */
	private Network findNetwork(Module module, String networkName) {
		for (CgEntity entity : module.getEntities()) {
			if (entity instanceof Network) {
				Network network = (Network) entity;
				if (networkName == null || networkName.equals(network.getName())) {
					return network;
				}
			}
		}
		return null;
	}

	/**
	 * Get XtextResource for a URI.
	 */
	private XtextResource getResource(URI uri) {
		XtextResourceSet sources = requestResources.get();
		if (sources == null) {
			try {
				XtextResource resource = (XtextResource) getWorkspaceManager().getProjectManager(uri)
						.getResource(uri);
				if (resource != null) {
					return resource;
				}
			} catch (Exception e) {
				// Workspace manager not available
			}

			// Fallback: share a single XtextResourceSet across calls so that
			// cross-file proxy references (e.g. `import Bundle.*` constants used
			// by a sibling file) can resolve. Creating a fresh set per call
			// isolates each file and leaves every cross-file reference unresolved.
			if (sharedFallbackResourceSet == null) {
				sharedFallbackResourceSet = resourceSetProvider.get();
				sharedFallbackResourceSet.addLoadOption(XtextResource.OPTION_RESOLVE_ALL, Boolean.TRUE);
			}
			sources = sharedFallbackResourceSet;
		}
		try {
			return (XtextResource) sources.getResource(uri, true);
		} catch (Exception e) {
			ServerUtils.debugLog("[Resource] Failed to load: " + uri + " - " + e.getMessage());
			return null;
		}
	}

	/**
	 * Load all IR entities from a directory.
	 */
	private ResourceSet loadAllIrEntities(String irDir) {
		ResourceSet resourceSet = new ResourceSetImpl();

		// Register IR factory
		resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap()
				.put(FILE_EXT_IR, new IrResourceFactoryImpl());

		Path irPath = Paths.get(irDir);
		if (!Files.exists(irPath)) {
			return resourceSet;
		}

		try (Stream<Path> paths = Files.walk(irPath)) {
			paths.filter(Files::isRegularFile)
					.filter(p -> p.toString().endsWith(".ir"))
					.forEach(p -> loadIrFile(resourceSet, p));
		} catch (Exception e) {
			ServerUtils.debugLog("[IR] Error loading IR files: " + e.getMessage());
		}

		// Load built-in IR from classpath
		loadClasspathResources(resourceSet);

		return resourceSet;
	}

	/**
	 * Loads one IR file into the resource set. The URI is normalized, so a file is ONE resource:
	 * `generate .` walked `./.ir` and loaded `<cwd>/./.ir/X.ir`, while a network's href to X.ir
	 * resolved to `<cwd>/.ir/X.ir`: two resources, two entities, the held-link marks on one copy and
	 * the other printed last -- wrong hardware.
	 */
	private static void loadIrFile(ResourceSet resourceSet, Path file) {
		try {
			URI uri = URI.createFileURI(file.toAbsolutePath().normalize().toString());
			resourceSet.getResource(uri, true);
		} catch (Exception e) {
			ServerUtils.debugLog("[IR] Failed to load: " + file);
		}
	}

	/**
	 * Load built-in IR resources from classpath.
	 */
	private void loadClasspathResources(ResourceSet resourceSet) {
		String[] builtinPaths = {
			"builtin-ir/std/mem/SinglePortRAM.ir",
			"builtin-ir/std/mem/DualPortRAM.ir",
			"builtin-ir/std/mem/PseudoDualPortRAM.ir",
			"builtin-ir/std/fifo/SynchronousFIFO.ir",
			"builtin-ir/std/lib/SynchronizerMux.ir"
		};

		for (String path : builtinPaths) {
			try {
				java.net.URL url = getClass().getClassLoader().getResource(path);
				if (url != null) {
					URI uri = URI.createURI(url.toString());
					resourceSet.getResource(uri, true);
					ServerUtils.debugLog("[IR] Loaded classpath: " + path);
				}
			} catch (Exception e) {
				// Ignore - built-in may not be available
			}
		}
	}
}
