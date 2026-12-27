/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.util.ArrayList;
import java.util.List;

/**
 * Graph (DPN - Dataflow Process Network) data returned by neosyn/getGraph.
 * Contains instances (actors) and connections for visualization.
 */
public class GraphData {

	private String networkName;
	private List<PortData> inputPorts = new ArrayList<>();
	private List<PortData> outputPorts = new ArrayList<>();
	private List<InstanceData> instances = new ArrayList<>();
	private List<ConnectionData> connections = new ArrayList<>();
	/** The network's clocks, in declaration order (Network View clock domains). */
	private List<String> clocks = new ArrayList<>();
	private String error;

	/** Creates an empty instance; the JSON binding fills the fields. */
	public GraphData() {
		// Empty on purpose: the JSON binding fills the fields.
	}

	/** Returns the network name. */
	public String getNetworkName() {
		return networkName;
	}

	/** Sets the network name. */
	public void setNetworkName(String networkName) {
		this.networkName = networkName;
	}

	/** Returns the input ports. */
	public List<PortData> getInputPorts() {
		return inputPorts;
	}

	/** Sets the input ports. */
	public void setInputPorts(List<PortData> inputPorts) {
		this.inputPorts = inputPorts;
	}

	/** Returns the output ports. */
	public List<PortData> getOutputPorts() {
		return outputPorts;
	}

	/** Sets the output ports. */
	public void setOutputPorts(List<PortData> outputPorts) {
		this.outputPorts = outputPorts;
	}

	/** Returns the instances. */
	public List<InstanceData> getInstances() {
		return instances;
	}

	/** Sets the instances. */
	public void setInstances(List<InstanceData> instances) {
		this.instances = instances;
	}

	/** Returns the connections. */
	public List<ConnectionData> getConnections() {
		return connections;
	}

	/** Sets the connections. */
	public void setConnections(List<ConnectionData> connections) {
		this.connections = connections;
	}

	/** Returns the clocks. */
	public List<String> getClocks() {
		return clocks;
	}

	/** Sets the clocks. */
	public void setClocks(List<String> clocks) {
		this.clocks = clocks;
	}

	/** Returns the error. */
	public String getError() {
		return error;
	}

	/** Sets the error. */
	public void setError(String error) {
		this.error = error;
	}

	/**
	 * Port data for network inputs/outputs.
	 */
	public static class PortData {
		private String name;
		private String type;
		private String direction; // "input" or "output"
		private int width = -1;            // bus width in bits; -1 = unknown/none
		private String signalType;         // "bool" | "bus" | "custom"
		private String interfaceType;      // "bare" | "push" | "stream" | "confirm"
		private int x;
		private int y;

		/** Creates an empty instance; the JSON binding fills the fields. */
		public PortData() {
			// Empty on purpose: the JSON binding fills the fields.
		}

		/** Creates an instance with the given values. */
		public PortData(String name, String direction) {
			this.name = name;
			this.direction = direction;
		}

		/** Returns the width. */
		public int getWidth() {
			return width;
		}

		/** Sets the width. */
		public void setWidth(int width) {
			this.width = width;
		}

		/** Returns the signal type. */
		public String getSignalType() {
			return signalType;
		}

		/** Sets the signal type. */
		public void setSignalType(String signalType) {
			this.signalType = signalType;
		}

		/** Returns the interface type. */
		public String getInterfaceType() {
			return interfaceType;
		}

		/** Sets the interface type. */
		public void setInterfaceType(String interfaceType) {
			this.interfaceType = interfaceType;
		}

		/** Returns the name. */
		public String getName() {
			return name;
		}

		/** Sets the name. */
		public void setName(String name) {
			this.name = name;
		}

		/** Returns the type. */
		public String getType() {
			return type;
		}

		/** Sets the type. */
		public void setType(String type) {
			this.type = type;
		}

		/** Returns the direction. */
		public String getDirection() {
			return direction;
		}

		/** Sets the direction. */
		public void setDirection(String direction) {
			this.direction = direction;
		}

		/** Returns the x. */
		public int getX() {
			return x;
		}

		/** Sets the x. */
		public void setX(int x) {
			this.x = x;
		}

		/** Returns the y. */
		public int getY() {
			return y;
		}

		/** Sets the y. */
		public void setY(int y) {
			this.y = y;
		}
	}

	/**
	 * Instance (actor) data for DPN visualization.
	 */
	public static class InstanceData {
		private String name;
		private String entityName;
		private List<PortData> inputs = new ArrayList<>();
		private List<PortData> outputs = new ArrayList<>();
		private int line = -1;       // 0-based source line of the instantiation
		private int endLine = -1;    // 0-based end line
		private boolean network;     // true if the instantiated entity is a network
		/** Network clocks this instance runs on, distinct (empty: combinational or unknown). */
		private List<String> clocks = new ArrayList<>();
		/** Port name -> network clock, for each port whose clock is known. */
		private java.util.Map<String, String> portClocks = new java.util.LinkedHashMap<>();
		private boolean combinational;
		private int x;
		private int y;
		private int width;
		private int height;

		/** Creates an empty instance; the JSON binding fills the fields. */
		public InstanceData() {
			// Empty on purpose: the JSON binding fills the fields.
		}

		/** Creates an instance with the given values. */
		public InstanceData(String name, String entityName) {
			this.name = name;
			this.entityName = entityName;
		}

		/** Returns the clocks. */
		public List<String> getClocks() {
			return clocks;
		}

		/** Sets the clocks. */
		public void setClocks(List<String> clocks) {
			this.clocks = clocks;
		}

		/** Returns the port clocks. */
		public java.util.Map<String, String> getPortClocks() {
			return portClocks;
		}

		/** Sets the port clocks. */
		public void setPortClocks(java.util.Map<String, String> portClocks) {
			this.portClocks = portClocks;
		}

		/** Returns whether combinational. */
		public boolean isCombinational() {
			return combinational;
		}

		/** Sets the combinational. */
		public void setCombinational(boolean combinational) {
			this.combinational = combinational;
		}

		/** Returns the line. */
		public int getLine() {
			return line;
		}

		/** Sets the line. */
		public void setLine(int line) {
			this.line = line;
		}

		/** Returns the end line. */
		public int getEndLine() {
			return endLine;
		}

		/** Sets the end line. */
		public void setEndLine(int endLine) {
			this.endLine = endLine;
		}

		/** Returns whether network. */
		public boolean isNetwork() {
			return network;
		}

		/** Sets the network. */
		public void setNetwork(boolean network) {
			this.network = network;
		}

		/** Returns the name. */
		public String getName() {
			return name;
		}

		/** Sets the name. */
		public void setName(String name) {
			this.name = name;
		}

		/** Returns the entity name. */
		public String getEntityName() {
			return entityName;
		}

		/** Sets the entity name. */
		public void setEntityName(String entityName) {
			this.entityName = entityName;
		}

		/** Returns the inputs. */
		public List<PortData> getInputs() {
			return inputs;
		}

		/** Sets the inputs. */
		public void setInputs(List<PortData> inputs) {
			this.inputs = inputs;
		}

		/** Returns the outputs. */
		public List<PortData> getOutputs() {
			return outputs;
		}

		/** Sets the outputs. */
		public void setOutputs(List<PortData> outputs) {
			this.outputs = outputs;
		}

		/** Returns the x. */
		public int getX() {
			return x;
		}

		/** Sets the x. */
		public void setX(int x) {
			this.x = x;
		}

		/** Returns the y. */
		public int getY() {
			return y;
		}

		/** Sets the y. */
		public void setY(int y) {
			this.y = y;
		}

		/** Returns the width. */
		public int getWidth() {
			return width;
		}

		/** Sets the width. */
		public void setWidth(int width) {
			this.width = width;
		}

		/** Returns the height. */
		public int getHeight() {
			return height;
		}

		/** Sets the height. */
		public void setHeight(int height) {
			this.height = height;
		}
	}

	/**
	 * Connection data for DPN visualization.
	 */
	public static class ConnectionData {
		private String sourceInstance; // null for network input port
		private String sourcePort;
		private String targetInstance; // null for network output port
		private String targetPort;
		private int width = -1;            // bus width in bits; -1 = unknown/none
		private String signalType;         // "bool" | "bus" | "custom"
		private String interfaceType;      // "bare" | "push" | "stream" | "confirm"

		/** Creates an empty instance; the JSON binding fills the fields. */
		public ConnectionData() {
			// Empty on purpose: the JSON binding fills the fields.
		}

		/** Creates a connection from {@code sourceInstance.sourcePort} to {@code targetInstance.targetPort}. */
		public ConnectionData(String sourceInstance, String sourcePort,
				String targetInstance, String targetPort) {
			this.sourceInstance = sourceInstance;
			this.sourcePort = sourcePort;
			this.targetInstance = targetInstance;
			this.targetPort = targetPort;
		}

		/** Returns the width. */
		public int getWidth() {
			return width;
		}

		/** Sets the width. */
		public void setWidth(int width) {
			this.width = width;
		}

		/** Returns the signal type. */
		public String getSignalType() {
			return signalType;
		}

		/** Sets the signal type. */
		public void setSignalType(String signalType) {
			this.signalType = signalType;
		}

		/** Returns the interface type. */
		public String getInterfaceType() {
			return interfaceType;
		}

		/** Sets the interface type. */
		public void setInterfaceType(String interfaceType) {
			this.interfaceType = interfaceType;
		}

		/** Returns the source instance. */
		public String getSourceInstance() {
			return sourceInstance;
		}

		/** Sets the source instance. */
		public void setSourceInstance(String sourceInstance) {
			this.sourceInstance = sourceInstance;
		}

		/** Returns the source port. */
		public String getSourcePort() {
			return sourcePort;
		}

		/** Sets the source port. */
		public void setSourcePort(String sourcePort) {
			this.sourcePort = sourcePort;
		}

		/** Returns the target instance. */
		public String getTargetInstance() {
			return targetInstance;
		}

		/** Sets the target instance. */
		public void setTargetInstance(String targetInstance) {
			this.targetInstance = targetInstance;
		}

		/** Returns the target port. */
		public String getTargetPort() {
			return targetPort;
		}

		/** Sets the target port. */
		public void setTargetPort(String targetPort) {
			this.targetPort = targetPort;
		}
	}
}
