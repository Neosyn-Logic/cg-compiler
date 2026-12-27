/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.ir.util;

import com.google.gson.JsonObject;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.Var;
import java.io.File;

/**
 * Where the initial value of a constant array came from, when it was written
 * <code>= file("w1.hex")</code> instead of as literals. Recorded in the entity's properties
 * (<code>arrayFiles</code>, which the .ir file keeps), so the Verilog back end can emit
 * {@code $readmemh} and copy the file instead of printing thousands of lines. The IR initial value still
 * holds every element: Fast Sim, VHDL and every transformation see the same thing as for inline literals.
 */
public final class ArrayFileSource {

	/** The entity property that maps a variable name to its file. */
	public static final String PROP_ARRAY_FILES = "arrayFiles";

	private final String name;

	private final File file;

	private final boolean decimal;

	/**
	 * Records where the initial value of an array came from.
	 *
	 * @param name
	 *            the path as written in the source, e.g. <code>w1.hex</code>
	 * @param file
	 *            the resolved file
	 * @param decimal
	 *            whether the file holds decimal numbers instead of hexadecimal ones
	 */
	public ArrayFileSource(String name, File file, boolean decimal) {
		this.name = name;
		this.file = file;
		this.decimal = decimal;
	}

	/** True for <code>file("x.txt", dec)</code>: the words are decimal, so $readmemh needs a converted file. */
	public boolean isDecimal() {
		return decimal;
	}

	/**
	 * The name of the file next to the generated HDL: <code>Weights_W.hex</code> for array
	 * <code>W</code> of bundle <code>Weights</code>. Named after the bundle and the array, never after
	 * the source file, so two sources with the same basename (<code>a/w.hex</code>, <code>b/w.hex</code>)
	 * cannot overwrite each other.
	 */
	public static String getOutputName(Entity entity, Var var) {
		String name = entity.getName();
		return name.substring(name.lastIndexOf('.') + 1) + "_" + var.getName() + ".hex";
	}

	/** Records that the given variable of the entity was filled from a file. */
	public void record(Entity entity, Var var) {
		if (entity.getProperties() == null) {
			entity.setProperties(new JsonObject());
		}
		JsonObject all = entity.getProperties().getAsJsonObject(PROP_ARRAY_FILES);
		if (all == null) {
			all = new JsonObject();
			entity.getProperties().add(PROP_ARRAY_FILES, all);
		}
		JsonObject one = new JsonObject();
		one.addProperty("name", name);
		one.addProperty("path", file.getPath());
		one.addProperty("format", decimal ? "dec" : "hex");
		all.add(var.getName(), one);
	}

	/** The file the given variable of the entity was filled from, or null when it was written as literals. */
	public static ArrayFileSource of(Entity entity, Var var) {
		JsonObject props = entity == null ? null : entity.getProperties();
		JsonObject all = props == null ? null : props.getAsJsonObject(PROP_ARRAY_FILES);
		JsonObject one = all == null ? null : all.getAsJsonObject(var.getName());
		if (one == null) {
			return null;
		}
		return new ArrayFileSource(one.get("name").getAsString(), new File(one.get("path").getAsString()),
				"dec".equals(one.get("format").getAsString()));
	}

	/** The path as written in the source. */
	public String getName() {
		return name;
	}

	/** The resolved file, read at compile time. */
	public File getFile() {
		return file;
	}

	/** The file's own name, without directories: what is copied next to the generated HDL. */
	public String getBaseName() {
		return file.getName();
	}
}
