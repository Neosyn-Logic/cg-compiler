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
 * Result of the neosyn/simulate request for bytecode simulation.
 */
public class SimulateResult {

	private boolean success;
	private String message;
	private String output;  // Console output from simulation
	private String vcdPath;  // Path to generated VCD file
	private int cyclesExecuted;

	/**
	 * How many `assert`s the run EXECUTED, or -1 when the runtime did not report a count
	 * (an older jar). Zero means the simulation verified nothing, which is not the same
	 * thing as unknown -- see trap T6.
	 */
	private long checksExecuted = -1;
	private List<String> errors = new ArrayList<>();
	private List<String> warnings = new ArrayList<>();
	// Set when the design cannot be fast-simulated at all (e.g. it instantiates a
	// DDR primitive with no bytecode model). Distinct from a normal failure: the
	// client should steer the user to Verilog simulation, not report a bug.
	private boolean fastSimUnsupported;
	private List<String> unsupportedComponents = new ArrayList<>();

	/** Creates an empty instance; the JSON binding fills the fields. */
	public SimulateResult() {
		// Empty on purpose: the JSON binding fills the fields.
	}

	/** Creates an instance with the given values. */
	public SimulateResult(boolean success, String message) {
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

	/** Returns the output. */
	public String getOutput() {
		return output;
	}

	/** Sets the output. */
	public void setOutput(String output) {
		this.output = output;
	}

	/** Returns the vcd path. */
	public String getVcdPath() {
		return vcdPath;
	}

	/** Sets the vcd path. */
	public void setVcdPath(String vcdPath) {
		this.vcdPath = vcdPath;
	}

	/** Returns the cycles executed. */
	public int getCyclesExecuted() {
		return cyclesExecuted;
	}

	/** Sets the cycles executed. */
	public void setCyclesExecuted(int cyclesExecuted) {
		this.cyclesExecuted = cyclesExecuted;
	}

	/** Returns the checks executed. */
	public long getChecksExecuted() {
		return checksExecuted;
	}

	/** Sets the checks executed. */
	public void setChecksExecuted(long checksExecuted) {
		this.checksExecuted = checksExecuted;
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

	/** Returns whether fast sim unsupported. */
	public boolean isFastSimUnsupported() {
		return fastSimUnsupported;
	}

	/** Sets the fast sim unsupported. */
	public void setFastSimUnsupported(boolean fastSimUnsupported) {
		this.fastSimUnsupported = fastSimUnsupported;
	}

	/** Returns the unsupported components. */
	public List<String> getUnsupportedComponents() {
		return unsupportedComponents;
	}

	/** Sets the unsupported components. */
	public void setUnsupportedComponents(List<String> unsupportedComponents) {
		this.unsupportedComponents = unsupportedComponents;
	}
}
