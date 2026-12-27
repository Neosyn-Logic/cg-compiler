/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.neosyn.cg.ide.server.HdlDependencies;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Generate lists the files the HDL includes or uses,
 * and one note says what the reading tool needs (Verilog -I folders, VHDL analysis order).
 */
public class HdlDependenciesTest {

	/** Not JUnit's TemporaryFolder: Tycho's org.junit bundle does not export its getRoot() as API. */
	private Path root;

	/** Gives each test its own temporary folder to write HDL files into. */
	@Before
	public void setUp() throws Exception {
		root = Files.createTempDirectory("hdl-deps-");
	}

	/** Deletes the temporary folder with everything written into it. */
	@After
	public void tearDown() throws Exception {
		try (Stream<Path> walk = Files.walk(root)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
		}
	}

	private Path write(String rel, String text) throws Exception {
		Path p = root.resolve(rel);
		Files.createDirectories(p.getParent());
		Files.write(p, text.getBytes(StandardCharsets.UTF_8));
		return p;
	}

	@Test
	public void verilogListsTheIncludedFileAndItsFolder() throws Exception {
		Path top = write("verilog-gen/a/Top.v", "module Top;\n  `include \"MacPack.v\"\nendmodule\n");
		Path pack = write("verilog-gen/b/mac/MacPack.v", "localparam X = 1;\n");
		List<String> files = new ArrayList<>(List.of(top.toString()));
		List<String> notes = HdlDependencies.complete(root + File.separator + "verilog-gen", true, files);
		assertEquals(files.toString(), 2, files.size());
		assertEquals(pack.toString(), files.get(1));
		assertEquals(notes.toString(), 1, notes.size());
		assertTrue(notes.get(0), notes.get(0).contains("`include MacPack.v by file name"));
		assertTrue(notes.get(0), notes.get(0).contains("-I " + pack.getParent()));
	}

	@Test
	public void anIncludedFileAlreadyListedIsNotListedTwice() throws Exception {
		Path top = write("verilog-gen/a/Top.v", "module Top;\n  `include \"Top_pkg.v\"\nendmodule\n");
		Path pkg = write("verilog-gen/a/Top_pkg.v", "localparam X = 1;\n");
		List<String> files = new ArrayList<>(List.of(top.toString(), pkg.toString()));
		List<String> notes = HdlDependencies.complete(root + File.separator + "verilog-gen", true, files);
		assertEquals(files.toString(), 2, files.size());
		assertEquals(1, notes.size());
	}

	@Test
	public void noIncludeNoNote() throws Exception {
		Path top = write("verilog-gen/a/Top.v", "module Top;\nendmodule\n");
		List<String> files = new ArrayList<>(List.of(top.toString()));
		assertTrue(HdlDependencies.complete(root + File.separator + "verilog-gen", true, files).isEmpty());
		assertEquals(1, files.size());
	}

	@Test
	public void vhdlListsPackagesBeforeTheirUsers() throws Exception {
		Path top = write("vhdl-gen/a/Top.vhd", "library ieee;\nuse work.Top_pkg.all;\nuse "
				+ "work.Helper_functions.all;\nentity Top is end;\n");
		Path pkg = write("vhdl-gen/a/Top_pkg.vhd", "use work.Helper_functions.all;\npackage Top_pkg is end;\n");
		Path helper = write("vhdl-gen/com/neosyn/lib/Helper_functions.vhd", "package Helper_functions is end;\n");
		List<String> files = new ArrayList<>(List.of(top.toString(), root + "/Top.sdc"));
		List<String> notes = HdlDependencies.complete(root + File.separator + "vhdl-gen", false, files);
		assertEquals(List.of(helper.toString(), pkg.toString(), top.toString(), root + "/Top.sdc"), files);
		assertEquals(1, notes.size());
		assertTrue(notes.get(0), notes.get(0).startsWith("VHDL: the .vhd files are listed in analysis order"));
	}

	@Test
	public void vhdlListsAnInstantiatedEntityBeforeItsUser() throws Exception {
		// Ghdl: unit "pseudodualportram" not found, then a red-herring helper_functions error
		Path fifo = write("vhdl-gen/std/fifo/SynchronousFIFO.vhd", "entity SynchronousFIFO is end;\n"
				+ "architecture a of SynchronousFIFO is begin\n  ram : entity work.PseudoDualPortRAM port map "
				+ "();\nend;\n");
		Path ram = write("vhdl-gen/std/mem/PseudoDualPortRAM.vhd", "entity PseudoDualPortRAM is end;\n");
		Path tb = write("testbench/a/Top.tb.vhd", "entity Top_tb is end;\narchitecture t of Top_tb is begin\n"
				+ "  dut : entity work.SynchronousFIFO port map ();\nend;\n");
		List<String> files = new ArrayList<>(List.of(tb.toString(), fifo.toString(), ram.toString()));
		HdlDependencies.complete(root + File.separator + "vhdl-gen", false, files);
		assertEquals(List.of(ram.toString(), fifo.toString(), tb.toString()), files);
	}
}
