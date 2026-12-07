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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;


import org.eclipse.xtext.ide.server.ServerModule;
import org.eclipse.xtext.util.Modules2;

import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.Module;
import com.neosyn.cg.CgRuntimeModule;
import com.neosyn.cg.CgStandaloneSetup;
import com.neosyn.cg.ide.CgIdeModule;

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
 * java -jar cg-language-server.jar generate &lt;path&gt; [--target verilog|vhdl]
 * </pre>
 * Generates HDL from a C⏚ file or project directory.
 *
 * <h3>CLI Mode - Generate IR:</h3>
 * <pre>
 * java -jar cg-language-server.jar generate-ir &lt;path&gt;
 * </pre>
 * Generates intermediate representation (IR) files.
 *
 * <h3>CLI Mode - Simulate:</h3>
 * <pre>
 * java -jar cg-language-server.jar simulate &lt;file.cg&gt;
 * </pre>
 * Runs bytecode simulation on a C⏚ test file.
 *
 * <h3>CLI Mode - Help:</h3>
 * <pre>
 * java -jar cg-language-server.jar --help
 * </pre>
 */
public class CgLanguageServerMain {

    private static final String VERSION = "3.6.0";

    public static void main(String[] args) {
        // The open-source Verilog compiler runs with no license gate.
        if (args.length == 0) {
            // No arguments - start in LSP mode
            runLspMode();
        } else {
            // CLI mode - parse arguments
            runCliMode(args);
        }
    }

    private static void runLspMode() {
        System.err.println("[CgLanguageServer] Starting C⏚ Language Server with HDL support...");
        try {
            // CRITICAL: Capture the real stdout BEFORE redirecting it.
            // The LSP protocol uses stdout for JSON-RPC messages.
            // Any System.out.println() from the codebase would corrupt the protocol stream,
            // so we redirect System.out to a log file after capturing the real stream.
            OutputStream realStdout = System.out;

            // Redirect System.out to a log file so stray prints don't corrupt LSP
            String logPath = System.getProperty("user.home") + File.separator + "neosyn-server-stdout.log";
            PrintStream logStream = new PrintStream(new FileOutputStream(logPath, true), true);
            System.setOut(logStream);

            // Launch with the standalone generator module for HDL generation
            CgLanguageServerLauncher.launch(
                System.in,
                realStdout,
                new StandaloneGeneratorModule()
            );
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
            case "--stdio":
            case "stdio":
                // VS Code passes --stdio to start in LSP mode
                runLspMode();
                return;

            case "--help":
            case "-h":
            case "help":
                printHelp();
                break;

            case "--version":
            case "-v":
            case "version":
                System.out.println("Neosyn C⏚ Language Server v" + VERSION);
                break;

            case "generate":
            case "gen":
                Diagnostics.printEachOnce();
                runGenerate(args);
                break;

            case "generate-ir":
            case "ir":
                Diagnostics.printEachOnce();
                runGenerateIR(args);
                break;

            case "fsm":
                runFsm(args);
                break;

            case "graph":
            case "network":
                runGraph(args);
                break;

            default:
                System.err.println("Unknown command: " + command);
                System.err.println("Use --help for usage information.");
                System.exit(1);
        }
    }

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
        System.out.println("  --target-vendor <v> generic (default), amd, intel or lattice");
        System.out.println("  --output <dir>      Output directory; relative = to the current directory (default: the project)");
        System.out.println("  --top <entity>      Emit only this entity and what it uses (simple or qualified name)");
        System.out.println("  --timeout <minutes> Stop after this many minutes (default 5; 0 = no limit). Also on");
        System.out.println("                      generate-ir, fsm and graph");
        System.out.println();
        System.out.println("Examples:");
        System.out.println("  java -jar cg-language-server.jar generate /path/to/project");
        System.out.println("  java -jar cg-language-server.jar generate /path/to/file.cg");
        System.out.println();
        System.out.println("Documentation: https://neosyn.io/docs");
    }

    private static CgLanguageServerImpl createServer() {
        System.err.println("[CLI] Initializing Neosyn compiler...");

        // Create custom module that binds our extended language server
        AbstractModule customModule = new AbstractModule() {
            @Override
            protected void configure() {
                bind(CgLanguageServer.class).to(CgLanguageServerImpl.class);
            }
        };

        // Collect all modules
        List<Module> allModules = new ArrayList<>();
        allModules.add(new ServerModule());
        allModules.add(new CgRuntimeModule());
        allModules.add(new CgIdeModule());
        allModules.add(new StandaloneGeneratorModule());
        allModules.add(customModule);

        // Create a combined injector with ALL required modules
        Injector serverInjector = Guice.createInjector(
            Modules2.mixin(allModules.toArray(new Module[0]))
        );

        // Register the language and EMF packages
        new CgStandaloneSetup() {
            @Override
            public Injector createInjector() {
                return serverInjector;
            }
        }.createInjectorAndDoEMFRegistration();

        return serverInjector.getInstance(CgLanguageServerImpl.class);
    }

    /** One command's work, given a fresh server. */
    private interface CliWork {
        void run(CgLanguageServerImpl server) throws Exception;
    }

    /**
     * Wait for a CLI command's result: {@code defaultMinutes}, or {@code --timeout <minutes>} from the
     * command line ({@code 0} = no limit). TRAPS T298: the limits were fixed (5 min, simulate 10), so a
     * large package could not generate in one call, and the expiry printed "Error: null" and a stack
     * trace. It now prints one line naming the limit and how to raise it, and exits 1.
     */
    private static <T> T await(java.util.concurrent.CompletableFuture<T> work, String[] args, String command,
            int defaultMinutes) throws Exception {
        return await(work, timeoutMinutes(args, defaultMinutes), command);
    }

    /** {@code --timeout <minutes>} from the command line, else {@code defaultMinutes}; a bad value exits 1. */
    private static long timeoutMinutes(String[] args, long defaultMinutes) {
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

    private static <T> T await(java.util.concurrent.CompletableFuture<T> work, long minutes, String command)
            throws Exception {
        if (minutes == 0) {
            return work.get();
        }
        try {
            return work.get(minutes, TimeUnit.MINUTES);
        } catch (java.util.concurrent.TimeoutException e) {
            System.err.println("Error: " + command + " did not finish within " + minutes + " minute"
                    + (minutes == 1 ? "" : "s") + "; raise the limit with --timeout <minutes> (0 = no limit)"
                    + ("generate".equals(command) ? ", or generate one network with --top <entity>" : "") + ".");
            System.exit(1);
            return null;
        }
    }

    /**
     * The path argument (args[1]) every compile/view command takes: missing -> "Missing <what>
     * argument" and the usage; absent on disk -> "<Noun> does not exist"; both exit 1 (REFACTOR 2.5:
     * five commands each spelled this out).
     */
    private static File pathArgument(String[] args, String what, String noun, String usage) {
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
    private static Map<String, String> options(String[] args, String... flags) {
        List<String> known = Arrays.asList(flags);
        Map<String, String> opts = new HashMap<>();
        for (int i = 2; i < args.length; i++) {
            if (known.contains(args[i]) && i + 1 < args.length) {
                opts.put(args[i], args[++i]);
            }
        }
        return opts;
    }

    /**
     * Every {@code --clock-period <clock>=<ns>} (repeatable; the last one for a clock wins), or null when none is
     * given. A bad one exits 1 with one line, like {@code --timeout}.
     */
    private static Map<String, Double> clockPeriods(String[] args) {
        Map<String, Double> periods = null;
        for (int i = 2; i < args.length; i++) {
            if (!"--clock-period".equals(args[i])) {
                continue;
            }
            String spec = i + 1 < args.length ? args[++i] : null;
            Map.Entry<String, Double> e = ClockConstraints.parse(spec);
            if (e == null) {
                System.err.println("Error: --clock-period takes <clock>=<ns>, a positive number of ns"
                        + " (e.g. --clock-period clock=8), not '" + spec + "'");
                System.exit(1);
            }
            if (periods == null) {
                periods = new java.util.LinkedHashMap<>();
            }
            periods.put(e.getKey(), e.getValue());
        }
        return periods;
    }

    /** {@code --help} or {@code -h} anywhere after the command. */
    private static boolean wantsHelp(String[] args) {
        for (int i = 1; i < args.length; i++) {
            if ("--help".equals(args[i]) || "-h".equals(args[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * TRAPS T233: {@code <command> --help} / {@code -h} prints {@code usage} and exits 0 (it was read as the
     * path: "Path does not exist: --help"). A {@code --flag} the command does not read is an error naming
     * it, then the usage, exit 2 (it was skipped: {@code generate --entity X} built every entity, exit 0);
     * so is a known flag with no value after it. {@code flags} are the command's flags, each taking a value.
     */
    private static void checkFlags(String[] args, String command, String usage, String... flags) {
        if (wantsHelp(args)) {
            System.out.println(usage);
            System.exit(0);
        }
        List<String> known = Arrays.asList(flags);
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            String problem = null;
            if (known.contains(a)) {
                if (i + 1 < args.length) {
                    i++;
                    continue;
                }
                problem = a + " needs a value";
            } else if (a.startsWith("--")) {
                problem = "unknown option " + a + " for '" + command + "'";
                if ("generate".equals(command) && "--entity".equals(a)) {
                    problem += " (generate selects with --top <name>)";
                } else if ("simulate".equals(command) && "--top".equals(a)) {
                    problem += " (simulate selects with --entity <name>)";
                }
            }
            if (problem != null) {
                System.err.println("Error: " + problem);
                System.err.println(usage);
                System.exit(2);
            }
        }
    }

    /**
     * Create the server and run {@code work}; an exception prints "Error: ..." and its trace, exit 1.
     * A command that returns normally exits 0 HERE: the server's request manager (T231: generate,
     * generate-ir and simulate wait for the queued build through it) leaves an idle pool thread that
     * is not a daemon, and the JVM waited out its 60 s keep-alive after "Success!" -- every CLI
     * generate took 60 s longer.
     */
    private static void runCommand(CliWork work) {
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

    private static void runGenerate(String[] args) {
        String usage = "Usage: java -jar cg-language-server.jar generate <path> [--target verilog|vhdl]"
                + " [--target-vendor generic|amd|intel|lattice] [--output <dir>] [--top <entity>] [--timeout <minutes>]"
                + " [--clock-period <clock>=<ns> ...]"
                + "\n  --output <dir>  relative = to the current directory (default: the project)";
        checkFlags(args, "generate", usage, "--target", "--target-vendor", "--output", "--top", "--timeout",
                "--clock-period");
        File file = pathArgument(args, "path", "Path", usage);
        Map<String, String> opts = options(args, "--target", "--output", "--target-vendor", "--top");
        String target = opts.getOrDefault("--target", "verilog");
        String outputArg = opts.get("--output");
        final String outputDir;
        if (outputArg == null || outputArg.isEmpty()) {
            outputDir = outputArg;
        } else {
            // T13: a relative --output is relative to the CURRENT DIRECTORY, like every other CLI
            // tool. The server resolves a relative outputDirectory against the PROJECT root (right
            // for VS Code, which sends project-relative paths), so the CLI makes it absolute here.
            // normalize(): "./a/../b" must not depend on a/ existing (it failed with "Generated N files").
            outputDir = new File(outputArg).getAbsoluteFile().toPath().normalize().toString();
        }
        Map<String, Double> clockPeriods = clockPeriods(args);

        System.out.println("Generating " + target.toUpperCase() + " from: " + args[1]);

        runCommand(server -> {
            GenerateParams params = new GenerateParams();
            params.setUri(file.toURI().toString());
            params.setTarget(target);
            params.setTargetVendor(opts.get("--target-vendor"));
            params.setTop(opts.get("--top"));
            params.setClockPeriods(clockPeriods);
            if (outputDir != null) {
                params.setOutputDirectory(outputDir);
            }

            GenerateResult result = await(server.generate(params), args, "generate", 5);

            if (result.isSuccess()) {
                int failed = result.getErrors() == null ? 0 : result.getErrors().size();
                if (failed > 0) {
                    System.out.println("Partial success: generated " + result.getGeneratedFiles().size()
                            + " files; " + failed + " entity/entities skipped:");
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
                    for (String n : result.getNotes()) {
                        System.out.println("Note: " + n); // T28: include folders, VHDL analysis order
                    }
                }
            } else {
                System.err.println("Error: " + result.getMessage());
                System.exit(1);
            }
        });
    }

    private static void runFsm(String[] args) {
        String usage = "Usage: java -jar cg-language-server.jar fsm <file.cg> [--task <name>] [--timeout <minutes>]";
        checkFlags(args, "fsm", usage, "--task", "--timeout");
        File file = pathArgument(args, "file", "Path", usage);
        String taskName = options(args, "--task").get("--task");

        runCommand(server -> {
            GetFsmParams params = new GetFsmParams();
            params.setUri(file.toURI().toString());
            params.setTaskName(taskName);

            FsmData fsm = await(server.getFsm(params), args, "fsm", 5);

            if (fsm.getError() != null) {
                System.err.println("Error: " + fsm.getError());
                System.exit(1);
            }

            System.out.println("Task: " + (fsm.getTaskName() != null ? fsm.getTaskName() : "(default)"));
            System.out.println("Initial state: " + fsm.getInitialState());
            System.out.println("States (" + fsm.getStates().size() + "):");
            for (FsmData.StateData s : fsm.getStates()) {
                String span = s.getLines().isEmpty() ? ""
                        : "  lines " + (s.getLine() + 1) + "-" + (s.getEndLine() + 1)
                          + " (" + s.getLines().size() + " stmt line(s))";
                System.out.println("  " + (s.isInitial() ? "* " : "  ") + s.getName() + span);
            }
            System.out.println("Transitions (" + fsm.getTransitions().size() + "):");
            for (FsmData.TransitionData t : fsm.getTransitions()) {
                System.out.println("  " + t.getSource() + " -> " + t.getTarget());
            }
            if (fsm.getStates().isEmpty()) {
                System.out.println("(No FSM — combinational / single-cycle actor.)");
            }
        });
    }

    private static void runGraph(String[] args) {
        String usage = "Usage: java -jar cg-language-server.jar graph <file.cg> [--network <name>] [--timeout <minutes>]";
        // TRAPS T233: --help said `--task` picks the network, the code read only --network, so `--task B`
        // (what the help, and the neosyn-fpga-mcp kit, pass) printed the first network. Both are read now.
        checkFlags(args, "graph", usage, "--network", "--task", "--timeout");
        File file = pathArgument(args, "file", "Path", usage);
        Map<String, String> picked = options(args, "--network", "--task");
        String networkName = picked.getOrDefault("--network", picked.get("--task"));

        runCommand(server -> {
            GetGraphParams params = new GetGraphParams();
            params.setUri(file.toURI().toString());
            params.setNetworkName(networkName);

            GraphData graph = await(server.getGraph(params), args, "graph", 5);

            if (System.getenv("CG_GRAPH_JSON") != null) {
                System.out.println("JSON: " + new com.google.gson.GsonBuilder().create().toJson(graph));
            }

            if (graph.getError() != null) {
                System.err.println("Error: " + graph.getError());
                System.exit(1);
            }

            System.out.println("Network: " + (graph.getNetworkName() != null ? graph.getNetworkName() : "(default)"));
            System.out.println("Inputs (" + graph.getInputPorts().size() + "): " + portList(graph.getInputPorts()));
            System.out.println("Outputs (" + graph.getOutputPorts().size() + "): " + portList(graph.getOutputPorts()));
            System.out.println("Instances (" + graph.getInstances().size() + "):");
            for (GraphData.InstanceData inst : graph.getInstances()) {
                System.out.println("  " + inst.getName() + " : " + inst.getEntityName()
                        + (inst.isNetwork() ? " [network]" : "")
                        + "  in=" + portList(inst.getInputs())
                        + " out=" + portList(inst.getOutputs()));
            }
            System.out.println("Connections (" + graph.getConnections().size() + "):");
            for (GraphData.ConnectionData c : graph.getConnections()) {
                String src = (c.getSourceInstance() != null ? c.getSourceInstance() : "this") + "." + c.getSourcePort();
                String tgt = (c.getTargetInstance() != null ? c.getTargetInstance() : "this") + "." + c.getTargetPort();
                String w = c.getWidth() >= 0 ? "[" + c.getWidth() + "]" : "";
                System.out.println("  " + src + " -> " + tgt + " (" + c.getInterfaceType() + w + ")");
            }
        });
    }

    private static String portList(java.util.List<GraphData.PortData> ports) {
        StringBuilder sb = new StringBuilder();
        for (GraphData.PortData p : ports) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(p.getName());
            if (p.getWidth() >= 0) sb.append(":").append(p.getWidth());
        }
        return "[" + sb + "]";
    }

    private static void runGenerateIR(String[] args) {
        String usage = "Usage: java -jar cg-language-server.jar generate-ir <path> [--timeout <minutes>]";
        checkFlags(args, "generate-ir", usage, "--timeout");
        File file = pathArgument(args, "path", "Path", usage);

        System.out.println("Generating IR from: " + args[1]);

        runCommand(server -> {
            GenerateIRParams params = new GenerateIRParams();
            String uri = file.toURI().toString();
            if (file.isDirectory()) {
                params.setProjectUri(uri);
            } else {
                params.setUri(uri);
            }

            GenerateResult result = await(server.generateIR(params), args, "generate-ir", 5);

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

}
