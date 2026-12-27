/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.WARN_ARRAY_IN_FLIP_FLOPS;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Block;
import com.neosyn.cg.cg.Branch;
import com.neosyn.cg.cg.CgExpression;
import com.neosyn.cg.cg.ExpressionVariable;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Obj;
import com.neosyn.cg.cg.Statement;
import com.neosyn.cg.cg.StatementAssign;
import com.neosyn.cg.cg.StatementFence;
import com.neosyn.cg.cg.StatementIdle;
import com.neosyn.cg.cg.StatementIf;
import com.neosyn.cg.cg.StatementLabeled;
import com.neosyn.cg.cg.StatementLoop;
import com.neosyn.cg.cg.StatementVariable;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.core.util.SimTargetSelector;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.TypeInt;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * Design-quality hint (WARN_ARRAY_IN_FLIP_FLOPS): a state array that a constant-bound
 * {@code for} loop writes in ONE cycle, and that is also read at a runtime index, is built from
 * flip-flops and a wide multiplexer instead of a RAM.
 *
 * <p>Why the compiler knows the reason exactly: such a loop is unrolled into one cycle
 * ({@link CgUtil#isLoopSimple}, FunctionTransformer.tryUnrollConstantLoop), so the array gets one
 * write per iteration in the same cycle. ArrayWritePort gives an array a single registered write
 * port -- the shape a RAM needs -- only when no path writes it twice, and refuses it here
 * ("twoStoresOnAPath"). Measured with Yosys {@code synth_xilinx} on a 256 x 8 array with a clearing
 * loop: 2048 FDRE + about 5500 LUT + 1500 MUXF, against 12 RAM64M + about 90 LUT for the same task
 * with the loop made one element per cycle (a {@code fence} in the body).
 *
 * <p>Deliberately silent (a hint must not cry wolf):
 * <ul>
 * <li>an array under {@value #MIN_BITS} bits: flip-flops are the right choice for a small table;</li>
 * <li>an array no code reads at a runtime index: a shift register or a parallel-loaded set of
 * words (SHA-256's message window and chaining value) <em>is</em> flip-flops by design;</li>
 * <li>a task that is part of a test (see {@link #isTestCode}); a design sharing a file with its
 * test is still checked;</li>
 * <li>a loop whose trip count is not a compile-time constant, or whose body has a fence, idle or
 * other cycle-ending statement: those run one iteration per cycle and keep the RAM shape.</li>
 * </ul>
 * The VHDL and Verilog back ends share the pass, so the message holds for both.
 */
public class ArrayStorageChecker extends Checker {

	/** Smallest array, in bits (depth x element width), that the hint speaks about. */
	public static final int MIN_BITS = 1024;

	/** A store in a loop is an unrolled write only when the loop runs at least this many times in a cycle. */
	private static final int MIN_REPEATED_STORES = 2;

	/** Writes in one cycle that already rule out a RAM. */
	private static final int MIN_WRITES_PER_CYCLE = 2;

	/** Distinct runtime read indexes in one cycle that rule out a RAM (a block RAM has two ports). */
	private static final int MIN_READS_PER_CYCLE = 3;

	private final IInstantiator instantiator;

	private final Entity entity;

	private final LoopTripCounter trips;

	/** Creates a checker that reports to {@code acceptor} and evaluates types and constants in {@code entity}. */
	public ArrayStorageChecker(ValidationMessageAcceptor acceptor, IInstantiator instantiator, Entity entity) {
		super(acceptor);
		this.instantiator = instantiator;
		this.entity = entity;
		this.trips = new LoopTripCounter(instantiator, entity);
	}

	/** Checks every state array of the given entity; anything but a task is left alone. */
	public void check(Object cxEntity) {
		if (!(cxEntity instanceof Task)) {
			return;
		}
		Task task = (Task) cxEntity;
		if (isTestCode(task)) {
			return; // simulation-only: a testbench memory model is never synthesized
		}
		for (Variable array : EcoreUtil2.eAllOfType(task, Variable.class)) {
			if (!CgUtil.isGlobal(array) || CgUtil.isFunction(array) || CgUtil.isConstant(array)) {
				continue;
			}
			Type type = computeTypeOrNull(array);
			if (type != null) {
				checkArray(task, array, type);
			}
		}
	}

	/** The array's type, or null when the instantiator cannot compute it (the hint then stays silent). */
	private Type computeTypeOrNull(Variable array) {
		try {
			return instantiator.computeType(entity, array);
		} catch (RuntimeException e) {
			return null;
		}
	}

	/**
	 * A task that is part of a test never reaches synthesis (the Intel-8088 bus models keep a 64 K
	 * memory in flip-flops by design), so the hint stays out of it. Decided per task, not per file: a
	 * design and its test may share a file and the design is still checked. A task is part of a test
	 * when its entity is test code by the product's conventions (SimTargetSelector.isTest: a
	 * {@code test} property, a Test name, a test package), it carries a {@code test:} property, it is
	 * a monitor (name), it is an anonymous task inside a test network, or every instance of it in its
	 * file sits in a test network.
	 */
	private boolean isTestCode(Task task) {
		if (isTestByItself(task)) {
			return true;
		}

		// An anonymous task is part of a test when its network is.
		if (task.eContainer() instanceof Inst) {
			Network net = EcoreUtil2.getContainerOfType(task, Network.class);
			return net != null && isTestNetwork(net);
		}

		Module module = EcoreUtil2.getContainerOfType(task, Module.class);
		return module != null && isOnlyInstantiatedInTests(task, module);
	}

	/** True for test code by the product's conventions, a {@code test:} property, or a monitor name. */
	private boolean isTestByItself(Task task) {
		boolean testEntity = entity != null && SimTargetSelector.isTest(entity);
		boolean isMonitor = task.getName() != null && task.getName().toLowerCase(Locale.ROOT).contains("monitor");
		return testEntity || hasTestProperty(task.getProperties()) || isMonitor;
	}

	/** True when the task is instantiated in its file, and every instance sits in a test network. */
	private static boolean isOnlyInstantiatedInTests(Task task, Module module) {
		boolean instantiated = false;
		for (Inst inst : EcoreUtil2.eAllOfType(module, Inst.class)) {
			if (inst.getEntity() != task) {
				continue;
			}
			Network net = EcoreUtil2.getContainerOfType(inst, Network.class);
			if (net == null || !isTestNetwork(net)) {
				return false;
			}
			instantiated = true;
		}
		return instantiated;
	}

	private static boolean isTestNetwork(Network network) {
		String name = network.getName();
		boolean testName = name != null && (name.endsWith("_test") || name.contains("Test"));
		return hasTestProperty(network.getProperties()) || testName;
	}

	private static boolean hasTestProperty(Obj props) {
		return props != null && props.getMembers().stream().anyMatch(pair -> "test".equals(pair.getKey()));
	}

	private void checkArray(Task task, Variable array, Type type) {
		// Only a one-dimensional array of ints or bools, big enough to matter, is a RAM candidate.
		if (!(type instanceof TypeArray) || ((TypeArray) type).getDimensions().size() != 1) {
			return;
		}
		TypeArray arrayType = (TypeArray) type;
		int width = widthOf(arrayType.getElementType());
		long depth = arrayType.getDimensions().get(0);
		if (width <= 0 || depth * width < MIN_BITS) {
			return;
		}

		ArrayUse use = scanUses(task, array);

		// No unrolled write: the other way to miss a RAM is a cycle that needs too many ports.
		if (use.runtimeRead && use.store == null) {
			checkPorts(task, array, depth, width);
			return;
		}
		if (use.store == null || !use.runtimeRead) {
			return;
		}

		warning("'" + array.getName() + "' (" + depth + " x " + width + " bits) is written " + use.writes
				+ " times in one cycle by this loop and read with a runtime index, so it becomes "
				+ (depth * width) + " flip-flops and a " + depth + "-way multiplexer, not a RAM. "
				+ "Write one element per cycle (put a fence in the loop) to let it map to a RAM; "
				+ "an array already starts at zero, so a loop that only clears it can be deleted.",
				use.store.getTarget(), null, ValidationMessageAcceptor.INSIGNIFICANT_INDEX,
				WARN_ARRAY_IN_FLIP_FLOPS);
	}

	/** What a task does to one array: its first unrolled store, and whether any read has a runtime index. */
	private static final class ArrayUse {
		StatementAssign store;
		long writes;
		boolean runtimeRead;
	}

	private ArrayUse scanUses(Task task, Variable array) {
		ArrayUse use = new ArrayUse();
		for (ExpressionVariable ref : EcoreUtil2.eAllOfType(task, ExpressionVariable.class)) {
			boolean indexedUse = ref.getSource() != null && ref.getSource().getVariable() == array
					&& !ref.getIndexes().isEmpty();
			if (!indexedUse) {
				continue;
			}

			List<Variable> loopVars = new ArrayList<>();
			long loopTrips = trips.enclosingTrips(ref, loopVars);
			if (loopTrips < 0) {
				continue; // a loop we cannot count: stay silent
			}

			EObject container = ref.eContainer();
			boolean isStore = container instanceof StatementAssign && ((StatementAssign) container).getTarget() == ref;
			if (isStore) {
				// A store only counts when its loop runs at least twice in the cycle.
				if (loopTrips >= MIN_REPEATED_STORES && use.store == null) {
					use.store = (StatementAssign) container;
					use.writes = loopTrips;
				}
			} else if (!use.runtimeRead) {
				use.runtimeRead = !isStatic(ref.getIndexes().get(0), loopVars, new HashSet<>());
			}
		}
		return use;
	}

	/** Accesses to one array that one cycle needs: writes at runtime indexes, and distinct runtime read indexes. */
	private static final class Cycle {
		int writes;
		Set<String> reads = new LinkedHashSet<>();
		StatementAssign lastWrite;

		Cycle copy() {
			Cycle c = new Cycle();
			c.writes = writes;
			c.reads.addAll(reads);
			c.lastWrite = lastWrite;
			return c;
		}

		boolean worseThan(Cycle o) {
			return writes > o.writes || (writes == o.writes && reads.size() > o.reads.size());
		}
	}

	/** The worst cycle found by {@link #walk}. */
	private static final class Worst {
		Cycle cycle = new Cycle();

		void note(Cycle c) {
			if (c.worseThan(cycle)) {
				cycle = c.copy();
			}
		}
	}

	/**
	 * The second shape that cannot be a RAM: no unrolled loop, but one cycle needs more ports than a
	 * RAM has (Fft64: two writes and two combinational reads of one array per cycle). A block RAM has
	 * at most two ports, one write each, and a registered read; a distributed RAM has one write port.
	 * A cycle is the straight-line statements of a block between {@code fence}/{@code idle}; the
	 * writes of the branches of an {@code if} exclude each other (the most of one branch counts), and
	 * a loop body is its own cycle (one iteration per cycle). Only accesses at runtime indexes count.
	 */
	private void checkPorts(Task task, Variable array, long depth, int width) {
		Worst worst = new Worst();
		for (Block block : EcoreUtil2.eAllOfType(task, Block.class)) {
			if (isBodyRoot(block)) {
				walk(block.getStmts(), new Cycle(), array, worst);
			}
		}
		Cycle c = worst.cycle;
		boolean tooManyAccesses = c.writes >= MIN_WRITES_PER_CYCLE || c.reads.size() >= MIN_READS_PER_CYCLE;
		if (c.lastWrite == null || c.lastWrite.getTarget() == null || !tooManyAccesses) {
			return;
		}

		warning("'" + array.getName() + "' (" + depth + " x " + width + " bits) has " + describeAccesses(c)
				+ " in one cycle, so it cannot be a RAM (a block RAM has at most 2 ports, one write each, and"
				+ " a registered read) and becomes " + (depth * width) + " flip-flops and a " + depth
				+ "-way multiplexer. Use one write and one registered read per cycle (spread the accesses"
				+ " over cycles with a fence), or a std.mem RAM.",
				c.lastWrite.getTarget(), null, ValidationMessageAcceptor.INSIGNIFICANT_INDEX,
				WARN_ARRAY_IN_FLIP_FLOPS);
	}

	/** "2 writes and 3 reads at different indexes", or only the part that applies. */
	private static String describeAccesses(Cycle c) {
		StringBuilder why = new StringBuilder();
		if (c.writes >= MIN_WRITES_PER_CYCLE) {
			why.append(c.writes).append(" writes");
			if (c.reads.size() >= 2) {
				why.append(" and ").append(c.reads.size()).append(" reads at different indexes");
			}
		} else {
			why.append(c.reads.size()).append(" reads at different indexes");
		}
		return why.toString();
	}

	/** An outermost block: a function body, i.e. one whose parent is not a statement. */
	private static boolean isBodyRoot(Block block) {
		return !(block.eContainer() instanceof Statement) && !(block.eContainer() instanceof Branch)
				&& !(block.eContainer() instanceof Block);
	}

	/** Walks one statement list in order; returns the cycle state after it. */
	private Cycle walk(List<Statement> stmts, Cycle in, Variable array, Worst worst) {
		Cycle cur = in;
		for (Statement raw : stmts) {
			Statement stmt = raw;
			while (stmt instanceof StatementLabeled) {
				stmt = ((StatementLabeled) stmt).getStmt();
			}

			if (stmt instanceof StatementFence || stmt instanceof StatementIdle) {
				// A cycle boundary: what came before is one finished cycle.
				worst.note(cur);
				cur = new Cycle();
			} else if (stmt instanceof StatementIf) {
				cur = walkIf((StatementIf) stmt, cur, array, worst);
			} else if (stmt instanceof StatementLoop) {
				// A loop body is its own cycle: one iteration per cycle.
				StatementLoop loop = (StatementLoop) stmt;
				worst.note(cur);
				if (loop.getBody() != null) {
					walk(loop.getBody().getStmts(), new Cycle(), array, worst);
				}
				cur = new Cycle();
			} else if (stmt instanceof StatementAssign) {
				countAssign((StatementAssign) stmt, array, cur);
			} else if (stmt instanceof StatementVariable) {
				for (Variable v : ((StatementVariable) stmt).getVariables()) {
					collectReads(v.getValue(), array, cur);
				}
			} else if (stmt instanceof StatementWrite) {
				collectReads(((StatementWrite) stmt).getValue(), array, cur);
			}
		}
		worst.note(cur);
		return cur;
	}

	/** The branches of an {@code if} exclude each other: the cycle continues with the worst one. */
	private Cycle walkIf(StatementIf stmt, Cycle cur, Variable array, Worst worst) {
		Cycle best = cur.copy();
		for (Branch branch : stmt.getBranches()) {
			collectReads(branch.getCondition(), array, cur);
			if (branch.getBody() != null) {
				Cycle after = walk(branch.getBody().getStmts(), cur.copy(), array, worst);
				if (after.worseThan(best)) {
					best = after;
				}
			}
		}
		return best;
	}

	/** Counts a store at a runtime index, and the runtime reads on both sides of the assignment. */
	private void countAssign(StatementAssign assign, Variable array, Cycle cur) {
		ExpressionVariable target = assign.getTarget();
		boolean store = target != null && target.getSource() != null
				&& target.getSource().getVariable() == array && !target.getIndexes().isEmpty();
		if (store) {
			if (!isStatic(target.getIndexes().get(0), new ArrayList<>(), new HashSet<>())) {
				cur.writes++;
				cur.lastWrite = assign;
			}
			for (CgExpression idx : target.getIndexes()) {
				collectReads(idx, array, cur);
			}
		}
		collectReads(assign.getValue(), array, cur);
	}

	/** Adds the distinct runtime read indexes of {@code array} inside {@code expr} to the cycle. */
	private void collectReads(EObject expr, Variable array, Cycle cycle) {
		if (expr == null) {
			return;
		}
		List<ExpressionVariable> refs = new ArrayList<>(EcoreUtil2.eAllOfType(expr, ExpressionVariable.class));
		if (expr instanceof ExpressionVariable) {
			refs.add((ExpressionVariable) expr);
		}
		for (ExpressionVariable ref : refs) {
			if (ref.getSource() == null || ref.getSource().getVariable() != array || ref.getIndexes().isEmpty()) {
				continue;
			}
			CgExpression index = ref.getIndexes().get(0);
			if (isStatic(index, new ArrayList<>(), new HashSet<>())) {
				continue;
			}
			ICompositeNode node = NodeModelUtils.getNode(index);
			cycle.reads.add(node != null ? node.getText().trim() : String.valueOf(System.identityHashCode(index)));
		}
	}

	private static int widthOf(Type element) {
		if (element instanceof TypeInt) {
			return ((TypeInt) element).getSize();
		}
		if (element instanceof TypeBool) {
			return 1;
		}
		return -1;
	}

	/** Trips of one loop that the unroller flattens into one cycle; see {@link LoopTripCounter#unrolledTrips}. */
	long unrolledTrips(StatementLoop loop) {
		return trips.unrolledTrips(loop);
	}

	/** Iterations of a constant-bound {@code for} loop; see {@link LoopTripCounter#constantTrips}. */
	long constantTrips(StatementLoop loop) {
		return trips.constantTrips(loop);
	}

	/**
	 * True when {@code index} has one fixed value in every unrolled iteration: it is made of
	 * constants and loop variables of the unrolled loops around the access, or of locals set from
	 * such an expression and never assigned again. Anything else -- a port, a state variable, a
	 * function parameter, a call -- is a runtime value.
	 */
	private boolean isStatic(CgExpression index, List<Variable> loopVars, Set<Variable> seen) {
		List<ExpressionVariable> refs = new ArrayList<>(EcoreUtil2.eAllOfType(index, ExpressionVariable.class));
		if (index instanceof ExpressionVariable) {
			refs.add((ExpressionVariable) index);
		}
		for (ExpressionVariable ref : refs) {
			Variable v = ref.getSource() == null ? null : ref.getSource().getVariable();
			if (v == null) {
				return false;
			}
			boolean plain = ref.getIndexes().isEmpty() && ref.getParameters().isEmpty()
					&& ref.getMembers().isEmpty();
			if (plain && loopVars.contains(v)) {
				continue;
			}
			if (instantiator.evaluate(entity, ref) != null) {
				continue; // a constant
			}
			if (!plain || !CgUtil.isLocal(v) || v.getValue() == null || !seen.add(v)
					|| isAssignedAgain(v) || !isStatic(v.getValue(), loopVars, seen)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isAssignedAgain(Variable local) {
		EObject scope = local;
		while (scope != null && !(scope.eContainer() instanceof VarDecl)) {
			scope = scope.eContainer();
		}
		if (scope == null) {
			return true;
		}
		for (StatementAssign assign : EcoreUtil2.eAllOfType(scope, StatementAssign.class)) {
			if (assign.getTarget() != null && assign.getTarget().getSource() != null
					&& assign.getTarget().getSource().getVariable() == local) {
				return true;
			}
		}
		return false;
	}
}
