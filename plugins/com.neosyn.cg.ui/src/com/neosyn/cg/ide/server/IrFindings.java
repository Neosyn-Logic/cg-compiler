/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.util.ArrayList;
import java.util.List;

/** Everything an IR generation collects on its way: the IR files written, and what went wrong or looked odd. */
final class IrFindings {

	final List<String> generatedFiles = new ArrayList<>();
	final List<String> errors = new ArrayList<>();
	final List<String> warnings = new ArrayList<>();

	/** Adds the warnings (printing each new one) and errors of {@code validation} that are not already known. */
	void merge(ValidationHelper.ValidationResult validation) {
		for (String warning : validation.getWarnings()) {
			if (!warnings.contains(warning)) {
				warnings.add(warning);
				Diagnostics.warning(warning);
			}
		}
		for (String error : validation.getErrors()) {
			if (!errors.contains(error)) {
				errors.add(error);
			}
		}
	}

	/**
	 * Puts the findings into the result and prints the errors the CLI should show.
	 *
	 * @param transformErrors the transform crash lines, which are never printed here
	 * @param irWarnings the warnings of the IR pass chain, carried to the client as they are
	 */
	void publish(GenerateResult result, List<String> transformErrors, List<IrWarning> irWarnings) {
		result.setWarnings(warnings);
		result.setSuccess(errors.isEmpty());
		result.setIrWarnings(irWarnings);

		// Surface the collected errors on stderr so the CLI ("Generation completed with N error(s)") is
		// actionable instead of opaque. Not the transform crash lines: TransformationHandler has already
		// printed (or held, or deliberately withheld) each of them, and printing them again here showed
		// every crash twice in simulate.
		for (String error : errors) {
			if (!transformErrors.contains(error)) {
				Diagnostics.print(error);
			}
		}

		if (errors.isEmpty()) {
			String withWarnings = warnings.isEmpty() ? "" : " with " + warnings.size() + " warning(s)";
			result.setMessage("Generated " + generatedFiles.size() + " IR file(s)" + withWarnings);
		} else {
			result.setMessage("Generation completed with " + errors.size() + " error(s)");
		}
		result.setGeneratedFiles(generatedFiles);
		ServerUtils.debugLog("[IR] generateIR() completed: " + generatedFiles.size() + " files, "
				+ errors.size() + " errors, " + warnings.size() + " warnings");
	}
}
