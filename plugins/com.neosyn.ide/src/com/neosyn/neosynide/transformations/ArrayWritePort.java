/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.neosynide.transformations;

import static com.neosyn.core.IProperties.PROP_CLOCKS;
import static com.neosyn.models.util.SwitchUtil.DONE;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.neosyn.core.transformations.Transformation;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.State;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.BlockIf;
import com.neosyn.models.ir.Def;
import com.neosyn.models.ir.Expression;
import com.neosyn.models.ir.InstAssign;
import com.neosyn.models.ir.InstLoad;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.OpBinary;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.Use;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.util.IrUtil;
import com.neosyn.models.ir.util.TypeUtil;
import com.neosyn.models.util.EcoreHelper;
import com.neosyn.models.util.Void;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * Gives a task array ONE registered write port, so synthesis can map it to RAM.
 *
 * <p>Measured on the Bus AXI-Lite slave (Yosys synth_xilinx): an array written inside an action
 * never became a RAM, for two reasons that BOTH had to go -- every action that reads and writes it
 * copied the whole array in and out (StoreOnceTransformation's local copy), and the write sat in
 * the task's asynchronous-reset process, where a RAM write port cannot be. With one write per
 * cycle in a clock-only process the slave went from 255 LUT / 328 FF to 121 / 108 plus 6 LUTRAM.
 *
 * <p>For a qualifying array {@code a}, three state variables are added and every access rewritten:
 * <pre>
 *   a[i] = v;      becomes   a_we = true; a_waddr = i; a_wdata = v;
 *   t = a[j];      becomes   t = a[j]; if (a_we &amp;&amp; a_waddr == j) t = a_wdata;
 * </pre>
 * The Verilog printer then writes {@code a[a_waddr] <= a_wdata} from its own
 * {@code always @(posedge clock)} block when {@code a_we}, and defaults {@code a_we} to 0 every
 * cycle. The write lands one clock later than before; the bypass on every read returns the value
 * just written until then, so what every read returns is unchanged cycle for cycle. The port
 * registers are read directly (not loaded), so the store-once pass leaves their stores as plain
 * non-blocking assignments and a write that is not taken leaves {@code a_we} at its default.
 *
 * <p>An array qualifies only when that rewrite is exact (see {@link ArrayWriteQualifier}). Anything
 * else is left to the existing code, which is correct, only large. A read AFTER the write in the
 * same action must see the new value (what the local copy used to give): that action keeps the
 * write in three locals and the read gets a second bypass,
 * {@code if (a_fwd && a_fwd_addr == j) t = a_fwd_data;}, after the first.
 *
 * <p>The bypass is needed only where a write can be pending (see {@link ArrayWritePending}): a
 * read keeps it only when its action leaves a state that a writing action can enter. Otherwise
 * synthesis would time a bypass no cycle can take (SHA-256's round loop read W through one, 95 MHz).
 * When that cannot be told the bypass stays.
 *
 * <p>Both HDL back ends use it; the bytecode simulator is untouched. The arrays are recorded in
 * the actor's {@link #PROP_RAM_PORTS} property for the printers. VHDL used to RESET arrays; a
 * ported one is not reset (a RAM cannot be) and gets the time-zero value 0 instead, as Verilog's
 * zero-fill does.
 */
public class ArrayWritePort extends Transformation {

	/** Actor property: one {@code {array, we, waddr, wdata}} object per ported array. */
	public static final String PROP_RAM_PORTS = "ramPorts";

	private static final IrFactory ir = IrFactory.eINSTANCE;

	private final ArrayWriteQualifier qualifier;

	/** The locals that carry this cycle's write to the reads that follow it in the same action. */
	private record Forward(Var flag, Var addr, Var data) {
	}

	/** The reads that follow a write in the same action, and the locals that forward it to them. */
	private static final class LateReads {
		final Map<InstStore, Forward> storeForwards = new IdentityHashMap<>();
		final Map<InstLoad, Forward> loadForwards = new IdentityHashMap<>();
	}

	/** Creates the transformation for Verilog: every qualifying array gets a port. */
	public ArrayWritePort() {
		this(false);
	}

	/**
	 * Creates the transformation.
	 *
	 * @param skipConstantIndexReads VHDL only: leave alone an array with a read whose index is fixed
	 *        at elaboration. GHDL's synthesis keeps no memory with a constant-address read, so the
	 *        port only added registers (AES TopAes 1791 -> 1883 LUT); with that read made variable
	 *        GHDL built a RAM (1706). Yosys reading the Verilog maps the same array to RAM either way.
	 */
	public ArrayWritePort(boolean skipConstantIndexReads) {
		super(null);
		this.qualifier = new ArrayWriteQualifier(skipConstantIndexReads);
	}

	@Override
	public Void caseActor(Actor actor) {
		JsonArray clocks = actor.getProperties().getAsJsonArray(PROP_CLOCKS);
		if (clocks == null || clocks.size() == 0) {
			// A combinational task has no clocked process to take a write port.
			return DONE;
		}

		List<Procedure> bodies = new ArrayList<>();
		List<Procedure> procedures = new ArrayList<>();
		for (Action action : actor.getActions()) {
			bodies.add(action.getBody());
			procedures.addAll(Arrays.asList(action.getBody(), action.getCombinational(), action.getScheduler()));
		}
		procedures.addAll(actor.getProcedures());

		JsonArray ports = new JsonArray();
		for (Var array : new ArrayList<>(actor.getVariables())) {
			if (qualifier.qualifies(array, bodies, procedures)) {
				ports.add(port(actor, array));
			}
		}
		if (ports.size() > 0) {
			actor.getProperties().add(PROP_RAM_PORTS, ports);
		}
		return DONE;
	}

	/** Rewrites every access of {@code array} to use a new write port and returns its description. */
	private JsonObject port(Actor actor, Var array) {
		TypeArray type = (TypeArray) array.getType();
		int depth = type.getDimensions().get(0);
		int line = array.getLineNumber();
		Var we = ir.createVar(line, ir.createTypeBool(), freshName(actor, array.getName() + "_we"), true);
		Var waddr = ir.createVar(line, ir.createTypeInt(TypeUtil.getSize(Math.max(depth - 1, 1)), false),
				freshName(actor, array.getName() + "_waddr"), true);
		Var wdata = ir.createVar(line, IrUtil.copy(type.getElementType()),
				freshName(actor, array.getName() + "_wdata"), true);
		int at = actor.getVariables().indexOf(array) + 1;
		actor.getVariables().addAll(at, Arrays.asList(we, waddr, wdata));

		// The states a write can be pending in, computed while the stores are still there.
		Set<State> pending = ArrayWritePending.statesAfterWrite(actor, array);

		inlineSchedulerCopies(array);
		LateReads late = planLateReads(actor, array, waddr);
		replaceStores(array, we, waddr, wdata, late);
		addBypasses(actor, array, new Var[] { we, waddr, wdata }, pending, late);

		JsonObject port = new JsonObject();
		port.addProperty("array", array.getName());
		port.addProperty("we", we.getName());
		port.addProperty("waddr", waddr.getName());
		port.addProperty("wdata", wdata.getName());
		return port;
	}

	/** A scheduler's whole-array copy: its indexed reads become reads of the array, then it goes. */
	private static void inlineSchedulerCopies(Var array) {
		for (Use use : new ArrayList<>(array.getUses())) {
			if (!ArrayWriteQualifier.detached(use) && ((InstLoad) use.eContainer()).getIndexes().isEmpty()) {
				InstLoad copy = (InstLoad) use.eContainer();
				Var local = copy.getTarget().getVariable();
				for (Use read : new ArrayList<>(local.getUses())) {
					read.setVariable(array);
				}
				IrUtil.delete(copy);
				EcoreUtil.remove(local);
			}
		}
	}

	/**
	 * A read that FOLLOWS the write in the same action must see the value just written, which the
	 * port registers only hold from the next cycle. Such an action keeps this cycle's write in three
	 * locals (flag cleared at the action's start, so a write not taken forwards nothing), and each
	 * such read gets a second bypass after the first: this cycle's write wins over last cycle's.
	 * Actions without such a read are rewritten exactly as without this.
	 */
	private static LateReads planLateReads(Actor actor, Var array, Var waddr) {
		TypeArray type = (TypeArray) array.getType();
		LateReads late = new LateReads();

		// ONE set of locals per action body: its stores are on exclusive paths, so at most one sets
		// them a cycle, and a read that can follow either store sees whichever ran.
		Map<Procedure, Forward> bodyLocals = new IdentityHashMap<>();
		for (Def def : new ArrayList<>(array.getDefs())) {
			if (ArrayWriteQualifier.detached(def)) {
				continue;
			}
			InstStore store = (InstStore) def.eContainer();
			Procedure body = EcoreHelper.getContainerOfType(store, Procedure.class);
			List<InstLoad> loads = ArrayWriteQualifier.loadsAfterTheStore(store, body);
			if (loads.isEmpty()) {
				continue;
			}

			Forward forward = bodyLocals.get(body);
			if (forward == null) {
				forward = newForwardLocals(actor, array, body, waddr, type);
				bodyLocals.put(body, forward);
			}
			late.storeForwards.put(store, forward);
			for (InstLoad load : loads) {
				late.loadForwards.put(load, forward);
			}
		}
		return late;
	}

	/** Creates the three forwarding locals of a body; the flag is cleared at the body's start. */
	private static Forward newForwardLocals(Actor actor, Var array, Procedure body, Var waddr, TypeArray type) {
		String base = array.getName();
		Var flag = ir.newTempLocalVariable(body, ir.createTypeBool(), freshName(actor, base + "_fwd"));
		Var addr = ir.newTempLocalVariable(body, IrUtil.copy(waddr.getType()), freshName(actor, base + "_fwd_addr"));
		Var data = ir.newTempLocalVariable(body, IrUtil.copy(type.getElementType()),
				freshName(actor, base + "_fwd_data"));

		BlockBasic first = ir.createBlockBasic();
		first.add(ir.createInstAssign(flag, ir.createExprBool(false)));
		body.getBlocks().add(0, first);
		return new Forward(flag, addr, data);
	}

	/** Each indexed store becomes a write of the three port registers (through the forwarding locals if any). */
	private static void replaceStores(Var array, Var we, Var waddr, Var wdata, LateReads late) {
		for (Def def : new ArrayList<>(array.getDefs())) {
			if (ArrayWriteQualifier.detached(def)) {
				continue;
			}
			InstStore store = (InstStore) def.eContainer();
			BlockBasic block = (BlockBasic) store.eContainer();
			int line = store.getLineNumber();
			Forward forward = late.storeForwards.get(store);
			if (forward == null) {
				block.getInstructions().addAll(block.indexOf(store), Arrays.<Instruction>asList(
						ir.createInstStore(line, we, ir.createExprBool(true)),
						ir.createInstStore(line, waddr, IrUtil.copy(store.getIndexes().get(0))),
						ir.createInstStore(line, wdata, IrUtil.copy(store.getValue()))));
			} else {
				InstAssign addr = ir.createInstAssign(forward.addr(), IrUtil.copy(store.getIndexes().get(0)));
				InstAssign data = ir.createInstAssign(forward.data(), IrUtil.copy(store.getValue()));
				InstAssign flag = ir.createInstAssign(forward.flag(), ir.createExprBool(true));
				addr.setLineNumber(line);
				data.setLineNumber(line);
				flag.setLineNumber(line);
				block.getInstructions().addAll(block.indexOf(store), Arrays.<Instruction>asList(addr, data, flag,
						ir.createInstStore(line, we, ir.createExprBool(true)),
						ir.createInstStore(line, waddr, ir.createExprVar(forward.addr())),
						ir.createInstStore(line, wdata, ir.createExprVar(forward.data()))));
			}
			IrUtil.delete(store);
		}
	}

	/**
	 * Every read gets the bypass as an `if` after the load, the shape the front end gives a source
	 * ternary. (An ExprTernary is new to the Verilog passes: none descends into one, so a cast in
	 * the copied index reached the printer unextracted and generation failed.)
	 *
	 * @param registers the port registers: write enable, write address, write data
	 */
	private static void addBypasses(Actor actor, Var array, Var[] registers, Set<State> pending, LateReads late) {
		for (Use use : new ArrayList<>(array.getUses())) {
			if (ArrayWriteQualifier.detached(use)) {
				continue;
			}
			InstLoad load = (InstLoad) use.eContainer();
			BlockBasic block = (BlockBasic) load.eContainer();
			Expression index = load.getIndexes().get(0);
			Forward forward = late.loadForwards.get(load);

			if (!ArrayWritePending.writeCanBePending(actor, pending, load)) {
				// No write can be pending in the cycle this read runs, a_we is 0 there. This
				// cycle's own write (a read after the write) is still forwarded.
				if (forward != null) {
					forwardAfter(block, load, forwardCondition(forward, index), forward.data());
				}
				continue;
			}

			Expression pendingCondition = ir.createExprBinary(ir.createExprVar(registers[0]), OpBinary.LOGIC_AND,
					ir.createExprBinary(ir.createExprVar(registers[1]), OpBinary.EQ, IrUtil.copy(index)));
			BlockBasic after = forwardAfter(block, load, pendingCondition, registers[2]);
			if (forward != null) {
				// Second bypass, between the first one and the rest of the block: this cycle's write.
				List<Block> blocks = EcoreHelper.getContainingList(after);
				blocks.add(blocks.indexOf(after), bypassIf(load, forwardCondition(forward, index), forward.data()));
			}
		}
	}

	/** {@code flag && addr == index}: this cycle's write is to the address being read. */
	private static Expression forwardCondition(Forward forward, Expression index) {
		return ir.createExprBinary(ir.createExprVar(forward.flag()), OpBinary.LOGIC_AND,
				ir.createExprBinary(ir.createExprVar(forward.addr()), OpBinary.EQ, IrUtil.copy(index)));
	}

	/**
	 * Splits {@code block} after {@code load} and puts {@code if (cond) target = value;} between the
	 * two halves; returns the second half.
	 */
	private static BlockBasic forwardAfter(BlockBasic block, InstLoad load, Expression cond, Var value) {
		List<Block> blocks = EcoreHelper.getContainingList(block);
		BlockBasic after = ir.createBlockBasic();
		List<Instruction> rest = block.getInstructions();
		after.getInstructions().addAll(new ArrayList<>(rest.subList(rest.indexOf(load) + 1, rest.size())));

		int pos = blocks.indexOf(block);
		blocks.add(pos + 1, bypassIf(load, cond, value));
		blocks.add(pos + 2, after);
		return after;
	}

	/** Returns the bypass for {@code load}: {@code if (cond) <load's target> = value;}. */
	private static BlockIf bypassIf(InstLoad load, Expression cond, Var value) {
		BlockIf bypass = ir.createBlockIf();
		bypass.setJoinBlock(ir.createBlockBasic());
		bypass.setLineNumber(load.getLineNumber());
		bypass.setCondition(cond);
		BlockBasic then = ir.createBlockBasic();
		InstAssign forward = ir.createInstAssign(load.getTarget().getVariable(), ir.createExprVar(value));
		forward.setLineNumber(load.getLineNumber());
		then.add(forward);
		bypass.getThenBlocks().add(then);
		return bypass;
	}

	/** One ported array and its three port registers, as the printer needs them. */
	public static final class RamPort {
		public final Var array;
		public final Var we;
		public final Var waddr;
		public final Var wdata;

		RamPort(Var array, Var we, Var waddr, Var wdata) {
			this.array = array;
			this.we = we;
			this.waddr = waddr;
			this.wdata = wdata;
		}
	}

	/**
	 * The value of an array index fixed at elaboration, or null when it is not one or uses an
	 * operator this does not fold. The VHDL printer reads a ported array at such an index through a
	 * constant-initialised address SIGNAL: given the literal (or `Nk - 1`), Vivado's VHDL front end
	 * splits the array into one register per element before memory inference, and AES LoadKey's
	 * `win` became 256 flip-flops; with the signal it maps to RAM32M.
	 */
	public static BigInteger constantValue(Expression expr) {
		return ArrayIndexConstants.evaluate(expr);
	}

	/**
	 * The index of {@code load} when it reads a PORTED array of its actor at an index fixed at
	 * elaboration and inside the array; null otherwise. See {@link #constantValue}.
	 */
	public static BigInteger portedConstantIndex(InstLoad load) {
		if (load.getIndexes().size() != 1 || !load.getSource().getVariable().getType().isArray()) {
			return null;
		}
		Actor actor = EcoreHelper.getContainerOfType(load, Actor.class);
		Var array = load.getSource().getVariable();
		if (actor == null || ports(actor).stream().noneMatch(p -> p.array == array)) {
			return null;
		}

		BigInteger value = constantValue(load.getIndexes().get(0));
		int depth = ((TypeArray) array.getType()).getDimensions().stream().reduce(1, (a, b) -> a * b);
		boolean insideArray = value != null && value.signum() >= 0 && value.compareTo(BigInteger.valueOf(depth)) < 0;
		return insideArray ? value : null;
	}

	/** The distinct constant indexes at which {@code array} is read (see {@link #portedConstantIndex}), in order. */
	public static List<BigInteger> portedConstantReads(Actor actor, Var array) {
		SortedSet<BigInteger> values = new TreeSet<>();
		for (Iterator<EObject> it = actor.eAllContents(); it.hasNext();) {
			EObject o = it.next();
			if (o instanceof InstLoad load && load.getSource().getVariable() == array) {
				BigInteger v = portedConstantIndex(load);
				if (v != null) {
					values.add(v);
				}
			}
		}
		return new ArrayList<>(values);
	}

	/** The arrays of {@code actor} this pass gave a write port; empty if none. */
	public static List<RamPort> ports(Actor actor) {
		List<RamPort> result = new ArrayList<>();
		JsonArray ports = actor.getProperties().getAsJsonArray(PROP_RAM_PORTS);
		if (ports == null) {
			return result;
		}
		for (int i = 0; i < ports.size(); i++) {
			JsonObject p = ports.get(i).getAsJsonObject();
			result.add(new RamPort(var(actor, p, "array"), var(actor, p, "we"), var(actor, p, "waddr"),
					var(actor, p, "wdata")));
		}
		return result;
	}

	private static Var var(Actor actor, JsonObject port, String key) {
		String name = port.get(key).getAsString();
		for (Var v : actor.getVariables()) {
			if (v.getName().equals(name)) {
				return v;
			}
		}
		throw new IllegalStateException("ramPorts names a variable the actor does not have: " + name);
	}

	/** A state variable name no variable, port or procedure of the actor already uses. */
	private static String freshName(Actor actor, String hint) {
		// compared without case: VHDL folds it, so `a_we` and `A_WE` would be one declaration
		Set<String> taken = new HashSet<>();
		for (Var v : actor.getVariables()) {
			taken.add(v.getName().toLowerCase(Locale.ROOT));
		}
		for (Port p : actor.getInputs()) {
			taken.add(p.getName().toLowerCase(Locale.ROOT));
		}
		for (Port p : actor.getOutputs()) {
			taken.add(p.getName().toLowerCase(Locale.ROOT));
		}
		for (Procedure p : actor.getProcedures()) {
			taken.add(p.getName().toLowerCase(Locale.ROOT));
		}
		String name = hint;
		for (int i = 1; taken.contains(name.toLowerCase(Locale.ROOT)); i++) {
			name = hint + "_" + i;
		}
		return name;
	}
}
