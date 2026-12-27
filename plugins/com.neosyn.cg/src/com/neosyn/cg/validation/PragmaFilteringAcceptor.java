/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import java.util.Map;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.validation.AbstractDeclarativeValidator;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * The message acceptor of a composed validator: it drops a warning a {@code cg-allow} pragma silences and
 * passes everything else to the validator itself. {@link CgValidator} installs it on every composed validator
 * it creates, so one added later is filtered too. Errors and infos are never silenced.
 */
final class PragmaFilteringAcceptor implements ValidationMessageAcceptor {

	/** Decides whether a pragma silences a warning, in the validation run that {@code context} belongs to. */
	interface Filter {
		boolean allows(EObject object, EStructuralFeature feature, int index, String code,
				Map<Object, Object> context);
	}

	private final AbstractDeclarativeValidator validator;

	private final Filter filter;

	private AbstractDeclarativeValidator.StateAccess state;

	private PragmaFilteringAcceptor(AbstractDeclarativeValidator validator, Filter filter) {
		this.validator = validator;
		this.filter = filter;
	}

	/** Makes the warnings of {@code validator} pass {@code filter}. */
	static void install(AbstractDeclarativeValidator validator, Filter filter) {
		PragmaFilteringAcceptor acceptor = new PragmaFilteringAcceptor(validator, filter);
		acceptor.state = validator.setMessageAcceptor(acceptor);
	}

	@Override
	public void acceptWarning(String message, EObject object, EStructuralFeature feature, int index, String code,
			String... issueData) {
		if (!filter.allows(object, feature, index, code, state.getState().context)) {
			validator.acceptWarning(message, object, feature, index, code, issueData);
		}
	}

	@Override
	public void acceptWarning(String message, EObject object, int offset, int length, String code,
			String... issueData) {
		validator.acceptWarning(message, object, offset, length, code, issueData);
	}

	@Override
	public void acceptError(String message, EObject object, EStructuralFeature feature, int index, String code,
			String... issueData) {
		validator.acceptError(message, object, feature, index, code, issueData);
	}

	@Override
	public void acceptError(String message, EObject object, int offset, int length, String code,
			String... issueData) {
		validator.acceptError(message, object, offset, length, code, issueData);
	}

	@Override
	public void acceptInfo(String message, EObject object, EStructuralFeature feature, int index, String code,
			String... issueData) {
		validator.acceptInfo(message, object, feature, index, code, issueData);
	}

	@Override
	public void acceptInfo(String message, EObject object, int offset, int length, String code,
			String... issueData) {
		validator.acceptInfo(message, object, offset, length, code, issueData);
	}
}
