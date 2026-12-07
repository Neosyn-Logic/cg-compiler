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
    /** Warnings of the IR pass chain with their position and quick fix (generateIR only, TRAPS T227). */
    private List<IrWarning> irWarnings = new ArrayList<>();
    /** What a tool reading the HDL must be told: include folders, VHDL analysis order (TRAPS T28). */
    private List<String> notes = new ArrayList<>();

    public GenerateResult() {
    }

    public GenerateResult(boolean success, String message) {
        this.success = success;
        this.message = message;
    }

    public boolean isSuccess() {
        return success;
    }

    public void setSuccess(boolean success) {
        this.success = success;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public List<String> getGeneratedFiles() {
        return generatedFiles;
    }

    public void setGeneratedFiles(List<String> generatedFiles) {
        this.generatedFiles = generatedFiles;
    }

    public List<String> getErrors() {
        return errors;
    }

    public void setErrors(List<String> errors) {
        this.errors = errors;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public void setWarnings(List<String> warnings) {
        this.warnings = warnings;
    }

    public List<String> getNotes() {
        return notes;
    }

    public void setNotes(List<String> notes) {
        this.notes = notes;
    }

    public List<IrWarning> getIrWarnings() {
        return irWarnings;
    }

    public void setIrWarnings(List<IrWarning> irWarnings) {
        this.irWarnings = irWarnings;
    }
}
