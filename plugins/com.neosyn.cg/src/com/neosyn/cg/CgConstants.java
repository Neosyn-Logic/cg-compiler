/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg;

import com.google.gson.JsonPrimitive;

/**
 * Names and values shared by the language front end: port directions, special function names, property keys.
 */
public interface CgConstants {

	/** Value of the direction attribute that marks an input port. */
	String DIR_IN = "in";

	/** Value of the direction attribute that marks an output port. */
	String DIR_OUT = "out";

	/** Name of the {@code loop} special function. */
	String NAME_LOOP = "loop";

	/** Deprecated name of the {@code loop} special function. */
	String NAME_LOOP_DEPRECATED = "run";

	/** Name of the {@code setup} special function. */
	String NAME_SETUP = "setup";

	/** Deprecated name of the {@code setup} special function. */
	String NAME_SETUP_DEPRECATED = "init";

	/** Name of the {@code sizeof} built-in. */
	String NAME_SIZEOF = "sizeof";

	/** Property of a port: how many values are available. */
	String PROP_AVAILABLE = "available";

	/** Property of a framed port: the frame boundary. */
	String PROP_LAST = "last";

	/** Property of an array: its length. */
	String PROP_LENGTH = "length";

	/** Property of a port: its read access. */
	String PROP_READ = "read";

	/** Property of a port: the ready flag. */
	String PROP_READY = "ready";

	/** Key of the type attribute. */
	String PROP_TYPE = "type";

	/** Value of the type attribute that marks a combinational task. */
	JsonPrimitive TYPE_COMBINATIONAL = new JsonPrimitive("combinational");

	/** Value of the type attribute that marks a "reads" connection. */
	String TYPE_READS = "reads";

	/** Value of the type attribute that marks a "writes" connection. */
	String TYPE_WRITES = "writes";
}
