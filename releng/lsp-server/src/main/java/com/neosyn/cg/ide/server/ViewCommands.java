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
import static com.neosyn.cg.ide.server.CliSupport.options;
import static com.neosyn.cg.ide.server.CliSupport.pathArgument;
import static com.neosyn.cg.ide.server.CliSupport.runCommand;

import com.google.gson.GsonBuilder;
import java.io.File;
import java.util.List;
import java.util.Map;

/** The {@code fsm} and {@code graph} commands: print what the compiler built for a task or a network. */
final class ViewCommands {

	private static final int TIMEOUT_MINUTES = 5;

	private ViewCommands() {
	}

	static void runFsm(String[] args) {
		String usage = "Usage: java -jar cg-language-server.jar fsm <file.cg> [--task <name>] [--timeout <minutes>]";
		checkFlags(args, "fsm", usage, "--task", "--timeout");
		File file = pathArgument(args, "file", "Path", usage);
		String taskName = options(args, "--task").get("--task");

		runCommand(server -> {
			GetFsmParams params = new GetFsmParams();
			params.setUri(file.toURI().toString());
			params.setTaskName(taskName);

			FsmData fsm = await(server.getFsm(params), args, "fsm", TIMEOUT_MINUTES);
			if (fsm.getError() != null) {
				System.err.println("Error: " + fsm.getError());
				System.exit(1);
			}
			printFsm(fsm);
		});
	}

	private static void printFsm(FsmData fsm) {
		System.out.println("Task: " + (fsm.getTaskName() != null ? fsm.getTaskName() : "(default)"));
		System.out.println("Initial state: " + fsm.getInitialState());
		System.out.println("States (" + fsm.getStates().size() + "):");
		for (FsmData.StateData s : fsm.getStates()) {
			String span = s.getLines().isEmpty() ? ""
					: "  lines " + (s.getLine() + 1) + "-" + (s.getEndLine() + 1) + " (" + s.getLines().size()
							+ " stmt line(s))";
			System.out.println("  " + (s.isInitial() ? "* " : "  ") + s.getName() + span);
		}
		System.out.println("Transitions (" + fsm.getTransitions().size() + "):");
		for (FsmData.TransitionData t : fsm.getTransitions()) {
			System.out.println("  " + t.getSource() + " -> " + t.getTarget());
		}
		if (fsm.getStates().isEmpty()) {
			System.out.println("(No FSM — combinational / single-cycle actor.)");
		}
	}

	static void runGraph(String[] args) {
		String usage = "Usage: java -jar cg-language-server.jar graph <file.cg> [--network <name>]"
				+ " [--timeout <minutes>]";
		// Both --network and --task pick the network: the help and the neosyn-fpga-mcp kit pass --task.
		checkFlags(args, "graph", usage, "--network", "--task", "--timeout");
		File file = pathArgument(args, "file", "Path", usage);
		Map<String, String> picked = options(args, "--network", "--task");
		String networkName = picked.getOrDefault("--network", picked.get("--task"));

		runCommand(server -> {
			GetGraphParams params = new GetGraphParams();
			params.setUri(file.toURI().toString());
			params.setNetworkName(networkName);

			GraphData graph = await(server.getGraph(params), args, "graph", TIMEOUT_MINUTES);
			if (System.getenv("CG_GRAPH_JSON") != null) {
				System.out.println("JSON: " + new GsonBuilder().create().toJson(graph));
			}
			if (graph.getError() != null) {
				System.err.println("Error: " + graph.getError());
				System.exit(1);
			}
			printGraph(graph);
		});
	}

	private static void printGraph(GraphData graph) {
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
	}

	private static String portList(List<GraphData.PortData> ports) {
		StringBuilder sb = new StringBuilder();
		for (GraphData.PortData p : ports) {
			if (sb.length() > 0) {
				sb.append(", ");
			}
			sb.append(p.getName());
			if (p.getWidth() >= 0) {
				sb.append(":").append(p.getWidth());
			}
		}
		return "[" + sb + "]";
	}
}
