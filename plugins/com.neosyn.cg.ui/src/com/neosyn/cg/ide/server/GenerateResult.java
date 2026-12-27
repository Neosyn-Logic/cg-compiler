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

/**
 * Result of the neosyn/generate request for HDL generation.
 */
public class GenerateResult {

	private boolean success;
	private String message;
	private List<String> generatedFiles = new ArrayList<>();
	private List<String> errors = new ArrayList<>();
	private List<String> warnings = new ArrayList<>();
	/** Warnings of the IR pass chain with their position and quick fix (generateIR only). */
	private List<IrWarning> irWarnings = new ArrayList<>();
	/** What a tool reading the HDL must be told: include folders, VHDL analysis order. */
	private List<String> notes = new ArrayList<>();

	/** Creates an empty instance; the JSON binding fills the fields. */
	public GenerateResult() {
		// Empty on purpose: the JSON binding fills the fields.
	}

	/** Creates an instance with the given values. */
	public GenerateResult(boolean success, String message) {
		this.success = success;
		this.message = message;
	}

	/** Returns whether success. */
	public boolean isSuccess() {
		return success;
	}

	/** Sets the success. */
	public void setSuccess(boolean success) {
		this.success = success;
	}

	/** Returns the message. */
	public String getMessage() {
		return message;
	}

	/** Sets the message. */
	public void setMessage(String message) {
		this.message = message;
	}

	/** Returns the generated files. */
	public List<String> getGeneratedFiles() {
		return generatedFiles;
	}

	/** Sets the generated files. */
	public void setGeneratedFiles(List<String> generatedFiles) {
		this.generatedFiles = generatedFiles;
	}

	/** Returns the errors. */
	public List<String> getErrors() {
		return errors;
	}

	/** Sets the errors. */
	public void setErrors(List<String> errors) {
		this.errors = errors;
	}

	/** Returns the warnings. */
	public List<String> getWarnings() {
		return warnings;
	}

	/** Sets the warnings. */
	public void setWarnings(List<String> warnings) {
		this.warnings = warnings;
	}

	/** Returns the notes. */
	public List<String> getNotes() {
		return notes;
	}

	/** Sets the notes. */
	public void setNotes(List<String> notes) {
		this.notes = notes;
	}

	/** Returns the ir warnings. */
	public List<IrWarning> getIrWarnings() {
		return irWarnings;
	}

	/** Sets the ir warnings. */
	public void setIrWarnings(List<IrWarning> irWarnings) {
		this.irWarnings = irWarnings;
	}
}
