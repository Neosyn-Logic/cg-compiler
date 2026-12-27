/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.core;

import com.google.gson.JsonPrimitive;

/**
 * This interface defines useful well-known constants.
 * 
 */
public interface IProperties {

	JsonPrimitive ACTIVE_HIGH = new JsonPrimitive("high");

	JsonPrimitive ACTIVE_LOW = new JsonPrimitive("low");

	JsonPrimitive DEFAULT_CLOCK = new JsonPrimitive("clock");

	/**
	 * Implementation: builtin.
	 */
	JsonPrimitive IMPL_BUILTIN = new JsonPrimitive("builtin");

	/**
	 * Implementation: external.
	 */
	JsonPrimitive IMPL_EXTERNAL = new JsonPrimitive("external");

	/**
	 * Active: high, low.
	 */
	String PROP_ACTIVE = "active";

	/**
	 * Clocks.
	 */
	String PROP_CLOCKS = "clocks";

	/**
	 * Comments: an object whose keys are lines and values are comments at those lines.
	 */
	String PROP_COMMENTS = "comments";

	/**
	 * Copyright: copyright statement (before package declaration).
	 */
	String PROP_COPYRIGHT = "copyright";

	/**
	 * Dependencies: a list of strings, where each string is either a path or class name.
	 */
	String PROP_DEPENDENCIES = "dependencies";

	/**
	 * Domains: an association between ports and clocks, or clocks and ports.
	 */
	String PROP_DOMAINS = "domains";

	/**
	 * For synthetic entites, means there are no test values.
	 */
	String PROP_EMPTY = "empty";

	/**
	 * In implementation, specifies the file in which the external entity is implemented.
	 */
	String PROP_FILE = "file";

	/**
	 * Implementation.
	 */
	String PROP_IMPLEMENTATION = "implementation";

	/**
	 * Imports object.
	 */
	String PROP_IMPORTS = "imports";

	/**
	 * Javadoc: documentation of current task/network.
	 */
	String PROP_JAVADOC = "javadoc";

	/**
	 * Name. Applies to: reset.
	 */
	String PROP_NAME = "name";

	/**
	 * Reset signals.
	 */
	String PROP_RESETS = "resets";

	/**
	 * When true, means that the entity was created for a testbench.
	 */
	String PROP_SYNTHETIC = "synthetic";

	/**
	 * Test property.
	 */
	String PROP_TEST = "test";

	/** The outputs whose test vector carries {@code // cg-allow tooManyWrites}. */
	String PROP_TEST_ALLOW = "testAllow";

	/**
	 * Type: synchronous, asynchronous, combinational.
	 */
	String PROP_TYPE = "type";

	/**
	 * Reset type: asynchronous.
	 */
	JsonPrimitive RESET_ASYNCHRONOUS = new JsonPrimitive("asynchronous");

	/**
	 * Reset type: synchronous.
	 */
	JsonPrimitive RESET_SYNCHRONOUS = new JsonPrimitive("synchronous");

}
