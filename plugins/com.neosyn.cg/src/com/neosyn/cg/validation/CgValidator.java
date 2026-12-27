/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import static com.neosyn.cg.CgConstants.NAME_LOOP;
import static com.neosyn.cg.CgConstants.NAME_LOOP_DEPRECATED;
import static com.neosyn.cg.CgConstants.NAME_SETUP;
import static com.neosyn.cg.CgConstants.NAME_SETUP_DEPRECATED;
import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static org.eclipse.xtext.EcoreUtil2.getContainerOfType;
import static org.eclipse.xtext.validation.CheckType.NORMAL;

import com.google.common.collect.Sets;
import com.google.inject.Inject;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.ExpressionBinary;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Import;
import com.neosyn.cg.cg.Imported;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Obj;
import com.neosyn.cg.cg.Pair;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.ErrorMarker;
import com.neosyn.cg.internal.scheduler.CycleDetector;
import com.neosyn.cg.internal.validation.ArrayStorageChecker;
import com.neosyn.cg.internal.validation.ChainDepthChecker;
import com.neosyn.cg.internal.validation.NetworkChecker;
import com.neosyn.cg.internal.validation.TypeChecker;
import com.neosyn.core.NeosynCore;
import com.neosyn.core.util.DebugLogger;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.util.Executable;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.common.util.DiagnosticChain;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.util.Triple;
import org.eclipse.xtext.util.Tuples;
import org.eclipse.xtext.validation.AbstractDeclarativeValidator;
import org.eclipse.xtext.validation.Check;

/**
 * Top-level Xtext validator for C⏚ source: the {@code @Check} methods here run on the parsed
 * AST (names, ports, types, structural rules), delegating the heavier semantic checks to the
 * {@code internal/validation} checkers (Type/Structural/Expression/Network validators) and to
 * {@link StructUseChecks}, {@link EnumNameChecks} and {@link EnumValueChecks}. Issue
 * codes are centralised in {@link com.neosyn.cg.validation.IssueCodes}.
 */
public class CgValidator extends AbstractCgValidator {

	/**
	 * Issues already registered (copy/paste from Xtext). Useful when checking specialized
	 * code, so that any specific error shows up for only one configuration.
	 */
	private Set<Triple<EObject, EStructuralFeature, String>> accepted;

	@Inject
	private IInstantiator instantiator;

	private EObject pragmaRoot;

	private List<WarningAllow.Pragma> pragmas = Collections.emptyList();

	/** Sends the messages of the split-out checks through this validator's own {@code error} and {@code warning}. */
	private final CheckReporter reporter = new CheckReporter() {
		@Override
		public void error(String message, EObject source, EStructuralFeature feature, int index, String code) {
			CgValidator.this.error(message, source, feature, index, code);
		}

		@Override
		public void warning(String message, EObject source, EStructuralFeature feature, int index, String code) {
			CgValidator.this.warning(message, source, feature, index, code);
		}
	};

	@Override
	public void acceptError(String message, EObject object, EStructuralFeature feature, int index,
			String code, String... issueData) {
		if (accepted.add(Tuples.create(object, feature, message))) {
			super.acceptError(message, object, feature, index, code, issueData);
		}
	}

	@Override
	public void acceptInfo(String message, EObject object, EStructuralFeature feature, int index,
			String code, String... issueData) {
		if (accepted.add(Tuples.create(object, feature, message))) {
			super.acceptInfo(message, object, feature, index, code, issueData);
		}
	}

	@Override
	public void acceptWarning(String message, EObject object, EStructuralFeature feature, int index,
			String code, String... issueData) {
		if (isAllowedByPragma(object, feature, index, code, getContext())) {
			return;
		}
		if (accepted.add(Tuples.create(object, feature, message))) {
			super.acceptWarning(message, object, feature, index, code, issueData);
		}
	}

	/** Composed validators report through their own acceptor: give each the same {@code cg-allow} filter. */
	@Override
	protected AbstractDeclarativeValidator newInstance(Class<? extends AbstractDeclarativeValidator> clazz) {
		AbstractDeclarativeValidator composed = super.newInstance(clazz);
		PragmaFilteringAcceptor.install(composed, this::isAllowedByPragma);
		return composed;
	}

	/**
	 * True when a {@code // cg-allow name: reason} comment (see {@link WarningAllow}) silences this warning
	 * where it is flagged. Every warning passes here, from this validator's {@code acceptWarning} or a composed
	 * one's {@link PragmaFilteringAcceptor}, so the editor, the command line and cg_synth agree.
	 */
	private boolean isAllowedByPragma(EObject object, EStructuralFeature feature, int index, String code,
			Map<Object, Object> context) {
		if (object == null || WarningAllow.nameOf(code) == null) {
			return false;
		}

		try {
			// The pragmas are read once per file, not once per warning.
			EObject root = EcoreUtil.getRootContainer(object);
			if (root != pragmaRoot) {
				pragmas = WarningAllow.pragmas(root);
				pragmaRoot = root;
			}
			List<WarningAllow.Pragma> allowing = WarningAllow.allowing(pragmas, code, object, feature, index);
			for (WarningAllow.Pragma pragma : allowing) {
				UnusedAllowCheck.of(context).used(object, pragma);
			}
			return !allowing.isEmpty();
		} catch (RuntimeException e) {
			// A pragma that cannot be read must never hide the warning it was meant for.
			return false;
		}
	}

	/**
	 * Warns about the pragmas of {@code root}'s file that silenced nothing. No {@code @Check} can: it must run
	 * after the last check of the last object, so the diagnostician calls it once the whole tree is validated.
	 */
	public void checkUnusedAllowPragmas(EObject root, DiagnosticChain diagnostics, Map<Object, Object> context) {
		UnusedAllowCheck.of(context).report(root, diagnostics, context, instantiator);
	}

	/** Checks the pragmas themselves: a name that exists and a reason. */
	@Check(NORMAL)
	public void checkAllowPragmas(Module module) {
		for (WarningAllow.Pragma pragma : WarningAllow.pragmas(module)) {
			if (!WarningAllow.knownNames().containsKey(pragma.name)) {
				super.acceptWarning("no such warning: '" + pragma.name + "'; known: "
						+ String.join(", ", WarningAllow.knownNames().keySet()), module, pragma.offset,
						pragma.length, IssueCodes.WARN_ALLOW_UNKNOWN_NAME);
			} else if (pragma.reason.isBlank()) {
				super.acceptWarning("say why this warning is allowed: // cg-allow " + pragma.name + ": <reason>",
						module, pragma.offset, pragma.length, IssueCodes.WARN_ALLOW_NO_REASON);
			}
		}
	}

	/**
	 * Validates the arguments of a named instantiation {@code new Foo({K: v})}. Each key must name a
	 * {@code const} parameter of the target task or network, or a reserved framework key
	 * ({@link CgUtil#RESERVED_INSTANTIATION_KEYS}: clock / clocks / reset). An unknown key is silently dropped
	 * by the instantiator, so a typo like {@code {Wdith: 16}} would quietly use the default: flag it.
	 */
	@Check
	public void checkInstantiationArguments(Inst inst) {
		Instantiable entity = inst.getEntity();
		if (entity == null || entity.eIsProxy()) {
			// An anonymous task or an unresolved entity has no parameters to check.
			return;
		}

		// Positional type arguments `new Foo<a, b>()` must not outnumber the formals: fewer is fine (the rest
		// keep their defaults), more have nothing to bind to.
		int formalCount = entity.getParams().size();
		if (inst.getTypeArgs().size() > formalCount) {
			error("Too many type arguments: '" + entity.getName() + "' declares " + formalCount
					+ " parameter(s) but " + inst.getTypeArgs().size() + " were given.", inst,
					Literals.INST__TYPE_ARGS, IssueCodes.ERR_GENERIC_TYPEARG_ARITY);
		}

		Obj args = inst.getArguments();
		if (args == null) {
			return;
		}

		Map<String, Variable> parameters = namedVariablesOf(entity);
		for (Pair pair : args.getMembers()) {
			checkInstantiationArgument(pair, entity, parameters);
		}
	}

	/**
	 * The target's entity-level variables by name: angle-bracket formals and body consts are both nameable in
	 * {@code new Foo({K: v})}, for a network as much as a task.
	 */
	private static Map<String, Variable> namedVariablesOf(Instantiable entity) {
		Map<String, Variable> vars = new HashMap<>();
		for (Variable variable : CgUtil.getVariables(entity)) {
			if (variable.getName() != null) {
				vars.put(variable.getName(), variable);
			}
		}
		return vars;
	}

	private void checkInstantiationArgument(Pair pair, Instantiable entity, Map<String, Variable> parameters) {
		String key = pair.getKey();
		if (key == null || CgUtil.RESERVED_INSTANTIATION_KEYS.contains(key)) {
			// A reserved framework key (clock / clocks / reset) is accepted as is.
			return;
		}

		Variable variable = parameters.get(key);
		if (variable == null) {
			error("'" + key + "' is not a parameter of '" + entity.getName()
					+ "'. Instantiation arguments must name a const declared in the"
					+ " task or network (or a reserved key: clock, clocks, reset).",
					pair, Literals.PAIR__KEY, IssueCodes.ERR_GENERIC_ARG_UNKNOWN);
		} else if (!CgUtil.isConstant(variable)) {
			error("'" + key + "' is not a const and cannot be set at instantiation.", pair, Literals.PAIR__KEY,
					IssueCodes.ERR_GENERIC_ARG_NOT_CONST);
		}
	}

	/** A struct must not contain itself, directly or transitively. */
	@Check
	public void checkStructNotRecursive(Struct struct) {
		new StructUseChecks(reporter).checkNotRecursive(struct);
	}

	/** A whole struct value is only allowed in a same-typed copy or a write to a port of that type. */
	@Check
	public void checkStructWholeValueUse(ExpressionVariable expr) {
		new StructUseChecks(reporter).checkWholeValueUse(expr);
	}

	/** There is no whole-array assignment. */
	@Check
	public void checkWholeArrayAssign(StatementAssign assign) {
		new ArrayUseChecks(reporter).checkAssign(assign);
	}

	/** A local cannot be declared from a whole array. */
	@Check
	public void checkWholeArrayInitializer(Variable variable) {
		new ArrayUseChecks(reporter).checkLocalInitializer(variable);
	}

	/** Whole arrays have no equality. */
	@Check
	public void checkWholeArrayComparison(ExpressionBinary binary) {
		new ArrayUseChecks(reporter).checkComparison(binary);
	}

	/** A field of an array of struct is read through an element. */
	@Check
	public void checkStructArrayField(ExpressionVariable expr) {
		new ArrayUseChecks(reporter).checkUnindexedField(expr);
	}

	/** A bare enum literal declared by two enums of one task or bundle is refused. */
	@Check
	public void checkEnumLiteralAmbiguous(VarRef ref) {
		new EnumNameChecks(reporter).checkLiteralAmbiguous(ref);
	}

	/** A variable or port that shadows an enum literal the task sees bare is warned about. */
	@Check
	public void checkShadowsEnumLiteral(Variable variable) {
		new EnumNameChecks(reporter).checkShadowsLiteral(variable);
	}

	/** A bare name that two file-scope declarations share is refused. */
	@Check
	public void checkFileScopeNameAmbiguous(VarRef ref) {
		new EnumNameChecks(reporter).checkFileScopeAmbiguous(ref);
	}

	/** The literals of an enum must fit the underlying type and have distinct values. */
	@Check
	public void checkEnum(com.neosyn.cg.cg.Enum enm) {
		new EnumValueChecks(reporter).check(enm);
	}

	/**
	 * Reports bundles that participate in an import cycle. Two bundles that import
	 * each other (directly or transitively) form a dependency cycle; the
	 * instantiator loads imported bundles recursively, so such a cycle would
	 * recurse until a {@link StackOverflowError}. The instantiator breaks the
	 * recursion defensively, and this check surfaces the cause as a normal
	 * validation error. See IssueCodes#ERR_CYCLIC_IMPORT.
	 *
	 * <p>Only bundle-to-bundle edges are followed, mirroring the instantiator's
	 * {@code loadBundles} which loads {@link Bundle}s exclusively.
	 */
	@Check
	public void checkNoCyclicImport(Bundle bundle) {
		if (importReachesBundle(bundle, bundle, new HashSet<CgEntity>())) {
			error("Cyclic bundle import detected: this bundle imports another bundle that "
					+ "(directly or transitively) imports it back. Break the cycle by removing "
					+ "one direction of the import.",
					bundle, Literals.NAMED__NAME, -1, IssueCodes.ERR_CYCLIC_IMPORT);
		}
	}

	/**
	 * Depth-first search over bundle import edges starting from {@code current},
	 * looking for a path back to {@code start}. Only bundle nodes are traversed.
	 */
	private boolean importReachesBundle(Bundle start, CgEntity current, Set<CgEntity> visited) {
		for (CgEntity dep : importDependencies(current)) {
			if (dep == start) {
				return true;
			}
			if (dep instanceof Bundle && visited.add(dep) && importReachesBundle(start, dep, visited)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns the set of entities that {@code entity} depends on through import
	 * statements, considering both the entity's own imports and its enclosing
	 * module's imports (module-level imports apply to all entities in the file).
	 */
	private Set<CgEntity> importDependencies(CgEntity entity) {
		Set<CgEntity> deps = new HashSet<>();
		collectImportTargets(entity.getImports(), entity, deps);

		Module module = getContainerOfType(entity, Module.class);
		if (module != null) {
			collectImportTargets(module.getImports(), entity, deps);
		}
		return deps;
	}

	/** Adds the entity that owns each imported name, except {@code self}, to {@code deps}. */
	private void collectImportTargets(List<Import> imports, CgEntity self, Set<CgEntity> deps) {
		for (Import imp : imports) {
			for (Imported imported : imp.getImported()) {
				Named target = imported.getType();
				if (target == null || target.eIsProxy()) {
					continue;
				}

				CgEntity owner = target instanceof CgEntity ? (CgEntity) target
						: getContainerOfType(target, CgEntity.class);
				if (owner != null && owner != self) {
					deps.add(owner);
				}
			}
		}
	}

	/**
	 * Checks if a local variable shadows a port name.
	 * Note: This @Check method works during unit tests and command-line compilation,
	 * but doesn't run in the VS Code LSP context. A TypeScript-based
	 * PortShadowingDiagnosticsProvider handles the VS Code case.
	 */
	@Check
	public void checkLocalVariableShadowsPort(Variable variable) {
		if (!CgUtil.isLocal(variable)) {
			return;
		}

		String varName = variable.getName();
		if (varName == null) {
			return;
		}
		Task task = getContainerOfType(variable, Task.class);
		if (task == null) {
			return;
		}

		for (Variable port : CgUtil.getPorts(task.getPortDecls())) {
			if (varName.equals(port.getName())) {
				String direction = CgUtil.getDirection(port);
				error("Local variable '" + varName + "' shadows " + direction + " port with same name. "
						+ "Rename the local variable to avoid this conflict.", variable,
						Literals.NAMED__NAME, -1, IssueCodes.ERR_LOCAL_SHADOWS_PORT);
				return;
			}
		}
	}

	/** Runs the per-entity checks of a module, then reports the errors the instantiator recorded. */
	@Check(NORMAL)
	public void checkModule(Module module) {
		accepted = Sets.newHashSet();

		// Brings the instantiator up to date with this module; it only works when it is out of date.
		try {
			instantiator.update(module);
		} catch (Exception e) {
			NeosynCore.log(e);
			UnusedAllowCheck.of(getContext()).incomplete();
		}

		NetworkChecker networkChecker = new NetworkChecker(this, instantiator);
		for (CgEntity cxEntity : module.getEntities()) {
			instantiator.forEachMapping(cxEntity, new Executable<Entity>() {
				@Override
				public void exec(Entity entity) {
					checkMapping(networkChecker, cxEntity, entity);
				}
			});
		}
		UnusedAllowCheck.of(getContext()).moduleChecked();
	}

	/**
	 * Runs every phase on one mapping of {@code cxEntity}. Each phase is guarded: an exception here is
	 * swallowed by the validator's dispatcher and would end the WHOLE check of the module silently, skipping the
	 * entities after it in the file. Now the phase that failed says so and the others still run.
	 */
	private void checkMapping(NetworkChecker networkChecker, CgEntity cxEntity, Entity entity) {
		if (entity instanceof DPN) {
			Network network = (Network) cxEntity;
			DPN dpn = (DPN) entity;
			guarded("the connection check", cxEntity, () -> networkChecker.checkDPN(network, dpn));
		} else if (entity instanceof Actor) {
			guarded("the combinational check", cxEntity, () -> checkTask((Task) cxEntity, (Actor) entity));
		}

		guarded("the type check", cxEntity, () -> {
			TypeChecker typeChecker = new TypeChecker(this, instantiator, entity);
			typeChecker.doSwitch(cxEntity);
			typeChecker.checkStateVariableValues(cxEntity);
		});

		// Design-quality hints: advisory warnings, never errors.
		guarded("the array storage check", cxEntity,
				() -> new ArrayStorageChecker(this, instantiator, entity).check(cxEntity));
		guarded("the arithmetic chain check", cxEntity,
				() -> new ChainDepthChecker(this, instantiator, entity).check(cxEntity));

		printRecordedErrors(cxEntity);
	}

	/**
	 * Reports the errors the instantiator recorded on the entity and on the anonymous tasks of a network.
	 * An anonymous inner task (`c = new task { ... };`) keeps its own error list: a bad `reset:` or `clocks:` is
	 * recorded on the task that holds it, and without this its error was never seen.
	 */
	private void printRecordedErrors(CgEntity cxEntity) {
		if (cxEntity instanceof Instantiable) {
			printErrors((Instantiable) cxEntity);
		}
		if (cxEntity instanceof Network) {
			for (Inst inst : ((Network) cxEntity).getInstances()) {
				if (inst.getTask() != null) {
					printErrors(inst.getTask());
				}
			}
		}
	}

	/**
	 * Runs one validation phase; if it throws, reports that it did not finish instead of letting the
	 * exception end the module's validation unseen.
	 */
	private void guarded(String phase, CgEntity cxEntity, Runnable check) {
		try {
			check.run();
		} catch (RuntimeException e) {
			// Never printStackTrace: outside Eclipse NeosynCore.log prints the trace on the CLI.
			UnusedAllowCheck.of(getContext()).incomplete();
			DebugLogger.log(DebugLogger.Category.GENERAL,
					"validation phase '" + phase + "' threw on " + cxEntity.getName(), e);
			if (cxEntity.eResource() != null && !cxEntity.eResource().getErrors().isEmpty()) {
				// A syntax error is already reported: a check that trips on the broken tree is expected, and an
				// extra message only buries the real one.
				return;
			}

			// A blocking error, not a warning: as a warning the CLI went on to "Success!" although every later
			// check of the entity was skipped.
			acceptError("Internal compiler error: " + phase + " of '" + cxEntity.getName()
					+ "' did not finish (" + e + "), so part of it was not checked. Please report this.",
					cxEntity, Literals.NAMED__NAME, INSIGNIFICANT_INDEX, IssueCodes.ERR_CHECK_DID_NOT_FINISH);
		}
	}

	private void checkTask(Task task, Actor actor) {
		Variable loop = CgUtil.getFunction(task, NAME_LOOP);
		if (loop == null) {
			loop = CgUtil.getFunction(task, NAME_LOOP_DEPRECATED);
		}

		Variable setup = CgUtil.getFunction(task, NAME_SETUP);
		if (setup == null) {
			setup = CgUtil.getFunction(task, NAME_SETUP_DEPRECATED);
		}

		if (actor.getProperties().getAsJsonArray(PROP_CLOCKS).size() == 0) {
			validateCombinational(task, setup, loop);
		}
	}

	private void printErrors(Instantiable entity) {
		for (ErrorMarker error : entity.getErrors()) {
			if (error.isWarning()) {
				acceptWarning(error.getMessage(), error.getSource(), error.getFeature(), error.getIndex(),
						error.getCode());
				continue;
			}

			// The marker's issue code is forwarded: without a code an error cannot block a CLI build.
			acceptError(error.getMessage(), error.getSource(), error.getFeature(), error.getIndex(),
					error.getCode());
		}
	}

	/** Validates a task with a combinational main function: no state, no setup, no cycle breaks. */
	private void validateCombinational(Task task, Variable setup, Variable loop) {
		reportLatchedState(task);

		if (setup != null) {
			String message = "A combinational task cannot have a 'setup' function";
			error(message, setup, Literals.NAMED__NAME, -1, IssueCodes.ERR_COMBINATIONAL_SETUP);
		}

		if (loop != null) {
			instantiator.forEachMapping(task, new Executable<Entity>() {
				@Override
				public void exec(Entity entity) {
					if (new CycleDetector(instantiator, (Actor) entity).hasCycleBreaks(loop)) {
						String message = "A combinational task must not have cycle breaks";
						error(message, loop, null, -1, IssueCodes.ERR_COMBINATIONAL_CYCLE_BREAK);
					}
				}
			});
		}
	}

	/**
	 * A state variable the task WRITES becomes a latch: assigned only on some paths of a combinational process,
	 * it holds its value (and is missing from the sensitivity list). One it only READS is a constant table, a
	 * ROM, and is fine.
	 */
	private void reportLatchedState(Task task) {
		Set<Variable> written = new HashSet<>();
		for (StatementAssign assign : EcoreUtil2.getAllContentsOfType(task, StatementAssign.class)) {
			if (assign.getTarget() != null && assign.getTarget().getSource() != null) {
				written.add(assign.getTarget().getSource().getVariable());
			}
		}

		for (Variable variable : CgUtil.getVariables(task)) {
			if (!CgUtil.isFunction(variable) && !CgUtil.isConstant(variable) && written.contains(variable)) {
				String message = "A combinational task cannot keep state: '" + variable.getName()
						+ "' is assigned here, so it would hold its value between cycles in a latch."
						+ " Remove the `combinational` type to make it a register, or compute it from the inputs"
						+ " every cycle.";
				error(message, variable, Literals.NAMED__NAME, IssueCodes.ERR_COMBINATIONAL_STATE);
			}
		}
	}
}
