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
 * FSM (Finite State Machine) data returned by neosyn/getFsm.
 * Contains states and transitions for visualization.
 */
public class FsmData {

	private String taskName;
	private String initialState;
	private List<StateData> states = new ArrayList<>();
	private List<TransitionData> transitions = new ArrayList<>();
	private String error;

	/** Creates an empty instance; the JSON binding fills the fields. */
	public FsmData() {
		// Empty on purpose: the JSON binding fills the fields.
	}

	/** Returns the task name. */
	public String getTaskName() {
		return taskName;
	}

	/** Sets the task name. */
	public void setTaskName(String taskName) {
		this.taskName = taskName;
	}

	/** Returns the initial state. */
	public String getInitialState() {
		return initialState;
	}

	/** Sets the initial state. */
	public void setInitialState(String initialState) {
		this.initialState = initialState;
	}

	/** Returns the states. */
	public List<StateData> getStates() {
		return states;
	}

	/** Sets the states. */
	public void setStates(List<StateData> states) {
		this.states = states;
	}

	/** Returns the transitions. */
	public List<TransitionData> getTransitions() {
		return transitions;
	}

	/** Sets the transitions. */
	public void setTransitions(List<TransitionData> transitions) {
		this.transitions = transitions;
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
	 * State data for FSM visualization.
	 */
	public static class StateData {
		private String name;
		private boolean isInitial;
		private int x;
		private int y;
		private int line;
		private int endLine;
		private List<String> actions = new ArrayList<>();
		private List<Integer> lines = new ArrayList<>();

		/** Creates an empty instance; the JSON binding fills the fields. */
		public StateData() {
			// Empty on purpose: the JSON binding fills the fields.
		}

		/** Creates an instance with the given values. */
		public StateData(String name) {
			this.name = name;
		}

		/** Returns the name. */
		public String getName() {
			return name;
		}

		/** Sets the name. */
		public void setName(String name) {
			this.name = name;
		}

		/** Returns whether initial. */
		public boolean isInitial() {
			return isInitial;
		}

		/** Sets the initial. */
		public void setInitial(boolean initial) {
			isInitial = initial;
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

		/** Returns the actions. */
		public List<String> getActions() {
			return actions;
		}

		/** Sets the actions. */
		public void setActions(List<String> actions) {
			this.actions = actions;
		}

		/** Distinct 0-based source line numbers covered by this state's body. */
		public List<Integer> getLines() {
			return lines;
		}

		/** Sets the lines. */
		public void setLines(List<Integer> lines) {
			this.lines = lines;
		}
	}

	/**
	 * Transition data for FSM visualization.
	 */
	public static class TransitionData {
		private String source;
		private String target;
		private String action;
		private String label;
		private List<Integer> lines = new ArrayList<>();

		/** Creates an empty instance; the JSON binding fills the fields. */
		public TransitionData() {
			// Empty on purpose: the JSON binding fills the fields.
		}

		/** Creates an instance with the given values. */
		public TransitionData(String source, String target) {
			this.source = source;
			this.target = target;
		}

		/** Returns the source. */
		public String getSource() {
			return source;
		}

		/** Sets the source. */
		public void setSource(String source) {
			this.source = source;
		}

		/** Returns the target. */
		public String getTarget() {
			return target;
		}

		/** Sets the target. */
		public void setTarget(String target) {
			this.target = target;
		}

		/** Returns the action. */
		public String getAction() {
			return action;
		}

		/** Sets the action. */
		public void setAction(String action) {
			this.action = action;
		}

		/** Returns the label. */
		public String getLabel() {
			return label;
		}

		/** Sets the label. */
		public void setLabel(String label) {
			this.label = label;
		}

		/** Returns the lines. */
		public List<Integer> getLines() {
			return lines;
		}

		/** Sets the lines. */
		public void setLines(List<Integer> lines) {
			this.lines = lines;
		}
	}
}
