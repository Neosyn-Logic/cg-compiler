/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

/**
 * Parameters for the neosyn/simulate request.
 */
public class SimulateParams {

	private String uri;
	private String entityName;  // Optional: specific entity to simulate
	// the cycle limit of the run; null = the simulator's default (10 000 000). It was an
	// int defaulting to 10000 that nothing read, so a client's value was silently ignored.
	private Integer maxCycles;
	private boolean generateVcd = true;  // Generate VCD waveform
	// wall-clock limit for the simulation process, seconds; null = the default (300), 0 = no limit.
	// The command line sets it from --timeout; VS Code leaves it unset.
	private Integer timeoutSeconds;

	/** Creates an empty instance; the JSON binding fills the fields. */
	public SimulateParams() {
		// Empty on purpose: the JSON binding fills the fields.
	}

	/** Creates an instance with the given values. */
	public SimulateParams(String uri) {
		this.uri = uri;
	}

	/** Returns the uri. */
	public String getUri() {
		return uri;
	}

	/** Sets the uri. */
	public void setUri(String uri) {
		this.uri = uri;
	}

	/** Returns the entity name. */
	public String getEntityName() {
		return entityName;
	}

	/** Sets the entity name. */
	public void setEntityName(String entityName) {
		this.entityName = entityName;
	}

	/** Returns the max cycles. */
	public Integer getMaxCycles() {
		return maxCycles;
	}

	/** Sets the max cycles. */
	public void setMaxCycles(Integer maxCycles) {
		this.maxCycles = maxCycles;
	}

	/** Returns whether generate vcd. */
	public boolean isGenerateVcd() {
		return generateVcd;
	}

	/** Sets the generate vcd. */
	public void setGenerateVcd(boolean generateVcd) {
		this.generateVcd = generateVcd;
	}

	/** Returns the timeout seconds. */
	public Integer getTimeoutSeconds() {
		return timeoutSeconds;
	}

	/** Sets the timeout seconds. */
	public void setTimeoutSeconds(Integer timeoutSeconds) {
		this.timeoutSeconds = timeoutSeconds;
	}
}
