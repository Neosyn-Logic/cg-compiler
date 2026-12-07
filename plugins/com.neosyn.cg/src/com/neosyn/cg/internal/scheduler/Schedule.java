/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.scheduler;

import static com.neosyn.models.util.SwitchUtil.visit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.Switch;

import com.google.common.base.Predicate;
import com.google.common.collect.Iterables;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.Enter;
import com.neosyn.cg.cg.Leave;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.services.IfSimpleSwitch;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.InterfaceType;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.node.Node;
import com.neosyn.models.util.Void;

/**
 * This class tracks the reads/writes in a current task, and is used to compute the cycle-accurate
 * behavior.
 * 
 * @author Synflow team (now Neosyn)
 * 
 */
public class Schedule {

	/** Push inputs whose reads a simple if's enclosing branches guard with available() (option C). */
	private final Deque<List<Port>> guardedReads = new ArrayDeque<>();


	/**
	 * Returns <code>true</code> if the given list of objects is empty (or contains only Enter/Leave
	 * objects).
	 * 
	 * @param eObjects
	 *            a list of objects (like <code>transition.getBody()</code> or
	 *            <code>transition.getScheduler()</code>).
	 * @return true if the list is assimilated to empty
	 */
	public static boolean isEmpty(List<EObject> eObjects) {
		// returns true if iterable is empty or it just contains Enter/Leave instances
		return Iterables.all(eObjects, new Predicate<EObject>() {
			@Override
			public boolean apply(EObject eObject) {
				return eObject instanceof Enter || eObject instanceof Leave;
			}
		});
	}

	protected final Actor actor;

	/**
	 * TRAPS T31: a handshaked read registered in a cycle that had ALREADY written a port -- the
	 * source says "send, then wait for the answer" inside one action. Recorded per actor so the
	 * network-level check (TransformationHandler) can see whether the answer comes from the very
	 * instance the request goes to, which can never complete. Kept outside the model on purpose;
	 * the actor is the key and is cleared before it is scheduled again.
	 */
	public static final class ReadAfterWrite {
		public final Port read;
		public final VarRef ref;
		public final List<Port> writtenBefore;

		ReadAfterWrite(Port read, VarRef ref, List<Port> writtenBefore) {
			this.read = read;
			this.ref = ref;
			this.writtenBefore = writtenBefore;
		}
	}

	private static final Map<Actor, Set<ReadAfterWrite>> READS_AFTER_WRITE =
			Collections.synchronizedMap(new WeakHashMap<>());

	public static Set<ReadAfterWrite> readsAfterWrite(Actor actor) {
		Set<ReadAfterWrite> set = READS_AFTER_WRITE.get(actor);
		return set == null ? Collections.emptySet() : set;
	}

	public static void forgetReadsAfterWrite(Actor actor) {
		READS_AFTER_WRITE.remove(actor);
		WRITE_SPLITS.remove(actor);
		BARE_REREADS.remove(actor);
		GUARDED_READS.remove(actor);
		if (actor.getProperties() != null) {
			actor.getProperties().remove(PROP_GUARDED_STREAM_READS);
		}
	}

	/**
	 * T45 option C: the push inputs read only under their own {@code available()}, by the source
	 * variable the read names. Such a read is kept out of every input pattern ({@link #read}), so a
	 * check that asks "which states read this port?" from the patterns alone misses it
	 * (PushInputMissedCheck, T227). Recorded per actor, not per action: the branch actions a read is
	 * registered on are merged into others by {@code addPatterns} (IfBehaviorMono.join,
	 * DpnFactory.copy), which carries patterns only -- the check finds the states that do the read
	 * in the transitions' bodies instead.
	 */
	private static final Map<Actor, Map<Variable, Port>> GUARDED_READS =
			Collections.synchronizedMap(new WeakHashMap<>());

	/** The push inputs read under their own available() in {@code actor}, by source variable. */
	public static Map<Variable, Port> guardedReads(Actor actor) {
		Map<Variable, Port> map = GUARDED_READS.get(actor);
		return map == null ? Collections.emptyMap() : map;
	}

	/**
	 * Actor property (JSON array of port names): the stream inputs read under their own
	 * {@code available()} and kept out of every pattern (T45 option C step 3.1). Read by
	 * AddReadyAssignments, which drives their {@code ready} from the condition of the arm that
	 * reads them. A property, not a side map: it travels with the actor into the HDL passes.
	 */
	public static final String PROP_GUARDED_STREAM_READS = "cgGuardedStreamReads";

	private static void markGuardedStreamRead(Actor actor, String portName) {
		if (portName == null) {
			return;
		}
		JsonObject properties = actor.getProperties();
		if (properties == null) {
			properties = new JsonObject();
			actor.setProperties(properties);
		}
		JsonArray names = properties.getAsJsonArray(PROP_GUARDED_STREAM_READS);
		if (names == null) {
			names = new JsonArray();
			properties.add(PROP_GUARDED_STREAM_READS, names);
		}
		for (JsonElement e : names) {
			if (portName.equals(e.getAsString())) {
				return;
			}
		}
		names.add(portName);
	}

	/**
	 * TRAPS T227: a write to a port the current cycle had ALREADY written -- the scheduler starts a
	 * new cycle there, so one pass of the loop takes more than one cycle on that path. Recorded per
	 * actor (like {@link ReadAfterWrite}) for PushInputMissedCheck: a push input read in only some
	 * of the resulting states loses the values sent while the task is in the others.
	 */
	public static final class WriteSplit {
		public final Port port;
		public final StatementWrite write;

		WriteSplit(Port port, StatementWrite write) {
			this.port = port;
			this.write = write;
		}
	}

	private static final Map<Actor, Set<WriteSplit>> WRITE_SPLITS =
			Collections.synchronizedMap(new WeakHashMap<>());

	public static Set<WriteSplit> writeSplits(Actor actor) {
		Set<WriteSplit> set = WRITE_SPLITS.get(actor);
		return set == null ? Collections.emptySet() : set;
	}

	/**
	 * TRAPS T282: reads of a BARE port that the same pass had already read -- the scheduler starts
	 * a new clock there, so the read returns the port's value one clock (or more) later.
	 */
	private static final Map<Actor, Set<VarRef>> BARE_REREADS =
			Collections.synchronizedMap(new WeakHashMap<>());

	public static Set<VarRef> bareRereads(Actor actor) {
		Set<VarRef> set = BARE_REREADS.get(actor);
		return set == null ? Collections.emptySet() : set;
	}

	/**
	 * TRAPS T288: the bare ports read EARLIER in this pass, by an action before an IMPLICIT split (a
	 * second write, a re-read, available() after a read, ready() after a write). `if (lost.read())
	 * { q.write(true); } q.write(lost.read());` split at the second write, so the re-read of `lost`
	 * landed in a fresh action where hasBeenRead was false: one clock later, and no T282 warning.
	 * An explicit boundary (fence;, a loop, idle, setup -> loop) carries nothing.
	 */
	private static final class Carried {
		final Set<Port> ports;
		/** The statement or reference whose implicit split started the current cycle. */
		final EObject splitAt;
		final String splitWhy;

		Carried(Set<Port> ports, EObject splitAt, String splitWhy) {
			this.ports = ports;
			this.splitAt = splitAt;
			this.splitWhy = splitWhy;
		}
	}

	private static final Map<Action, Carried> PASS_BARE_READS =
			Collections.synchronizedMap(new WeakHashMap<>());

	/** A bare read of a port read before an implicit split in the same pass, and that split (T288). */
	public static final class CarriedReread {
		public final VarRef read;
		public final EObject splitAt;
		public final String splitWhy;

		CarriedReread(VarRef read, EObject splitAt, String splitWhy) {
			this.read = read;
			this.splitAt = splitAt;
			this.splitWhy = splitWhy;
		}
	}

	private static final Map<Actor, List<CarriedReread>> CARRIED_REREADS =
			Collections.synchronizedMap(new WeakHashMap<>());

	public static List<CarriedReread> carriedRereads(Actor actor) {
		List<CarriedReread> list = CARRIED_REREADS.get(actor);
		return list == null ? Collections.emptyList() : list;
	}

	private Carried carried() {
		return PASS_BARE_READS.get(getAction());
	}

	/** Starts a new cycle the code did not ask for, carrying this pass's bare reads (TRAPS T288). */
	private void startImplicitCycle(EObject splitAt, String splitWhy) {
		Carried before = carried();
		Set<Port> ports = before == null ? new LinkedHashSet<>() : new LinkedHashSet<>(before.ports);
		for (Port p : getAction().getInputPattern().getPorts()) {
			if (p.getInterface() == InterfaceType.BARE) {
				ports.add(p);
			}
		}
		startNewCycle();
		if (!disableCycles && !ports.isEmpty()) {
			PASS_BARE_READS.put(getAction(), new Carried(ports, splitAt, splitWhy));
		}
	}

	protected final IInstantiator instantiator;

	private final List<ICycleListener> listeners;

	private Node node;

	private boolean usePeek;

	/**
	 * When true, cycle starting is disabled. Used for combinational actors where
	 * all logic must execute in a single "instant" without cycle boundaries.
	 */
	private boolean disableCycles;

	public Schedule(IInstantiator instantiator, Actor actor) {
		this.instantiator = instantiator;
		this.actor = actor;
		node = new Node(DpnFactory.eINSTANCE.createActionEmpty());
		listeners = new ArrayList<>();
		disableCycles = false;
	}

	/**
	 * Disables cycle starting for this schedule. Used for combinational actors.
	 */
	public void setDisableCycles(boolean disableCycles) {
		this.disableCycles = disableCycles;
	}

	/**
	 * Creates a new schedule whose reads/writes are copied from the given schedule.
	 * 
	 * @param schedule
	 *            an existing schedule
	 */
	public Schedule(Schedule schedule) {
		this(schedule.instantiator, schedule.actor);
		DpnFactory.eINSTANCE.addPatterns(getAction(), schedule.getAction());
		// After an `if` in which only some branches broke the cycle, several transitions are open
		// and the node's own action is the one from BEFORE that `if`. CycleDetector works on this
		// copy, so it never saw a port that an open path had already written: `if (k == 9) {
		// b.write(..); } if (k == 21) { b.write(..); } ... if (w == 5) { b.write(..); }` judged the
		// last `if` single-cycle, the write on the paths that had written `b` started a cycle inside
		// it anyway, and those transitions were orphaned -- the write and everything after it lost
		// on both back ends, or a compiler NPE (TRAPS T221; T135/T217 were the same blind spot for
		// writes and reads). Copy every open path's patterns too.
		if (schedule instanceof ScheduleFsm) {
			for (com.neosyn.models.dpn.Transition transition : ((ScheduleFsm) schedule).getTransitions()) {
				if (transition.getTarget() == null && transition.getAction() != null
						&& transition.getAction() != schedule.getAction()) {
					DpnFactory.eINSTANCE.addPatterns(getAction(), transition.getAction());
				}
			}
		}
		listeners.addAll(schedule.listeners);
	}

	public void addListener(ICycleListener listener) {
		this.listeners.add(listener);
	}

	/**
	 * Before testing if the port is available, if it has already been read starts a new cycle.
	 *
	 * @param ref
	 *            reference to an input port
	 */
	public void available(VarRef ref) {
		Port port = patternPort(ref);
		if (port == null) {
			// Port could not be resolved (e.g., built-in entity port like line1.q)
			return;
		}
		if (hasBeenRead(port)) {
			startImplicitCycle(ref, "`" + port.getName() + ".available()` after a read of `" + port.getName() + "`");
		}
	}

	/**
	 * The port a read, write or test of {@code ref} registers in the patterns. A STRUCT port has no
	 * Port of its own: it fans out to field ports, and for a push/stream struct only the FIRST field
	 * carries the handshake (SkeletonMaker, Tier 2.4). That field stands for the whole struct here.
	 * Returning null for it -- as before -- left every struct read and write out of the patterns:
	 * the reader never asserted ready nor waited on valid, and a stream struct through a task hung
	 * in Verilog (TRAPS T169). Null still means "not a port of this actor" (a built-in's port).
	 */
	private Port patternPort(VarRef ref) {
		Port port = instantiator.getPort(actor, ref);
		if (port != null) {
			return port;
		}
		Map<String, Port> fields = instantiator.getStructPortFields(actor, ref);
		return fields == null || fields.isEmpty() ? null : fields.values().iterator().next();
	}

	/**
	 * Returns the current action holding the peek/input/output patterns.
	 * 
	 * @return an action
	 */
	protected final Action getAction() {
		return getAction(node);
	}

	/**
	 * Returns the action associated with the given node.
	 * 
	 * @param node
	 *            a node
	 * @return an action
	 */
	protected Action getAction(Node node) {
		return (Action) node.getContent();
	}

	public Node getNode() {
		return node;
	}

	/**
	 * Returns <code>true</code> if the port has been read in the current cycle.
	 * 
	 * @param port
	 *            an input port
	 * @return a boolean
	 */
	protected boolean hasBeenRead(Port port) {
		return getAction().getInputPattern().contains(port);
	}

	/**
	 * Returns <code>true</code> if the port has been written in the current cycle.
	 * 
	 * @param port
	 *            an output port
	 * @return a boolean
	 */
	protected boolean hasBeenWritten(Port port) {
		return getAction().getOutputPattern().contains(port);
	}

	protected final void newCycleStarted() {
		int i = 0; 
		while (i < listeners.size()) {
			ICycleListener listener = listeners.get(i);
			int size = listeners.size();
			listener.newCycleStarted();
			if (size == listeners.size() && listener == listeners.get(i)) {
				i++;
			}
		}
	}

	/**
	 * Adds peeks to reads.
	 * 
	 * @param action
	 */
	public final void promotePeeks(Action action) {
		action.getInputPattern().add(action.getPeekPattern());
	}

	/**
	 * Registers a read from the given port.
	 *
	 * @param ref
	 *            reference to an input port
	 */
	public void read(VarRef ref) {
		Port port = patternPort(ref);
		if (port == null) {
			// Port could not be resolved (e.g., built-in entity port like line1.q)
			// Skip pattern registration - the port will be handled during code generation
			return;
		}
		if (!hasBeenRead(port) && isGuardedRead(port)) {
			// T45 option C: a push read in a simple if's branch guarded by the port's own
			// available() never waits -- it stays out of the input pattern, and so out of the
			// action's guard (which is the AND of the pattern's valids). The arm reads the port
			// only in a cycle its valid is up; a push input has nothing to consume. Recorded, so
			// the T227 check still knows this action reads the port.
			// Step 3.1: a STREAM read may be guarded too (GuardedStreamRead). It has a ready to
			// raise, which AddReadyAssignments drives from the arm's condition; the port is
			// marked on the actor so it knows which loads to look for.
			if (port.getInterface() != null && port.getInterface().isSyncReady()) {
				markGuardedStreamRead(actor, port.getName());
			} else {
				GUARDED_READS.computeIfAbsent(actor, a -> Collections.synchronizedMap(new LinkedHashMap<>()))
						.put(ref.getVariable(), port);
			}
			return;
		}
		Carried carried = carried();
		if (!hasBeenRead(port) && port.getInterface() == InterfaceType.BARE && carried != null
				&& carried.ports.contains(port)) {
			// TRAPS T288: read before an implicit split in this same pass -- this read is already a
			// clock (or more) later than that one; the split, not this read, added the clock.
			CARRIED_REREADS.computeIfAbsent(actor, a -> Collections.synchronizedList(new ArrayList<>()))
					.add(new CarriedReread(ref, carried.splitAt, carried.splitWhy));
		}
		if (hasBeenRead(port)) {
			if (port.getInterface() == InterfaceType.BARE) {
				// TRAPS T282 (decision 11-19, "warning only"): the second read is one clock after the
				// first and may see another value. Deliberate in places (PhyMIIMI's MDIO turnaround,
				// a RAM's q after its latency), a surprise in others; IrPassChain warns.
				BARE_REREADS.computeIfAbsent(actor, a -> Collections.synchronizedSet(new LinkedHashSet<>()))
						.add(ref);
			}
			startImplicitCycle(ref, "a second read of `" + port.getName() + "`");
		} else if (!usePeek && port.isSynchronous() && !getAction().getOutputPattern().isEmpty()) {
			READS_AFTER_WRITE.computeIfAbsent(actor, a -> Collections.synchronizedSet(new LinkedHashSet<>()))
					.add(new ReadAfterWrite(port, ref, new ArrayList<>(getAction().getOutputPattern().getPorts())));
		}

		addToInputPattern(port, usePeek);
	}

	/**
	 * Records a read (or, in a condition, a peek) of {@code port} in the current action. ScheduleFsm
	 * records it on the transitions still OPEN at this point instead (TRAPS T217).
	 */
	protected void addToInputPattern(Port port, boolean peek) {
		if (peek) {
			getAction().getPeekPattern().add(port);
		} else {
			getAction().getInputPattern().add(port);
		}
	}

	/**
	 * Before testing if the port is ready, if it has already been written starts a new cycle.
	 *
	 * @param ref
	 *            reference to an output port
	 */
	public void ready(VarRef ref) {
		Port port = patternPort(ref);
		if (port == null) {
			// Port could not be resolved (e.g., built-in entity port like line1.q)
			return;
		}
		if (hasBeenWritten(port)) {
			startImplicitCycle(ref, "`" + port.getName() + ".ready` after a write to `" + port.getName() + "`");
		}
	}

	public void removeListener(ICycleListener listener) {
		listeners.remove(listener);
	}

	public void setNode(Node node) {
		this.node = node;
	}

	/**
	 * Starts a new cycle. Does nothing if cycles are disabled (for combinational actors).
	 * Subclasses should override doStartNewCycle() to provide custom behavior.
	 */
	public void startNewCycle() {
		// For combinational actors, never start new cycles - all logic is in one instant
		if (disableCycles) {
			return;
		}

		doStartNewCycle();
	}

	/**
	 * Internal method that actually starts a new cycle. Called by startNewCycle()
	 * after checking the disableCycles flag. Subclasses can override this.
	 */
	protected void doStartNewCycle() {
		// if the node had any child branches, clear them up
		node.clearChildren();

		node.setContent(DpnFactory.eINSTANCE.createActionEmpty());
		newCycleStarted();
	}

	@Override
	public String toString() {
		return getAction().toString();
	}

	/**
	 * Visits a branch of an {@code if} that is NOT developed ({@code CgUtil.isIfSimple}): as
	 * {@link #visitBranch}, except that a read of a push input whose own {@code available()} is a
	 * conjunct of the branch condition is not registered (T45 option C). Which reads that exempts
	 * is decided by {@link IfSimpleSwitch#guardedPorts}, the rule that judged the {@code if}
	 * simple -- the two must agree, or a read would leave the guard of an {@code if} that is
	 * developed after all.
	 */
	public void visitSimpleBranch(Switch<Void> voidSwitch, Branch branch) {
		visitCondition(voidSwitch, branch.getCondition());
		List<Port> ports = new ArrayList<>();
		for (VarRef ref : IfSimpleSwitch.guardedPorts(branch)) {
			Port port = patternPort(ref);
			if (port != null) {
				ports.add(port);
			}
		}
		guardedReads.push(ports);
		try {
			visit(voidSwitch, branch.getBody());
		} finally {
			guardedReads.pop();
		}
		promotePeeks(getAction());
	}

	private boolean isGuardedRead(Port port) {
		for (List<Port> ports : guardedReads) {
			if (ports.contains(port)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Visits the given branch (condition and body) with the given void switch, and then promote
	 * peeks.
	 * 
	 * @param voidSwitch
	 *            an EMF Void Switch
	 * @param branch
	 *            a Branch
	 */
	public void visitBranch(Switch<Void> voidSwitch, Branch branch) {
		visitCondition(voidSwitch, branch.getCondition());
		visit(voidSwitch, branch.getBody());
		promotePeeks(getAction());
	}

	/**
	 * Visits the given condition with the given void switch.
	 * 
	 * @param voidSwitch
	 *            an EMF Void Switch
	 * @param condition
	 *            a CgExpression (may be <code>null</code>)
	 */
	public void visitCondition(Switch<Void> voidSwitch, CgExpression condition) {
		if (condition != null) {
			// condition may be absent (for else statements)
			usePeek = true;
			visit(voidSwitch, condition);
			usePeek = false;
		}
	}

	/**
	 * Visits a write to the given port.
	 *
	 * @param voidSwitch
	 *            an EMF Void Switch
	 * @param stmt
	 *            a write statement
	 */
	public void write(Switch<Void> voidSwitch, StatementWrite stmt) {
		// first check for existing writes: a second write to the same port starts its new cycle
		// BEFORE the value is visited. Visiting the value first registered a read inside it
		// (`packet.write(x); packet.write(body.read());`) in the PREVIOUS cycle's input pattern,
		// while the value itself was used one cycle later: the token was taken a cycle early and
		// the next one was used instead, on every backend (TRAPS T100).
		Port port = patternPort(stmt.getPort());
		if (port != null && hasBeenWritten(port)) {
			if (!disableCycles) {
				WRITE_SPLITS.computeIfAbsent(actor, a -> Collections.synchronizedSet(new LinkedHashSet<>()))
						.add(new WriteSplit(port, stmt));
			}
			startImplicitCycle(stmt, "a second write to `" + port.getName() + "`");
		}

		// only then visit the value -- and the `last` argument of `write(v, last)`, which can read
		// ports too (TRAPS T151) -- (always visit, even if port is null)
		visit(voidSwitch, stmt.getValue(), stmt.getLast());

		if (port == null) {
			// Port could not be resolved (e.g., built-in entity port like line1.d)
			// Skip pattern registration - the port will be handled during code generation
			return;
		}

		// and records the fact that we are doing a write
		addToOutputPattern(port);
	}

	/**
	 * Records a write of {@code port} in the current action's output pattern. ScheduleFsm records
	 * it on EVERY open transition (TRAPS T135).
	 */
	protected void addToOutputPattern(Port port) {
		getAction().getOutputPattern().add(port);
	}

}
