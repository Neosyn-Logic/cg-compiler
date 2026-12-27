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
 * Parameters for the neosyn/generate request.
 */
public class GenerateParams {

	private String uri;
	private String target; // "verilog" or "vhdl"
	private String outputDirectory;
	// "generic" (default: today's HDL), "amd", "intel" or "lattice" -- vendor-specific generation rules
	private String targetVendor;
	// simple or qualified entity name: emit only it and what it uses (null = everything)
	private String top;
	// clock port name -> period in ns, for the constraints file (#252; a clock not listed gets 10 ns + EDIT)
	private java.util.Map<String, Double> clockPeriods;
	// also write a source map per module: HDL lines -> C⏚ lines (VS Code "Show Generated HDL for This Line")
	private Boolean sourceMap;

	/** Creates an empty instance; the JSON binding fills the fields. */
	public GenerateParams() {
		// Empty on purpose: the JSON binding fills the fields.
	}

	/** Creates an instance with the given values. */
	public GenerateParams(String uri, String target) {
		this.uri = uri;
		this.target = target;
	}

	/** Returns the uri. */
	public String getUri() {
		return uri;
	}

	/** Sets the uri. */
	public void setUri(String uri) {
		this.uri = uri;
	}

	/** Returns the target. */
	public String getTarget() {
		return target;
	}

	/** Sets the target. */
	public void setTarget(String target) {
		this.target = target;
	}

	/** Returns the output directory. */
	public String getOutputDirectory() {
		return outputDirectory;
	}

	/** Sets the output directory. */
	public void setOutputDirectory(String outputDirectory) {
		this.outputDirectory = outputDirectory;
	}

	/** Returns the target vendor. */
	public String getTargetVendor() {
		return targetVendor;
	}

	/** Sets the target vendor. */
	public void setTargetVendor(String targetVendor) {
		this.targetVendor = targetVendor;
	}

	/** Returns the top. */
	public String getTop() {
		return top;
	}

	/** Sets the top. */
	public void setTop(String top) {
		this.top = top;
	}

	/** Returns the clock periods. */
	public java.util.Map<String, Double> getClockPeriods() {
		return clockPeriods;
	}

	/** Sets the clock periods. */
	public void setClockPeriods(java.util.Map<String, Double> clockPeriods) {
		this.clockPeriods = clockPeriods;
	}

	/** Returns whether source map. */
	public boolean isSourceMap() {
		return Boolean.TRUE.equals(sourceMap);
	}

	/** Sets the source map. */
	public void setSourceMap(boolean sourceMap) {
		this.sourceMap = sourceMap;
	}
}
