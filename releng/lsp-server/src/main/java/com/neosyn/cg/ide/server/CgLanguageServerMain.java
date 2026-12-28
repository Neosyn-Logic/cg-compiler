/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;

/**
 * Main entry point for the C⏚ Language Server with HDL generation support.
 *
 * <h2>Usage:</h2>
 *
 * <h3>LSP Mode (default):</h3>
 * <pre>
 * java -jar cg-language-server.jar
 * </pre>
 * Starts the language server and listens for LSP requests on stdin/stdout.
 *
 * <h3>CLI Mode - Generate HDL:</h3>
 * <pre>
 * java -jar cg-language-server.jar generate &lt;path&gt; [--target verilog]
 * </pre>
 * Generates HDL from a C⏚ file or project directory.
 *
 * <h3>CLI Mode - Generate IR:</h3>
 * <pre>
 * java -jar cg-language-server.jar generate-ir &lt;path&gt;
 * </pre>
 * Generates intermediate representation (IR) files.
 *
 * <h3>CLI Mode - Help:</h3>
 * <pre>
 * java -jar cg-language-server.jar --help
 * </pre>
 */
public class CgLanguageServerMain {

	private static final String VERSION = "3.7.1";

	/**
	 * Language features a kit or agent can rely on: a jar without this line predates feature reporting. Add a
	 * name here whenever a feature that an older jar rejects as a parse error ships.
	 */
	private static final String FEATURES = "file-input,bit-range-assign,cg-allow";

	/** Date this feature list was last extended. */
	private static final String FEATURES_AS_OF = "2026-12-21";

	/**
	 * Starts the language server (no arguments, or {@code --stdio}) or runs one command-line command.
	 *
	 * @param args the command and its options
	 */
	public static void main(String[] args) {
		if (args.length == 0) {
			runLspMode();
		} else {
			runCliMode(args);
		}
	}

	private static void runLspMode() {
		System.err.println("[CgLanguageServer] Starting C⏚ Language Server with HDL support...");
		try {
			// The LSP protocol uses stdout for JSON-RPC messages, so the real stream is captured BEFORE
			// System.out is redirected to a log file: any stray print from the codebase would corrupt it.
			OutputStream realStdout = System.out;
			String logPath = System.getProperty("user.home") + File.separator + "neosyn-server-stdout.log";
			PrintStream logStream = new PrintStream(new FileOutputStream(logPath, true), true);
			System.setOut(logStream);

			// Launch with the standalone generator module for HDL generation.
			CgLanguageServerLauncher.launch(System.in, realStdout, new StandaloneGeneratorModule());
			System.err.println("[CgLanguageServer] Server started, listening for requests...");
		} catch (Exception e) {
			System.err.println("[CgLanguageServer] ERROR: " + e.getMessage());
			e.printStackTrace(System.err);
			System.exit(1);
		}
	}

	private static void runCliMode(String[] args) {
		String command = args[0].toLowerCase();

		switch (command) {
			case "--stdio", "stdio" -> runLspMode(); // VS Code passes --stdio to start in LSP mode
			case "--help", "-h", "help" -> printHelp();
			case "--version", "-v", "version" -> printVersion();
			case "generate", "gen" -> {
				Diagnostics.printEachOnce();
				CompileCommands.runGenerate(args);
			}
			case "generate-ir", "ir" -> {
				Diagnostics.printEachOnce();
				CompileCommands.runGenerateIR(args);
			}
			case "fsm" -> ViewCommands.runFsm(args);
			case "graph", "network" -> ViewCommands.runGraph(args);
			default -> {
				System.err.println("Unknown command: " + command);
				System.err.println("Use --help for usage information.");
				System.exit(1);
			}
		}
	}

	private static void printVersion() {
		System.out.println("Neosyn C⏚ Language Server v" + VERSION);
		System.out.println("features: " + FEATURES + " (as of " + FEATURES_AS_OF + ")");
	}

	/** The help text. */
	private static void printHelp() {
		System.out.println("Neosyn C⏚ Language Server v" + VERSION);
		System.out.println();
		System.out.println("Usage: java -jar cg-language-server.jar [command] [options]");
		System.out.println();
		System.out.println("Commands:");
		System.out.println("  (none)              Start in LSP mode (stdin/stdout)");
		System.out.println("  generate <path>     Generate Verilog from C⏚ source");
		System.out.println("  generate-ir <path>  Generate IR files from C⏚ source");
		System.out.println("  fsm <file>          Print a task's compiled FSM (states + transitions)");
		System.out.println("                      [--task <name>] to pick a task");
		System.out.println("  graph <file>        Print a network's compiled graph (instances + connections)");
		System.out.println("                      [--network <name>] to pick a network; mirrors the generated HDL");
		System.out.println("  <command> --help    Show one command's options");
		System.out.println("  --help              Show this help message");
		System.out.println("  --version           Show version number");
		System.out.println();
		System.out.println("Options for 'generate':");
		System.out.println("  --target <format>   Output format: verilog (default)");
		System.out.println("  --target-vendor <v> generic (default), amd, intel or lattice");
		System.out.println("  --output <dir>      Output directory; relative = to the current directory "
				+ "(default: the project)");
		System.out.println("  --top <entity>      Emit only this entity and what it uses (simple or qualified name)");
		System.out.println("  --hdl-map           Also write a source map per module (.hdlmap/<target>/...map.json):");
		System.out.println("                      which HDL lines came from which C⏚ lines. The HDL is unchanged");
		System.out.println("  --timeout <minutes> Stop after this many minutes (default 5; 0 = no limit). Also on");
		System.out.println("                      generate-ir, fsm and graph");
		System.out.println();
		System.out.println("Examples:");
		System.out.println("  java -jar cg-language-server.jar generate /path/to/project");
		System.out.println("  java -jar cg-language-server.jar generate /path/to/file.cg");
		System.out.println();
		System.out.println("Documentation: https://neosyn.io/docs");
	}
}
