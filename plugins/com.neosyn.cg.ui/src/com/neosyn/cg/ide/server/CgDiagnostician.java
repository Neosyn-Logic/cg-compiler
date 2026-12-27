/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.validation.CgValidator;
import java.util.Map;
import org.eclipse.emf.common.util.DiagnosticChain;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EValidator;
import org.eclipse.emf.ecore.impl.EValidatorRegistryImpl;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.xtext.validation.AbstractInjectableValidator;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.EValidatorRegistrar;

/**
 * Builds a {@link Diagnostician} that runs the declarative {@link CgValidator}
 * (and its @ComposedChecks) on a C⏚ model. Both the editor
 * ({@link CgResourceValidator}) and {@code generate}/{@code simulate}
 * ({@link CgLanguageServerImpl}) use this one, so the two cannot differ
 * (they once did: only the editor's registry tolerated a second CgPackage instance).
 *
 * <p>Two things the standalone injector does not provide on its own:
 * <ol>
 *   <li>a registry that maps {@code CgPackage} to the validator. It is private,
 *       so shared global validator state is never mutated, and nsURI-tolerant:
 *       in the shaded server the live resource's {@code CgPackage} can be a
 *       DIFFERENT instance than the injector's, and {@link EValidator.Registry}
 *       keys by identity -- an identity miss falls back to an nsURI match, or
 *       the validator is silently not found (0 issues despite correct
 *       registration);</li>
 *   <li>a context carrying {@code CURRENT_LANGUAGE_NAME} -- without it the
 *       language-specific @Checks are silently skipped (mirrors Xtext's own
 *       {@code ValidatorTester}).</li>
 * </ol>
 */
public final class CgDiagnostician {

	private CgDiagnostician() {
	}

	/**
	 * Returns the one diagnostician that runs the language's @Check validators.
	 *
	 * @throws RuntimeException if the validator cannot be registered; callers
	 *         log it and fall back to syntax-only validation.
	 */
	public static Diagnostician create(EValidatorRegistrar registrar, CgValidator validator, String languageName) {
		final EValidator.Registry registry = new EValidatorRegistryImpl() {
			private static final long serialVersionUID = 1L;

			@Override
			public Object get(Object key) {
				Object v = super.get(key);
				if (v == null && key instanceof EPackage) {
					String ns = ((EPackage) key).getNsURI();
					for (Map.Entry<EPackage, Object> e : entrySet()) {
						if (e.getKey().getNsURI().equals(ns)) {
							return e.getValue();
						}
					}
				}
				return v;
			}
		};
		registrar.setRegistry(registry);
		// Registers CgValidator + its @ComposedChecks into the private registry.
		validator.register(registrar);

		return new Diagnostician(registry) {
			@Override
			public boolean validate(EObject object, DiagnosticChain diagnostics, Map<Object, Object> context) {
				boolean result = super.validate(object, diagnostics, context);
				// A root is validated after all its contents: the whole file has been checked.
				if (object.eContainer() == null && diagnostics != null) {
					validator.checkUnusedAllowPragmas(object, diagnostics, context);
				}
				return result;
			}

			@Override
			public Map<Object, Object> createDefaultContext() {
				Map<Object, Object> context = super.createDefaultContext();
				context.put(AbstractInjectableValidator.CURRENT_LANGUAGE_NAME, languageName);
				context.put(CheckMode.KEY, CheckMode.ALL);
				return context;
			}
		};
	}
}
