/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.ide.server;

import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.Module;
import com.neosyn.cg.CgRuntimeModule;
import com.neosyn.cg.CgStandaloneSetup;
import com.neosyn.cg.ide.CgIdeModule;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.xtext.ide.server.ServerModule;
import org.eclipse.xtext.util.Modules2;

/** What every command-line command of {@link CgLanguageServerMain} shares: option parsing, limits, the server. */
final class CliSupport {

	/** One command's work, given a fresh server. */
	interface CliWork {
		void run(CgLanguageServerImpl server) throws Exception;
	}

	private CliSupport() {
	}

	static CgLanguageServerImpl createServer() {
		System.err.println("[CLI] Initializing Neosyn compiler...");

		// A custom module binds our extended language server.
		AbstractModule customModule = new AbstractModule() {
			@Override
			protected void configure() {
				bind(CgLanguageServer.class).to(CgLanguageServerImpl.class);
			}
		};

		// One injector holds ALL the required modules.
		List<Module> allModules = new ArrayList<>();
		allModules.add(new ServerModule());
		allModules.add(new CgRuntimeModule());
		allModules.add(new CgIdeModule());
		allModules.add(new StandaloneGeneratorModule());
		allModules.add(customModule);
		Injector serverInjector = Guice.createInjector(Modules2.mixin(allModules.toArray(new Module[0])));

		// Register the language and EMF packages.
		new CgStandaloneSetup() {
			@Override
			public Injector createInjector() {
				return serverInjector;
			}
		}.createInjectorAndDoEMFRegistration();

		return serverInjector.getInstance(CgLanguageServerImpl.class);
	}

	/**
	 * Waits for a CLI command's result: {@code defaultMinutes}, or {@code --timeout <minutes>} from the command
	 * line ({@code 0} = no limit). The expiry prints one line naming the limit and how to raise it, and exits 1.
	 */
	static <T> T await(CompletableFuture<T> work, String[] args, String command, int defaultMinutes)
			throws Exception {
		return await(work, timeoutMinutes(args, defaultMinutes), command);
	}

	/** {@code --timeout <minutes>} from the command line, else {@code defaultMinutes}; a bad value exits 1. */
	static long timeoutMinutes(String[] args, long defaultMinutes) {
		String given = options(args, "--timeout").get("--timeout");
		if (given == null) {
			return defaultMinutes;
		}

		long minutes;
		try {
			minutes = Long.parseLong(given.trim());
		} catch (NumberFormatException e) {
			minutes = -1;
		}
		if (minutes < 0) {
			System.err.println("Error: --timeout takes a whole number of minutes (0 = no limit), not '" + given + "'");
			System.exit(1);
		}
		return minutes;
	}

	static <T> T await(CompletableFuture<T> work, long minutes, String command) throws Exception {
		if (minutes == 0) {
			return work.get();
		}

		try {
			return work.get(minutes, TimeUnit.MINUTES);
		} catch (TimeoutException e) {
			System.err.println("Error: " + command + " did not finish within " + minutes + " minute"
					+ (minutes == 1 ? "" : "s") + "; raise the limit with --timeout <minutes> (0 = no limit)"
					+ ("generate".equals(command) ? ", or generate one network with --top <entity>" : "") + ".");
			System.exit(1);
			return null;
		}
	}

	/**
	 * The path argument (args[1]) every compile/view command takes.
	 *
	 * <p>Missing -> "Missing <what> argument" and the usage; absent on disk -> "<Noun> does not exist"; both exit 1.
	 */
	static File pathArgument(String[] args, String what, String noun, String usage) {
		if (args.length < 2) {
			System.err.println("Error: Missing " + what + " argument");
			System.err.println(usage);
			System.exit(1);
		}

		File file = new File(args[1]);
		if (!file.exists()) {
			System.err.println("Error: " + noun + " does not exist: " + args[1]);
			System.exit(1);
		}
		return file;
	}

	/** The {@code --flag value} options after the path: a known flag takes the next word; the last one wins. */
	static Map<String, String> options(String[] args, String... flags) {
		List<String> known = Arrays.asList(flags);
		Map<String, String> opts = new HashMap<>();
		for (int i = 2; i < args.length; i++) {
			if (known.contains(args[i]) && i + 1 < args.length) {
				opts.put(args[i], args[i + 1]);
				i++;
			}
		}
		return opts;
	}

	/**
	 * Every {@code --clock-period <clock>=<ns>} (repeatable; the last one for a clock wins), or null when none is
	 * given. A bad one exits 1 with one line, like {@code --timeout}.
	 */
	static Map<String, Double> clockPeriods(String[] args) {
		Map<String, Double> periods = null;
		for (int i = 2; i < args.length; i++) {
			if (!"--clock-period".equals(args[i])) {
				continue;
			}

			String spec = i + 1 < args.length ? args[i + 1] : null;
			if (i + 1 < args.length) {
				i++;
			}
			Map.Entry<String, Double> entry = ClockConstraints.parse(spec);
			if (entry == null) {
				System.err.println("Error: --clock-period takes <clock>=<ns>, a positive number of ns"
						+ " (e.g. --clock-period clock=8), not '" + spec + "'");
				System.exit(1);
			}
			if (periods == null) {
				periods = new LinkedHashMap<>();
			}
			periods.put(entry.getKey(), entry.getValue());
		}
		return periods;
	}

	/** {@code --help} or {@code -h} anywhere after the command. */
	static boolean wantsHelp(String[] args) {
		for (int i = 1; i < args.length; i++) {
			if ("--help".equals(args[i]) || "-h".equals(args[i])) {
				return true;
			}
		}
		return false;
	}

	/**
	 * {@code <command> --help} / {@code -h} prints {@code usage} and exits 0. A {@code --flag} the command
	 * does not read is an error naming it, then the usage, exit 2 (a skipped flag would let
	 * {@code generate --entity X} build every entity); so is a known flag with no value after it.
	 * {@code flags} are the command's flags, each taking a value.
	 */
	static void checkFlags(String[] args, String command, String usage, String... flags) {
		if (wantsHelp(args)) {
			System.out.println(usage);
			System.exit(0);
		}

		List<String> known = Arrays.asList(flags);
		for (int i = 1; i < args.length; i++) {
			String arg = args[i];
			String problem = null;
			if (known.contains(arg)) {
				if (i + 1 < args.length) {
					i++;
					continue;
				}
				problem = arg + " needs a value";
			} else if (arg.startsWith("--")) {
				problem = unknownOption(command, arg);
			}

			if (problem != null) {
				System.err.println("Error: " + problem);
				System.err.println(usage);
				System.exit(2);
			}
		}
	}

	private static String unknownOption(String command, String arg) {
		String problem = "unknown option " + arg + " for '" + command + "'";
		if ("generate".equals(command) && "--entity".equals(arg)) {
			problem += " (generate selects with --top <name>)";
		} else if ("simulate".equals(command) && "--top".equals(arg)) {
			problem += " (simulate selects with --entity <name>)";
		}
		return problem;
	}

	/**
	 * Creates the server and runs {@code work}; an exception prints "Error: ..." and its trace, exit 1. A
	 * command that returns normally exits 0 HERE: the server's request manager leaves an idle pool thread that
	 * is not a daemon, and the JVM would wait out its 60 s keep-alive after "Success!".
	 */
	static void runCommand(CliWork work) {
		try {
			work.run(createServer());
		} catch (Exception e) {
			System.err.println("Error: " + e.getMessage());
			e.printStackTrace(System.err);
			System.exit(1);
		}
		System.out.flush();
		System.err.flush();
		System.exit(0);
	}
}
