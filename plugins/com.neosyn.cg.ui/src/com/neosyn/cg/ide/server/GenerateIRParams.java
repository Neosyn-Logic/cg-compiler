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
 * Parameters for the neosyn/generateIR request.
 *
 * <p>Can specify either:
 * - A single file URI (for file save)
 * - A list of file URIs (for batch processing)
 * - A project URI (for project open - generates all .cg files)
 */
public class GenerateIRParams {

	private String uri;              // Single file URI
	private List<String> uris;       // Multiple file URIs
	private String projectUri;       // Project root URI (generates all .cg files)
	private String outputDirectory;  // Output directory for IR files

	// Run the full @Check pass on EVERY file of a project run (the `generate-ir <dir>` CLI), not only on a
	// single target. Off for simulate: the per-file @Check over a large project hangs it.
	private boolean validateAll;

	/** Returns whether validate all. */
	public boolean isValidateAll() {
		return validateAll;
	}

	/** Sets the validate all. */
	public void setValidateAll(boolean validateAll) {
		this.validateAll = validateAll;
	}

	/** Creates an empty instance; the JSON binding fills the fields. */
	public GenerateIRParams() {
		this.uris = new ArrayList<>();
	}

	/** Creates an instance with the given values. */
	public GenerateIRParams(String uri) {
		this();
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

	/** Returns the uris. */
	public List<String> getUris() {
		return uris;
	}

	/** Sets the uris. */
	public void setUris(List<String> uris) {
		this.uris = uris;
	}

	/** Returns the project uri. */
	public String getProjectUri() {
		return projectUri;
	}

	/** Sets the project uri. */
	public void setProjectUri(String projectUri) {
		this.projectUri = projectUri;
	}

	/** Returns the output directory. */
	public String getOutputDirectory() {
		return outputDirectory;
	}

	/** Sets the output directory. */
	public void setOutputDirectory(String outputDirectory) {
		this.outputDirectory = outputDirectory;
	}
}
