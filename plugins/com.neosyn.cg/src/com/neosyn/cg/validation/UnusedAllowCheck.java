/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Instantiable;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.instantiation.IInstantiator;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.DiagnosticChain;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.CheckType;
import org.eclipse.xtext.validation.RangeBasedDiagnostic;

/**
 * Warns about a {@code // cg-allow} pragma that silenced nothing. One instance lives in the context of one
 * validation run; it reports once the whole file is validated, when every check has had its say. A false
 * report is worse than a missed one, so it stays silent whenever a warning may not have been raised.
 */
final class UnusedAllowCheck {

	/**
	 * Names whose warning is not raised by validation, so this check cannot judge them: {@code tooManyWrites}
	 * comes from the simulator and {@code pushInputNotReadEveryCycle} from the lowering of a generate.
	 */
	private static final Set<String> NOT_JUDGED = Set.of("tooManyWrites", "pushInputNotReadEveryCycle");

	private final Set<String> used = new HashSet<>();

	private boolean moduleChecked;

	private boolean incomplete;

	/** The run state kept in {@code context}. */
	static UnusedAllowCheck of(Map<Object, Object> context) {
		return (UnusedAllowCheck) context.computeIfAbsent(UnusedAllowCheck.class, k -> new UnusedAllowCheck());
	}

	/** Records that {@code pragma} of the file holding {@code object} silenced a warning. */
	void used(EObject object, WarningAllow.Pragma pragma) {
		used.add(key(EcoreUtil.getRootContainer(object), pragma));
	}

	/** Records that the whole-module checks ran to their end. */
	void moduleChecked() {
		moduleChecked = true;
	}

	/** Records that a check was cut short, so a warning may be missing. */
	void incomplete() {
		incomplete = true;
	}

	/** Adds the unused-pragma warnings of the file whose root is {@code root} to {@code diagnostics}. */
	void report(EObject root, DiagnosticChain diagnostics, Map<Object, Object> context,
			IInstantiator instantiator) {
		if (!(root instanceof Module module) || !complete(module, diagnostics, context)) {
			return;
		}
		for (WarningAllow.Pragma pragma : WarningAllow.pragmas(module)) {
			// An unknown name or a missing reason already has its own warning.
			if (WarningAllow.knownNames().containsKey(pragma.name) && !pragma.reason.isBlank()
					&& !NOT_JUDGED.contains(pragma.name) && !used.contains(key(module, pragma))
					&& fullyChecked(module, pragma, instantiator)) {
				diagnostics.add(new Unused("this cg-allow silences nothing (" + pragma.name + "): remove it, or move it"
						+ " to the end of the flagged line or the line above it", module, pragma));
			}
		}
	}

	/** Whether this run checked the whole file and found it free of errors. */
	private boolean complete(Module module, DiagnosticChain diagnostics, Map<Object, Object> context) {
		Object value = context.get(CheckMode.KEY);
		CheckMode mode = value instanceof CheckMode checkMode ? checkMode : CheckMode.ALL;
		Resource resource = module.eResource();
		return moduleChecked && !incomplete && mode.shouldCheck(CheckType.FAST) && mode.shouldCheck(CheckType.NORMAL)
				&& !context.containsKey(ValidationContextKeys.NOT_COMPILED) && resource != null
				&& resource.getErrors().isEmpty() && diagnostics instanceof Diagnostic found
				&& found.getSeverity() < Diagnostic.ERROR && instancesAreSound(module);
	}

	/** A broken instantiated file leaves a partial network, whose connection warnings are not raised. */
	private static boolean instancesAreSound(Module module) {
		for (Inst inst : EcoreUtil2.eAllOfType(module, Inst.class)) {
			CgEntity entity = inst.getEntity() == null ? inst.getTask() : inst.getEntity();
			if (entity == null || entity.eIsProxy()
					|| entity.eResource() != null && !entity.eResource().getErrors().isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/**
	 * False for a pragma inside an entity whose warnings this run cannot all see: one nothing instantiated, or a
	 * generic one, whose other specializations may come from files not loaded here.
	 */
	private static boolean fullyChecked(Module module, WarningAllow.Pragma pragma, IInstantiator instantiator) {
		for (CgEntity entity : module.getEntities()) {
			ICompositeNode node = NodeModelUtils.getNode(entity);
			if (node != null && node.getTotalOffset() <= pragma.offset && pragma.offset < node.getTotalEndOffset()) {
				AtomicBoolean instantiated = new AtomicBoolean();
				instantiator.forEachMapping(entity, mapped -> instantiated.set(true));
				return instantiated.get()
						&& !(entity instanceof Instantiable generic && !generic.getParams().isEmpty());
			}
		}
		return true;
	}

	/** The warning on a pragma's own range (the Xtext constructor is protected). */
	private static final class Unused extends RangeBasedDiagnostic {
		Unused(String message, Module module, WarningAllow.Pragma pragma) {
			super(Diagnostic.WARNING, message, module, pragma.offset, pragma.length, CheckType.NORMAL,
					IssueCodes.WARN_ALLOW_UNUSED, new String[0]);
		}
	}

	private static String key(EObject root, WarningAllow.Pragma pragma) {
		return EcoreUtil.getURI(root) + "@" + pragma.offset;
	}
}
