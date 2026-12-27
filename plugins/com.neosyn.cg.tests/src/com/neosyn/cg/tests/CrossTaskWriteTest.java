/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static com.neosyn.cg.CgConstants.NAME_LOOP;
import static com.neosyn.cg.CgConstants.NAME_SETUP;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.inject.Inject;
import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.ActorTransformer;
import com.neosyn.cg.internal.compiler.passes.CombinationalVisitor;
import com.neosyn.cg.internal.compiler.passes.FsmBeautifier;
import com.neosyn.cg.internal.scheduler.CycleScheduler;
import com.neosyn.cg.internal.scheduler.IfScheduler;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.Connection;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Direction;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.Block;
import com.neosyn.models.ir.BlockBasic;
import com.neosyn.models.ir.InstStore;
import com.neosyn.models.ir.Instruction;
import com.neosyn.models.ir.Procedure;
import com.neosyn.models.ir.Var;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Pins how a write from one inline task to another inline task's input port is wired.
 *
 * <p>The implicit connector must give the writer an OUTPUT port, connect it to the target's input, and map the
 * write to that port, so that {@code ActorTransformer} stores into the writer's own port. A wrong mapping makes
 * the bytecode simulation access a field of the wrong entity and time out, while Verilog still works.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class CrossTaskWriteTest {

	/** The OUTPUT port the implicit connector adds to the writer for its write to the processor. */
	private static final String WRITER_OUTPUT_PORT = "processor_input_val";

	private static final String READ_NETWORK_SOURCE = "package test;\n"
			+ "network ReadTest {\n"
			+ "    properties { test: true }\n"
			+ "    producer = new task {\n"
			+ "        out u8 data;\n"
			+ "        void loop() { data.write(42); }\n"
			+ "    };\n"
			+ "    consumer = new task {\n"
			+ "        void loop() {\n"
			+ "            u8 val = producer.data.read();\n"
			+ "            print(\"Got: \", val);\n"
			+ "        }\n"
			+ "    };\n"
			+ "}\n";

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private IInstantiator instantiator;

	/** A parsed and instantiated network with its IR entity. */
	private static final class Built {
		private final Network network;
		private final DPN dpn;

		private Built(Network network, DPN dpn) {
			this.network = network;
			this.dpn = dpn;
		}
	}

	/**
	 * A consumer that reads a producer's output port: the reading side gets an INPUT port from the implicit
	 * connector.
	 */
	@Test
	public void testCrossTaskRead() throws Exception {
		// Instantiate the network the way the compiler does before any code generation.
		Built built = build(READ_NETWORK_SOURCE);

		Instance consumerInst = findInstance(built.dpn, "consumer");
		assertNotNull("consumer instance should exist", consumerInst);
		Entity consumerEntity = consumerInst.getEntity();
		assertNotNull("consumer entity should exist", consumerEntity);

		// The implicit connector names the new port after the producer and its port.
		Port producerDataPort = findPort(consumerEntity.getInputs(), "producer_data");
		assertNotNull("consumer should have INPUT port 'producer_data' from ImplicitConnector",
				producerDataPort);
		assertEquals("producer_data should be INPUT", Direction.INPUT, producerDataPort.getDirection());
	}

	/**
	 * A tester that writes to {@code processor.input_val}: it gets an OUTPUT port connected to the processor's
	 * input, and an INPUT port for the read of {@code processor.output_val}.
	 */
	@Test
	public void testCrossTaskWrite() throws Exception {
		Built built = build(writerNetworkSource("WriteTest"));

		Instance testerInst = findInstance(built.dpn, "tester");
		assertNotNull("tester instance should exist", testerInst);
		Entity testerEntity = testerInst.getEntity();
		assertNotNull("tester entity should exist", testerEntity);

		// The write side gets an OUTPUT port created by the implicit connector.
		Port writePort = findPort(testerEntity.getOutputs(), "processor_input_val");
		assertNotNull("tester should have OUTPUT port 'processor_input_val' from ImplicitConnector", writePort);
		assertEquals("processor_input_val should be OUTPUT", Direction.OUTPUT, writePort.getDirection());

		// The read of the processor's output needs the matching INPUT port.
		Port readPort = findPort(testerEntity.getInputs(), "processor_output_val");
		assertNotNull("tester should have INPUT port 'processor_output_val'", readPort);
		assertEquals("processor_output_val should be INPUT", Direction.INPUT, readPort.getDirection());

		// The network must route the new port to the processor's own input.
		Instance processorInst = findInstance(built.dpn, "processor");
		assertNotNull("processor instance should exist", processorInst);
		assertTrue("Should have connection tester.processor_input_val → processor.input_val",
				hasConnection(built.dpn, processorInst, "processor_input_val", "input_val"));
	}

	/**
	 * Instantiating alone does not run the scheduler and transformer, so the actor has no actions yet: those
	 * passes must be run separately by the generator.
	 */
	@Test
	public void testCrossTaskWriteIRTransformation() throws Exception {
		Built built = build(writerNetworkSource("TransformTest"));

		Instance testerInst = findInstance(built.dpn, "tester");
		assertNotNull("tester instance should exist", testerInst);
		Entity testerEntity = testerInst.getEntity();
		assertNotNull("tester entity should exist", testerEntity);

		// CycleScheduler and ActorTransformer have not run, so there is nothing to execute yet.
		if (testerEntity instanceof Actor actor) {
			assertEquals("Before transformation, actor should have 0 actions", 0, actor.getActions().size());
		}
	}

	/**
	 * After the full transformation pipeline the tester has actions, every action procedure has a name (the
	 * bytecode needs one), the cross-task write stores into the tester's OUTPUT port, and nothing stores into the
	 * processor's INPUT port directly.
	 */
	@Test
	public void testCrossTaskWriteFullTransformation() throws Exception {
		Built built = build(writerNetworkSource("FullTransformTest"));

		// Same steps as the generator takes for a network of synchronous tasks.
		transformAllInlineTasks(built);

		Instance testerInst = findInstance(built.dpn, "tester");
		assertNotNull("tester instance should exist", testerInst);
		Actor testerActor = (Actor) testerInst.getEntity();

		assertTrue("Tester should have > 0 actions after transformation, but has "
				+ testerActor.getActions().size(),
				testerActor.getActions().size() > 0);

		assertActionProceduresNamed(testerActor);

		assertTrue("Should find InstStore targeting 'processor_input_val' OUTPUT port on tester",
				storesIntoOwnOutputPort(testerActor));

		// The reading side must have been transformed as well.
		Instance processorInst = findInstance(built.dpn, "processor");
		Actor processorActor = (Actor) processorInst.getEntity();
		assertTrue("Processor should have > 0 actions after transformation",
				processorActor.getActions().size() > 0);
	}

	/**
	 * {@code getPort()} is what {@code ActorTransformer} calls to resolve the write's port: it must return the
	 * tester's OUTPUT port {@code processor_input_val}, not the processor's INPUT port {@code input_val}.
	 */
	@Test
	public void testGetPortResolution() throws Exception {
		Built built = build(writerNetworkSource("PortResTest"));

		Instance testerInst = findInstance(built.dpn, "tester");
		assertNotNull("tester instance should exist", testerInst);
		Entity testerEntity = testerInst.getEntity();
		assertNotNull("tester entity should exist", testerEntity);

		// The write statement of the tester's inline task is the one to resolve.
		Inst testerCxInst = findCxInst(built.network, "tester");
		assertNotNull("tester Inst should exist in AST", testerCxInst);
		assertNotNull("tester should have inline task", testerCxInst.getTask());
		StatementWrite crossTaskWrite = firstWrite(testerCxInst.getTask());
		assertNotNull("Should find StatementWrite in tester task", crossTaskWrite);

		Port resolvedPort = instantiator.getPort(testerEntity, crossTaskWrite.getPort());

		// No mapping means the implicit connector did not register the write.
		assertNotNull("getPort() returned null for cross-task write VarRef", resolvedPort);

		// The processor's own input would make the bytecode read a field the writer does not have.
		boolean isProcessorInput = "input_val".equals(resolvedPort.getName())
				&& resolvedPort.getDirection() == Direction.INPUT;
		assertFalse("getPort() returned wrong port: processor's 'input_val' instead of tester's "
				+ "'processor_input_val'", isProcessorInput);
		assertEquals("Resolved port should be named 'processor_input_val'",
				"processor_input_val", resolvedPort.getName());
		assertEquals("Resolved port should be OUTPUT (on tester)",
				Direction.OUTPUT, resolvedPort.getDirection());
		assertTrue("Resolved port should be contained in tester entity",
				resolvedPort.eContainer() == testerEntity);
	}

	/** A network where {@code tester} writes to and reads from {@code processor}, under the given name. */
	private static String writerNetworkSource(String networkName) {
		return "package test;\n"
				+ "network " + networkName + " {\n"
				+ "    properties { test: true }\n"
				+ "    processor = new task {\n"
				+ "        in u8 input_val;\n"
				+ "        out u8 output_val;\n"
				+ "        void loop() {\n"
				+ "            u8 val = input_val.read();\n"
				+ "            output_val.write(val * 2);\n"
				+ "        }\n"
				+ "    };\n"
				+ "    tester = new task {\n"
				+ "        void loop() {\n"
				+ "            processor.input_val.write(5);\n"
				+ "            u8 result = processor.output_val.read();\n"
				+ "            print(\"Result: \", result);\n"
				+ "        }\n"
				+ "    };\n"
				+ "}\n";
	}

	/** Parses the source, checks it is a network without errors, and instantiates it into a DPN. */
	private Built build(String source) throws Exception {
		Module module = parseHelper.parse(source);
		assertNotNull(module);
		assertTrue("Parse errors: " + module.eResource().getErrors(),
				module.eResource().getErrors().isEmpty());

		CgEntity cxEntity = module.getEntities().get(0);
		assertTrue("Should be a Network", cxEntity instanceof Network);

		instantiator.update(module);

		Entity entity = getIrEntity(cxEntity);
		assertNotNull("DPN entity should exist", entity);
		assertTrue("Should be a DPN", entity instanceof DPN);
		return new Built((Network) cxEntity, (DPN) entity);
	}

	/** Gets the IR entity of a source entity through {@code forEachMapping}. */
	private Entity getIrEntity(CgEntity cxEntity) {
		Entity[] holder = { null };
		instantiator.forEachMapping(cxEntity, entity -> holder[0] = entity);
		return holder[0];
	}

	/** Runs the scheduling and transformation passes on every inline task of the network. */
	private void transformAllInlineTasks(Built built) {
		for (Inst inst : built.network.getInstances()) {
			Task task = inst.getTask();
			if (task == null) {
				continue;
			}

			Instance instance = instantiator.getMapping(built.dpn, inst);
			assertNotNull("Instance mapping for " + inst.getName(), instance);
			Actor actor = (Actor) instance.getEntity();
			assertNotNull("Actor for " + inst.getName(), actor);

			Variable setup = findFunction(task, NAME_SETUP);
			Variable loop = findFunction(task, NAME_LOOP);

			new CycleScheduler(instantiator, actor).schedule(setup, loop);
			new IfScheduler(instantiator, actor).visit();
			new ActorTransformer(instantiator, actor).visit();
			new FsmBeautifier().visit(actor);
			new CombinationalVisitor().visit(actor);
		}
	}

	private static Variable findFunction(Task task, String name) {
		for (Variable function : CgUtil.getFunctions(task)) {
			if (name.equals(function.getName())) {
				return function;
			}
		}
		return null;
	}

	/** Asserts that every action has a scheduler and a body procedure with a non-empty name. */
	private static void assertActionProceduresNamed(Actor actor) {
		for (Action action : actor.getActions()) {
			Procedure sched = action.getScheduler();
			Procedure body = action.getBody();
			assertNotNull("Action scheduler should not be null", sched);
			assertNotNull("Action body should not be null", body);
			assertNotNull("Scheduler name should not be null", sched.getName());
			assertTrue("Scheduler name should not be empty: " + sched.getName(),
					!sched.getName().isEmpty());
			assertNotNull("Body name should not be null", body.getName());
			assertTrue("Body name should not be empty: " + body.getName(),
					!body.getName().isEmpty());
		}
	}

	/**
	 * Checks every store in the actor's action bodies: a store into {@code processor_input_val} must hit the
	 * actor's own OUTPUT port, and none may hit the processor's INPUT port {@code input_val}.
	 *
	 * @return whether a store into the actor's own {@code processor_input_val} port was found
	 */
	private static boolean storesIntoOwnOutputPort(Actor actor) {
		boolean found = false;
		for (Action action : actor.getActions()) {
			Procedure body = action.getBody();
			if (body == null) {
				continue;
			}
			for (Var target : storeTargets(body)) {
				if (!(target instanceof Port storePort)) {
					continue;
				}

				if (WRITER_OUTPUT_PORT.equals(target.getName())) {
					assertEquals("Cross-task write port should be OUTPUT",
							Direction.OUTPUT, storePort.getDirection());
					assertTrue("Cross-task write port should belong to tester entity",
							storePort.eContainer() == actor);
					found = true;
				}

				// Storing into the processor's input would access the wrong entity's field in bytecode.
				boolean storesIntoForeignInput = "input_val".equals(target.getName())
						&& storePort.getDirection() == Direction.INPUT;
				assertFalse("InstStore targets processor's INPUT port 'input_val', should target tester's "
						+ "OUTPUT port 'processor_input_val'", storesIntoForeignInput);
			}
		}
		return found;
	}

	/** The variables written by the store instructions of a procedure's basic blocks. */
	private static List<Var> storeTargets(Procedure body) {
		List<Var> targets = new ArrayList<>();
		for (Block block : body.getBlocks()) {
			if (!(block instanceof BlockBasic basicBlock)) {
				continue;
			}
			for (Instruction instr : basicBlock.getInstructions()) {
				if (instr instanceof InstStore store && store.getTarget().getVariable() != null) {
					targets.add(store.getTarget().getVariable());
				}
			}
		}
		return targets;
	}

	/** Whether some connection into {@code target} goes from port {@code srcPort} to port {@code tgtPort}. */
	private static boolean hasConnection(DPN dpn, Instance target, String srcPort, String tgtPort) {
		for (Connection conn : dpn.getIncoming(target)) {
			Endpoint src = conn.getSourceEndpoint();
			Endpoint tgt = conn.getTargetEndpoint();
			if (src == null || tgt == null) {
				continue;
			}
			String actualSrc = conn.getSourcePort() != null ? conn.getSourcePort().getName() : "?";
			String actualTgt = conn.getTargetPort() != null ? conn.getTargetPort().getName() : "?";
			if (srcPort.equals(actualSrc) && tgtPort.equals(actualTgt)) {
				return true;
			}
		}
		return false;
	}

	private static Inst findCxInst(Network network, String name) {
		for (Inst inst : network.getInstances()) {
			if (name.equals(inst.getName())) {
				return inst;
			}
		}
		return null;
	}

	/** The first write statement in the task: {@code processor.input_val.write(5)} in these fixtures. */
	private static StatementWrite firstWrite(Task task) {
		Iterator<EObject> it = task.eAllContents();
		while (it.hasNext()) {
			EObject obj = it.next();
			if (obj instanceof StatementWrite write) {
				return write;
			}
		}
		return null;
	}

	private static Instance findInstance(DPN dpn, String name) {
		for (Instance inst : dpn.getInstances()) {
			if (name.equals(inst.getName())) {
				return inst;
			}
		}
		return null;
	}

	private static Port findPort(EList<Port> ports, String name) {
		for (Port p : ports) {
			if (name.equals(p.getName())) {
				return p;
			}
		}
		return null;
	}
}
