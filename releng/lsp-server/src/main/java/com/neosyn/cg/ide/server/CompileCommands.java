/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import static com.neosyn.cg.ide.server.CliSupport.await;
import static com.neosyn.cg.ide.server.CliSupport.checkFlags;
import static com.neosyn.cg.ide.server.CliSupport.clockPeriods;
import static com.neosyn.cg.ide.server.CliSupport.options;
import static com.neosyn.cg.ide.server.CliSupport.pathArgument;
import static com.neosyn.cg.ide.server.CliSupport.runCommand;
import static com.neosyn.cg.ide.server.CliSupport.timeoutMinutes;

import java.io.File;
import java.util.Arrays;
import java.util.Map;

/** The {@code generate} and {@code generate-ir} commands. */
final class CompileCommands {

	private static final int DEFAULT_TIMEOUT_MINUTES = 5;

	private CompileCommands() {
	}

	static void runGenerate(String[] allArgs) {
		// --hdl-map takes no value; the flag checker below knows only flags that do.
		final boolean hdlMap = Arrays.asList(allArgs).contains("--hdl-map");
		String[] args = Arrays.stream(allArgs).filter(a -> !"--hdl-map".equals(a)).toArray(String[]::new);
		String usage = "Usage: java -jar cg-language-server.jar generate <path> [--target verilog]"
				+ " [--target-vendor generic|amd|intel|lattice] [--output <dir>] [--top <entity>] [--timeout <minutes>]"
				+ " [--clock-period <clock>=<ns> ...] [--hdl-map]"
				+ "\n  --output <dir>  relative = to the current directory (default: the project)";
		checkFlags(args, "generate", usage, "--target", "--target-vendor", "--output", "--top", "--timeout",
				"--clock-period");
		File file = pathArgument(args, "path", "Path", usage);
		Map<String, String> opts = options(args, "--target", "--output", "--target-vendor", "--top");
		String target = opts.getOrDefault("--target", "verilog");
		String outputDir = absoluteOutputDir(opts.get("--output"));
		Map<String, Double> clockPeriods = clockPeriods(args);

		System.out.println("Generating " + target.toUpperCase() + " from: " + args[1]);

		runCommand(server -> {
			GenerateParams params = new GenerateParams();
			params.setUri(file.toURI().toString());
			params.setTarget(target);
			params.setTargetVendor(opts.get("--target-vendor"));
			params.setTop(opts.get("--top"));
			params.setClockPeriods(clockPeriods);
			params.setSourceMap(hdlMap);
			if (outputDir != null) {
				params.setOutputDirectory(outputDir);
			}

			GenerateResult result = await(server.generate(params), args, "generate", DEFAULT_TIMEOUT_MINUTES);
			printGenerateResult(result);
		});
	}

	/**
	 * A relative {@code --output} is relative to the CURRENT DIRECTORY, like every other CLI tool. The server
	 * resolves a relative output directory against the PROJECT root (right for VS Code, which sends
	 * project-relative paths), so the CLI makes it absolute here. {@code normalize()}: "./a/../b" must not
	 * depend on a/ existing.
	 */
	private static String absoluteOutputDir(String outputArg) {
		if (outputArg == null || outputArg.isEmpty()) {
			return outputArg;
		}
		return new File(outputArg).getAbsoluteFile().toPath().normalize().toString();
	}

	private static void printGenerateResult(GenerateResult result) {
		if (!result.isSuccess()) {
			System.err.println("Error: " + result.getMessage());
			System.exit(1);
			return;
		}

		int failed = result.getErrors() == null ? 0 : result.getErrors().size();
		if (failed > 0) {
			System.out.println("Partial success: generated " + result.getGeneratedFiles().size() + " files; "
					+ failed + " entity/entities skipped:");
			for (String err : result.getErrors()) {
				System.out.println("  [skipped] " + err);
			}
		} else {
			System.out.println("Success! Generated " + result.getGeneratedFiles().size() + " files.");
		}
		for (String f : result.getGeneratedFiles()) {
			System.out.println("  " + f);
		}
		if (result.getNotes() != null) {
			// Notes name the include folders and the VHDL analysis order.
			for (String n : result.getNotes()) {
				System.out.println("Note: " + n);
			}
		}
	}

	static void runGenerateIR(String[] args) {
		String usage = "Usage: java -jar cg-language-server.jar generate-ir <path> [--timeout <minutes>]";
		checkFlags(args, "generate-ir", usage, "--timeout");
		File file = pathArgument(args, "path", "Path", usage);

		System.out.println("Generating IR from: " + args[1]);

		runCommand(server -> {
			GenerateIRParams params = new GenerateIRParams();
			String uri = file.toURI().toString();
			if (file.isDirectory()) {
				params.setProjectUri(uri);
				// A folder is checked as strictly as one file.
				params.setValidateAll(true);
			} else {
				params.setUri(uri);
			}

			GenerateResult result = await(server.generateIR(params), args, "generate-ir", DEFAULT_TIMEOUT_MINUTES);

			if (result.isSuccess()) {
				System.out.println("Success! Generated " + result.getGeneratedFiles().size() + " IR files.");
				for (String f : result.getGeneratedFiles()) {
					System.out.println("  " + f);
				}
			} else {
				System.err.println("Error: " + result.getMessage());
				System.exit(1);
			}
		});
	}

	/**
	 * The value of {@code flag} as a whole number above 0, or -1 when the flag is not given; anything else
	 * exits 1 with one line.
	 */
	private static int positiveCount(String[] args, String flag, String unit) {
		String given = options(args, flag).get(flag);
		if (given == null) {
			return -1;
		}

		int count;
		try {
			count = Integer.parseInt(given.trim());
		} catch (NumberFormatException e) {
			count = -1;
		}
		if (count <= 0) {
			System.err.println("Error: " + flag + " takes a whole number of " + unit + " above 0, not '" + given + "'");
			System.exit(1);
		}
		return count;
	}
}
