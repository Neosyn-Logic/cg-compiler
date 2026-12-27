/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.cg.Connect;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Obj;
import com.neosyn.cg.cg.Pair;
import com.neosyn.cg.cg.PortDecl;
import com.neosyn.cg.cg.PortDef;
import com.neosyn.cg.cg.Primitive;
import com.neosyn.cg.cg.SinglePortDecl;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.ide.server.FsmData.StateData;
import com.neosyn.cg.ide.server.FsmData.TransitionData;
import com.neosyn.cg.ide.server.GraphData.ConnectionData;
import com.neosyn.cg.ide.server.GraphData.InstanceData;
import com.neosyn.cg.ide.server.GraphData.PortData;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.FSM;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.dpn.Transition;
import com.neosyn.models.graph.Edge;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/**
 * Extracts FSM and Graph data from Cx AST for VS Code visualization.
 *
 * <p>This class provides static methods to extract:
 * <ul>
 *   <li>FSM data from Task AST nodes (states, transitions)
 *   <li>Graph data from Network AST nodes (instances, connections)
 * </ul>
 */
public final class FsmGraphExtractor {

	private FsmGraphExtractor() {
		// Utility class - no instantiation
	}

	/**
	 * Extract FSM data from a compiled IR {@link Actor}.
	 *
	 * <p>This is the ground-truth path: it reads the very same FSM the Verilog
	 * backend traverses to emit its {@code case (FSM)} block, so the FSM View
	 * matches the generated HDL state-for-state. It supersedes the source-AST
	 * heuristic in {@link #extractFsmFromTask}, which only ever guessed a
	 * setup+loop pair and could not see the states the scheduler splits out
	 * (e.g. one per {@code idle()} cycle or blocking port read).
	 *
	 * <p>An actor with no FSM (a combinational or single-action actor that the
	 * backend emits without a {@code case (FSM)}) leaves {@code result} with no
	 * states — the correct "No FSM" outcome, not an error.
	 */
	public static void extractFsmFromActor(Actor actor, FsmData result) {
		if (actor == null || !actor.hasFsm() || actor.getFsm() == null) {
			// No FSM: combinational / single-cycle actor. Leave states empty so
			// the view shows "No FSM", mirroring the absence of a case(FSM).
			return;
		}

		FSM fsm = actor.getFsm();
		State initial = fsm.getInitialState();

		// Group transitions by source state so each state can advertise the
		// actions it fires and the source line to navigate to. This mirrors the
		// Verilog printer, which renders a state's body from its OUTGOING
		// transitions' actions.
		Map<State, List<Transition>> bySource = new HashMap<>();
		for (Transition transition : fsm.getTransitions()) {
			bySource.computeIfAbsent(transition.getSource(), k -> new ArrayList<>()).add(transition);
		}

		int index = 0;
		for (State state : fsm.getStates()) {
			result.getStates().add(toStateData(state, index, state == initial, bySource.get(state)));
			index++;
		}

		if (initial != null) {
			String initName = initial.getName();
			result.setInitialState((initName == null || initName.isEmpty()) ? "s0" : initName);
		}

		for (Transition transition : fsm.getTransitions()) {
			TransitionData data = toTransitionData(transition);
			if (data != null) {
				result.getTransitions().add(data);
			}
		}

		layoutStatesCircle(result.getStates());
	}

	/** Describes one FSM state, with the source lines its outgoing transitions' actions touch. */
	private static StateData toStateData(State state, int index, boolean isInitial, List<Transition> outgoing) {
		String name = state.getName();
		if (name == null || name.isEmpty()) {
			name = "s" + index;
		}

		StateData data = new StateData(name);
		data.setInitial(isInitial);

		// Gather every source line the state's body touches, so the view can highlight the whole state span
		// and list each statement, not just the action's first line.
		TreeSet<Integer> srcLines = new TreeSet<>();
		if (outgoing != null) {
			for (Transition transition : outgoing) {
				Action action = transition.getAction();
				if (action != null) {
					collectActionLines(action, srcLines);
				}
				// The transition itself also carries source lines.
				if (transition.getLines() != null) {
					for (Integer line : transition.getLines()) {
						if (line != null && line > 0) {
							srcLines.add(line);
						}
					}
				}
			}
		}
		if (!srcLines.isEmpty()) {
			// IR line numbers are 1-based; the editor (and the renderer's navigation) is 0-based.
			data.setLine(srcLines.first() - 1);
			data.setEndLine(srcLines.last() - 1);
			for (Integer line : srcLines) {
				data.getLines().add(line - 1);
			}
		}
		return data;
	}

	/** Describes one FSM transition, or returns null when it lacks a source or a target state. */
	private static TransitionData toTransitionData(Transition transition) {
		State source = transition.getSource();
		State target = transition.getTarget();
		if (source == null || target == null) {
			return null;
		}
		TransitionData data = new TransitionData(source.getName(), target.getName());
		if (transition.getLines() != null) {
			for (Integer line : transition.getLines()) {
				if (line != null && line > 0) {
					data.getLines().add(line - 1);
				}
			}
		}
		return data;
	}

	/**
	 * Collect the 1-based source line numbers of every IR instruction in an
	 * action's body (recursing through nested if/while blocks). These map back
	 * to the C⏚ statements the state executes.
	 */
	private static void collectActionLines(Action action, Set<Integer> lines) {
		Procedure body = action.getBody();
		if (body == null) {
			return;
		}
		Iterator<EObject> contents = body.eAllContents();
		while (contents.hasNext()) {
			EObject object = contents.next();
			if (object instanceof Instruction) {
				int line = ((Instruction) object).getLineNumber();
				if (line > 0) {
					lines.add(line);
				}
			}
		}
	}

	/**
	 * Extract FSM data from a Task AST node.
	 * Creates a state machine representation based on the task's functions.
	 */
	public static void extractFsmFromTask(Task task, FsmData result) {
		// Check for FSM metadata in properties
		int numStates = 2; // Default: setup + loop
		int numTransitions = 2;

		if (task.getProperties() != null) {
			Map<String, Object> props = extractProperties(task.getProperties());
			if (props.containsKey("num_states")) {
				numStates = ((Number) props.get("num_states")).intValue();
			}
			if (props.containsKey("num_transitions")) {
				numTransitions = ((Number) props.get("num_transitions")).intValue();
			}
		}

		// Create states based on function names
		List<String> functions = functionNames(task);
		boolean hasSetup = functions.contains("setup");
		boolean hasLoop = functions.contains("loop");

		// State 0: Initial/Setup
		StateData initState = new StateData("s0");
		initState.setInitial(true);
		if (hasSetup) {
			initState.getActions().add("setup()");
		}
		result.getStates().add(initState);
		result.setInitialState("s0");

		// Create additional states
		for (int i = 1; i < numStates; i++) {
			StateData state = new StateData("s" + i);
			if (i == 1 && hasLoop) {
				state.getActions().add("loop()");
			}
			result.getStates().add(state);
		}

		// Create transitions
		if (numStates >= 2) {
			TransitionData initDone = new TransitionData("s0", "s1");
			initDone.setLabel("init done");
			result.getTransitions().add(initDone);

			TransitionData loop = new TransitionData("s1", "s1");
			loop.setLabel("loop");
			result.getTransitions().add(loop);
		}

		// Add more transitions if specified
		for (int i = 2; i < numTransitions && i < numStates; i++) {
			result.getTransitions().add(new TransitionData("s" + (i - 1), "s" + i));
		}

		// Layout states in a circle
		layoutStatesCircle(result.getStates());
	}

	/** Returns the names of the functions the task declares. */
	private static List<String> functionNames(Task task) {
		List<String> functions = new ArrayList<>();
		for (VarDecl decl : task.getDecls()) {
			for (Variable var : decl.getVariables()) {
				if (var.getBody() != null) {
					functions.add(var.getName());
				}
			}
		}
		return functions;
	}

	/**
	 * Extract Graph data from a Network AST node.
	 * Creates instance and connection data for visualization.
	 */
	public static void extractGraphFromNetwork(Network network, GraphData result) {
		// Extract network input/output ports
		collectPorts(network.getPortDecls(), result.getInputPorts(), result.getOutputPorts());

		// Extract instances, laid out left to right.
		int x = 150;
		for (Inst inst : network.getInstances()) {
			result.getInstances().add(toInstanceData(inst, x));
			x += 150;
		}

		// Extract connections
		for (Connect connect : network.getConnects()) {
			for (VarRef portRef : connect.getPorts()) {
				ConnectionData connection = toConnectionData(connect, portRef);
				if (connection.getSourcePort() != null || connection.getTargetPort() != null) {
					result.getConnections().add(connection);
				}
			}
		}
	}

	/** Describes a source instance as a box at column {@code x}, with the ports of its inline task. */
	private static InstanceData toInstanceData(Inst inst, int x) {
		InstanceData instance = new InstanceData();
		instance.setName(inst.getName());

		// Get entity name
		if (inst.getEntity() != null) {
			instance.setEntityName(inst.getEntity().getName());
		} else if (inst.getTask() != null) {
			instance.setEntityName("anonymous task");
		}

		instance.setX(x);
		instance.setY(100);
		instance.setWidth(100);
		instance.setHeight(60);

		// Extract ports from the task
		Task task = inst.getTask();
		if (task != null) {
			extractTaskPorts(task, instance);
		}
		return instance;
	}

	/** Describes the wire one {@code reads(...)} or {@code writes(...)} port reference makes. */
	private static ConnectionData toConnectionData(Connect connect, VarRef portRef) {
		String instanceName = connect.getInstance() != null ? connect.getInstance().getName() : null;
		boolean isThis = connect.isThis();
		String type = connect.getType();
		// A named connection (`dut.x.reads(...)`) says which port it wires.
		String named = connect.getPort();

		ConnectionData conn = new ConnectionData();
		if ("reads".equals(type)) {
			String portName = getPortName(portRef);
			if (isThis) {
				conn.setSourceInstance(null);
				conn.setSourcePort(portName);
				conn.setTargetInstance(instanceName);
				conn.setTargetPort(named != null ? named : "in");
			} else {
				String[] parts = parsePortRef(portRef);
				if (parts != null) {
					conn.setSourceInstance(parts[0]);
					conn.setSourcePort(parts[1]);
					conn.setTargetInstance(instanceName);
					conn.setTargetPort(named != null ? named : "in");
				}
			}
		} else if ("writes".equals(type)) {
			String portName = getPortName(portRef);
			if (isThis) {
				conn.setSourceInstance(instanceName);
				conn.setSourcePort(named != null ? named : "out");
				conn.setTargetInstance(null);
				conn.setTargetPort(portName);
			}
		}
		return conn;
	}

	/**
	 * Extract Graph data from the COMPILED DPN (dataflow process network) — the
	 * same fully-resolved structure the HDL backend traverses. This is the
	 * ground-truth path, the network-view analogue of {@link
	 * #extractFsmFromActor}: instances, their resolved ports (with width and
	 * interface), and the real connections all come straight from the IR, so
	 * the Network View matches the generated Verilog instead of approximating
	 * it from source text. Multi-line {@code reads(...)}/{@code writes(...)},
	 * named-entity ports (which the AST path could not resolve), struct-
	 * flattened handshakes and monomorphized widths are all handled for free
	 * because no text is parsed.
	 *
	 * @param dpn        compiled network
	 * @param astNetwork source AST network, used only to recover source line
	 *                   numbers for click-to-navigate (may be {@code null})
	 * @param result     output DTO
	 */
	public static void extractGraphFromDpn(DPN dpn, Network astNetwork, GraphData result) {
		// Network boundary ports (driven from / read by the outside world).
		for (Port port : dpn.getInputs()) {
			result.getInputPorts().add(GraphPortTypes.toPortData(null, port, "input"));
		}
		for (Port port : dpn.getOutputs()) {
			result.getOutputPorts().add(GraphPortTypes.toPortData(null, port, "output"));
		}
		result.setClocks(GraphClocks.networkClocks(dpn));

		// Instances and their resolved ports.
		Map<String, int[]> lineByName = instanceLines(astNetwork);
		for (Instance inst : dpn.getInstances()) {
			result.getInstances().add(toCompiledInstanceData(inst, lineByName.get(inst.getName())));
		}

		// Real connections, straight from the DPN graph edges. A null instance
		// on an endpoint means the network boundary ("this" on the client).
		for (Edge edge : dpn.getGraph().getEdges()) {
			if (edge instanceof Connection) {
				ConnectionData connection = toCompiledConnectionData((Connection) edge);
				if (connection != null) {
					result.getConnections().add(connection);
				}
			}
		}
	}

	/**
	 * Recovers source line spans for instances, keyed by instance name, so a click in the view can jump to the
	 * `x = new Foo();` line. Lines are 0-based, as the client expects; the map is empty without a source network.
	 */
	private static Map<String, int[]> instanceLines(Network astNetwork) {
		Map<String, int[]> lineByName = new HashMap<>();
		if (astNetwork == null) {
			return lineByName;
		}
		for (Inst inst : astNetwork.getInstances()) {
			if (inst.getName() == null) {
				continue;
			}
			ICompositeNode node = NodeModelUtils.getNode(inst);
			if (node != null) {
				// NodeModelUtils lines are 1-based.
				lineByName.put(inst.getName(), new int[] { node.getStartLine() - 1, node.getEndLine() - 1 });
			}
		}
		return lineByName;
	}

	/** Describes a compiled instance with its resolved ports and clock domains; {@code span} may be null. */
	private static InstanceData toCompiledInstanceData(Instance inst, int[] span) {
		InstanceData instance = new InstanceData();
		instance.setName(inst.getName());

		Entity entity = inst.getEntity();
		if (entity != null) {
			instance.setEntityName(entity.getSimpleName());
			instance.setNetwork(entity instanceof DPN);
			for (Port port : entity.getInputs()) {
				instance.getInputs().add(GraphPortTypes.toPortData(inst, port, "input"));
			}
			for (Port port : entity.getOutputs()) {
				instance.getOutputs().add(GraphPortTypes.toPortData(inst, port, "output"));
			}
			// Clock domains (read-only: nothing is written back into the DPN).
			instance.setCombinational(GraphClocks.isCombinational(entity));
			instance.setClocks(GraphClocks.instanceClocks(inst));
			instance.setPortClocks(GraphClocks.instancePortClocks(inst));
		}

		if (span != null) {
			instance.setLine(span[0]);
			instance.setEndLine(span[1]);
		}
		return instance;
	}

	/** Describes a compiled connection, or returns null when an endpoint or its port is missing. */
	private static ConnectionData toCompiledConnectionData(Connection connection) {
		Endpoint src = connection.getSourceEndpoint();
		Endpoint tgt = connection.getTargetEndpoint();
		if (src == null || tgt == null || src.getPort() == null || tgt.getPort() == null) {
			return null;
		}

		ConnectionData conn = new ConnectionData();
		conn.setSourceInstance(src.hasInstance() ? src.getInstance().getName() : null);
		conn.setSourcePort(src.getPort().getName());
		conn.setTargetInstance(tgt.hasInstance() ? tgt.getInstance().getName() : null);
		conn.setTargetPort(tgt.getPort().getName());

		// Edge styling follows the source port's type/interface.
		Port carrier = src.getPort();
		int[] classified = GraphPortTypes.classifyType(src.hasInstance() ? src.getInstance() : null, carrier);
		conn.setSignalType(GraphPortTypes.signalTypeName(classified[0]));
		conn.setWidth(classified[1]);
		conn.setInterfaceType(GraphPortTypes.interfaceName(carrier.getInterface()));
		return conn;
	}

	/**
	 * Extract ports from a task definition.
	 */
	public static void extractTaskPorts(Task task, InstanceData instance) {
		collectPorts(task.getPortDecls(), instance.getInputs(), instance.getOutputs());

		// Add default ports if none found
		if (instance.getInputs().isEmpty()) {
			instance.getInputs().add(new PortData("in", "input"));
		}
		if (instance.getOutputs().isEmpty()) {
			instance.getOutputs().add(new PortData("out", "output"));
		}
	}

	/** Sorts the declared ports into {@code inputs} and {@code outputs} by their direction. */
	private static void collectPorts(List<PortDecl> portDecls, List<PortData> inputs, List<PortData> outputs) {
		for (PortDecl portDecl : portDecls) {
			if (!(portDecl instanceof SinglePortDecl)) {
				continue;
			}
			SinglePortDecl singleDecl = (SinglePortDecl) portDecl;
			String direction = singleDecl.getDirection();
			for (PortDef portDef : singleDecl.getPorts()) {
				Variable var = portDef.getVar();
				if (var != null) {
					PortData portData = new PortData(var.getName(), direction);
					if ("in".equals(direction)) {
						inputs.add(portData);
					} else {
						outputs.add(portData);
					}
				}
			}
		}
	}

	/**
	 * Extract properties from an Obj (JSON-like properties block).
	 */
	public static Map<String, Object> extractProperties(Obj obj) {
		Map<String, Object> result = new HashMap<>();
		if (obj != null && obj.getMembers() != null) {
			for (Pair pair : obj.getMembers()) {
				String key = pair.getKey();
				Object value = extractValue(pair.getValue());
				result.put(key, value);
			}
		}
		return result;
	}

	/**
	 * Extract a value from an Element.
	 */
	private static Object extractValue(EObject element) {
		if (element instanceof Primitive) {
			Primitive prim = (Primitive) element;
			if (prim.getValue() != null) {
				String text = prim.getValue().toString();
				try {
					return Integer.parseInt(text);
				} catch (NumberFormatException e) {
					return text;
				}
			}
		}
		return null;
	}

	/**
	 * Get simple port name from VarRef.
	 */
	private static String getPortName(VarRef ref) {
		if (ref != null && !ref.getObjects().isEmpty()) {
			return ref.getObjects().get(ref.getObjects().size() - 1).getName();
		}
		return "unknown";
	}

	/**
	 * Parse a port reference like "instance.port" into [instance, port].
	 */
	private static String[] parsePortRef(VarRef ref) {
		if (ref != null && ref.getObjects().size() >= 2) {
			String instance = ref.getObjects().get(0).getName();
			String port = ref.getObjects().get(1).getName();
			return new String[] { instance, port };
		}
		return null;
	}

	/**
	 * Layout states in a circular pattern.
	 */
	public static void layoutStatesCircle(List<StateData> states) {
		int centerX = 200;
		int centerY = 150;
		int radius = 100;

		int n = states.size();
		if (n == 0) {
			return;
		}

		for (int i = 0; i < n; i++) {
			double angle = 2 * Math.PI * i / n - Math.PI / 2;
			int x = centerX + (int) (radius * Math.cos(angle));
			int y = centerY + (int) (radius * Math.sin(angle));
			states.get(i).setX(x);
			states.get(i).setY(y);
		}
	}
}
