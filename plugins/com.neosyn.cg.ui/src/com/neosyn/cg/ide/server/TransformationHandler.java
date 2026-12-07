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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgPackage;
import com.neosyn.cg.cg.Inst;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Network;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.internal.compiler.passes.IrPassChain;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.cg.internal.compiler.CommentTranslator;
import com.neosyn.cg.internal.scheduler.Schedule;
import com.neosyn.models.dpn.Action;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.dpn.Unit;


/**
 * Handles transformation of C⏚ AST to IR (Intermediate Representation).
 * This includes scheduling and code generation for tasks, networks, and bundles.
 */
public class TransformationHandler {

    private final IInstantiator instantiator;

    // Track transformed actors to prevent re-transformation
    private final Set<String> transformedActorNames = new HashSet<>();

    /**
     * The actor each name was transformed as, this run. TRAPS T31 (S235): a file compiled after the
     * one that holds a task sees its own copy of that task, skipped as already transformed -- ports,
     * no actions -- so the request/reply check took a peer from another file for one that never
     * answers and stayed silent. It reads the transformed one instead ({@link #bodyOf}).
     */
    private final java.util.Map<String, Actor> transformedActors = new java.util.HashMap<>();

    // Transform errors collected this run (entity name included) so the caller
    // can surface them instead of losing them to stderr — see IrGenerationHandler.
    private final List<String> transformErrors = new ArrayList<>();

    /**
     * Names of the entities whose transform threw, so a later pass can SKIP them rather
     * than emit them. A failed transform leaves the actor half-built: the HDL backend
     * happily prints it as a module with the right ports and a body that drives nothing,
     * which elaborates and synthesises and computes nothing (TRAPS T70, and the same shape
     * as the SHA256 steps found in S173). Carried as names, not parsed back out of the
     * message strings.
     */
    private final Set<String> failedEntityNames = new HashSet<>();

    /**
     * IR-chain warnings of this run, with position and quick fix, for generateIR's result (TRAPS T227);
     * keyed so a task transformed once per specialization reports each warning once.
     */
    private final java.util.LinkedHashMap<String, IrWarning> irWarnings = new java.util.LinkedHashMap<>();

    public List<IrWarning> getIrWarnings() {
        return new ArrayList<>(irWarnings.values());
    }

    public List<String> getTransformErrors() {
        return transformErrors;
    }

    /** Entities whose transform threw this run. See {@link #failedEntityNames}. */
    public Set<String> getFailedEntityNames() {
        return failedEntityNames;
    }

    public void clearTransformErrors() {
        transformErrors.clear();
        pendingRequestReplyChecks.clear();
        failedEntityNames.clear();
        irWarnings.clear();
    }

    /**
     * Non-null while generate holds the transform CRASH lines back until its blocking check has
     * run. Generate must build IR BEFORE that check (validating first breaks cross-file
     * resolution: 16 census failures, TRAPS T180), so a crash on code the front end then refuses
     * (a bool added into a u4) used to be printed FIRST, ahead of the real errors. The deadlock
     * error is a finding of its own, not a crash, and is still printed at once.
     */
    private List<String> heldPrints;

    /** Hold the transform crash lines instead of printing them; see {@link #heldPrints}. */
    public void holdPrints() {
        heldPrints = new ArrayList<>();
    }

    /**
     * True while simulate holds the crash lines across its WHOLE run (TRAPS T307). Simulate builds
     * the IR of the project with no target file, so the IR handler's own hold never applies, and it
     * validates the named file only afterwards: a crash on code that check then refuses (a variable
     * shift inside a ternary) was printed ahead of the real error. While the caller holds, a release
     * from inside the IR handler keeps (true) or drops (false) the lines but never prints them.
     */
    private boolean callerHold;

    /** Simulate's hold, released by {@link #releaseForCaller}; see {@link #callerHold}. */
    public void holdForCaller() {
        callerHold = true;
        if (heldPrints == null) {
            heldPrints = new ArrayList<>();
        }
    }

    /** End simulate's hold: print the held lines, or drop them (it refused the run). */
    public void releaseForCaller(boolean print) {
        callerHold = false;
        releasePrints(print);
    }

    /** Stop holding: print the held lines, or drop them (the run is refused for blocking errors). */
    public void releasePrints(boolean print) {
        if (callerHold) {
            if (!print && heldPrints != null) {
                for (String line : heldPrints) {
                    ServerUtils.debugLog("[Transform] not printed (blocking errors refused the run): " + line);
                }
                heldPrints.clear();
            }
            return;
        }
        List<String> held = heldPrints;
        heldPrints = null;
        if (held == null) {
            return;
        }
        for (String line : held) {
            if (print) {
                Diagnostics.print(line);
            } else {
                ServerUtils.debugLog("[Transform] not printed (blocking errors refused the run): " + line);
            }
        }
    }

    private void printError(String line) {
        if (heldPrints != null) {
            heldPrints.add(line);
        } else {
            Diagnostics.print(line);
        }
    }

    public TransformationHandler(IInstantiator instantiator) {
        this.instantiator = instantiator;
    }

    /**
     * Clear tracking state for fresh transformation.
     */
    public void clearTrackingState() {
        transformedActorNames.clear();
        transformedActors.clear();
    }

    /**
     * Transform all entities in a module.
     */
    public void transformModule(Module module) {
        ServerUtils.debugLog("[Transform] transformModule() called");

        // Do not transform a source the front end has ALREADY rejected. The parser or linker has
        // already reported it precisely, with a file and a line; running the IR pipeline on the
        // wreckage only printed a crash naming the compiler's internals ABOVE the real diagnostic
        // (a NullPointerException on an undeclared name, an "Unresolved reference '?.?'"). The
        // generate path refuses a file with compile errors anyway, so nothing downstream wanted
        // this IR. Validation is unaffected (it runs through ValidationHelper on its own path).
        org.eclipse.emf.ecore.resource.Resource res = module.eResource();
        if (res != null && !res.getErrors().isEmpty()) {
            ServerUtils.debugLog("[Transform] SKIPPED: " + res.getErrors().size()
                    + " unresolved error(s) in " + res.getURI()
                    + " — the front end already reported them.");
            return;
        }

        // Translate comments
        new CommentTranslator(instantiator).doSwitch(module);

        for (CgEntity cxEntity : module.getEntities()) {
            ServerUtils.debugLog("[Transform] Processing entity: " + cxEntity.getName());

            instantiator.forEachMapping(cxEntity, entity -> transformEntity(cxEntity, entity));
        }

        // Also transform every specialization created during this transform. A
        // specialization is filed under its TEMPLATE cx entity, so a cross-file
        // specialization (e.g. LoadKey specialized from a parameterized Expander in
        // another file) is keyed under a template NOT in this module, and the loop above
        // never reaches it -- leaving the specialized actor with ports but NO compiled
        // BODY, so at simulation it never fires and the design deadlocks. Dispatch on the
        // TEMPLATE's kind, exactly as the module loop does; transformTask's
        // already-transformed guard makes this idempotent for same-module specializations.
        // Mirrors the specialization serialization pass in IrGenerationHandler.
        instantiator.forEachSpecialization(this::transformEntity);

        // ...and the comments of their own files (TRAPS T126: otherwise the header of an inline
        // task's HDL depended on which file instantiating its network was compiled last).
        new CommentTranslator(instantiator).translateSpecializations();

        ServerUtils.debugLog("[Transform] transformModule() completed");
    }

    /**
     * Transforms one IR entity using its source Cx entity to pick the pipeline.
     */
    private void transformEntity(CgEntity cxEntity, Entity entity) {
        if (entity == null) {
            ServerUtils.debugLog("[Transform] Entity mapping is null, skipping");
            return;
        }

        switch (cxEntity.eClass().getClassifierID()) {
        case CgPackage.BUNDLE:
            transformBundle((Bundle) cxEntity, (Unit) entity);
            break;

        case CgPackage.NETWORK:
            transformNetwork((Network) cxEntity, (DPN) entity);
            break;

        case CgPackage.TASK:
            transformTask((Task) cxEntity, (Actor) entity);
            break;
        }
    }

    /**
     * Transform a bundle to a unit.
     */
    public void transformBundle(Bundle bundle, Unit unit) {
        ServerUtils.debugLog("[Transform] transformBundle: " + bundle.getName());
        IrPassChain.transformBundle(instantiator, bundle, unit);
    }

    /**
     * Transform inner tasks of a network.
     */
    public void transformNetwork(Network network, DPN dpn) {
        ServerUtils.debugLog("[Transform] transformNetwork: " + network.getName());
        List<Instance> inner = new ArrayList<>();
        for (Inst inst : network.getInstances()) {
            Task task = inst.getTask();
            if (task != null) {
                Instance instance = instantiator.getMapping(dpn, inst);
                if (instance != null && instance.getEntity() instanceof Actor) {
                    Actor actor = (Actor) instance.getEntity();
                    transformTask(task, actor);
                    inner.add(instance);
                }
            }
        }
        // after ALL tasks are scheduled: the check needs the peer's actions too -- and the peer may
        // be a task of another file, or inside a sub-network, transformed later in the run (TRAPS
        // T31 S235: checked here, such a peer was never seen to answer). The caller runs the checks
        // once every file is transformed (runPendingRequestReplyChecks).
        for (Instance instance : inner) {
            pendingRequestReplyChecks.add(new Object[] { dpn, instance });
        }
    }

    /** TRAPS T31: the request/reply checks of this run, made once every file is transformed. */
    private final List<Object[]> pendingRequestReplyChecks = new ArrayList<>();

    /** Run the request/reply checks recorded since the last call; after the run's last transformModule. */
    public void runPendingRequestReplyChecks() {
        List<Object[]> pending = new ArrayList<>(pendingRequestReplyChecks);
        pendingRequestReplyChecks.clear();
        for (Object[] check : pending) {
            Instance instance = (Instance) check[1];
            checkRequestReplyInOneCycle((DPN) check[0], instance, (Actor) instance.getEntity());
        }
    }

    /**
     * TRAPS T31: {@code c.write(x); v = r.read();} in one scheduled action, where the request
     * {@code c} can only come back as the reply {@code r}. The action's guard waits for {@code r}
     * before it may send {@code c}, so it never fires: {@code simulate} printed nothing until a
     * 10-million-cycle timeout, and the HDL was equally dead, while {@code generate} said
     * "Success!". Flagged only when the source wrote first (recorded by Schedule.read), the FINAL
     * action still holds both ports, and a walk from the request reaches the reply
     * ({@link #requestReachesReply}). `fence;` splits the action.
     */
    private void checkRequestReplyInOneCycle(DPN dpn, Instance instance, Actor actor) {
        for (Schedule.ReadAfterWrite raw : Schedule.readsAfterWrite(actor)) {
            Endpoint reply = new Endpoint(instance, raw.read);
            Endpoint replyFrom = dpn.getIncoming(reply);
            if (replyFrom == null || !handshaked(raw.read)) {
                continue;
            }
            for (Port out : raw.writtenBefore) {
                if (!handshaked(out) || !sameAction(actor, out, raw.read)) {
                    continue;
                }
                // TRAPS T31 (S235): when EVERY action that writes the request also waits for the
                // reply, no request can ever be sent before the first reply -- so a chain that
                // needs one request to produce the first reply (a multi-cycle peer, a FIFO, a
                // sub-network) is a deadlock too. Without that, only the strict per-action rule.
                boolean firstRequest = everyWriterWaitsFor(actor, out, raw.read);
                for (Endpoint to : dpn.getOutgoing(new Endpoint(instance, out))) {
                    List<String> via = requestReachesReply(dpn, to, reply, true);
                    if (via == null && firstRequest) {
                        via = requestReachesReply(dpn, to, reply, false);
                    }
                    if (via == null || via.isEmpty()) {
                        continue;
                    }
                    String peer = via.remove(via.size() - 1);
                    String file = raw.ref.eResource() != null && raw.ref.eResource().getURI() != null
                            ? raw.ref.eResource().getURI().lastSegment() : "?";
                    org.eclipse.xtext.nodemodel.INode node =
                            org.eclipse.xtext.nodemodel.util.NodeModelUtils.findActualNodeFor(raw.ref);
                    StringBuilder through = new StringBuilder();
                    for (String hop : via) {
                        through.append(through.length() == 0 ? " (through `" : "`, `").append(hop);
                    }
                    if (through.length() > 0) {
                        through.append("`)");
                    }
                    int readLine = node == null ? -1 : node.getStartLine();
                    int writeLine = lineOfWriteBefore(raw.ref, out.getName(), readLine);
                    // decision 12-06: keep the refusal, and SAY where the fix goes (a line, not a rule)
                    String fix = writeLine > 0
                            ? " Fix: add `fence;` on a new line right after `" + out.getName() + ".write(...)`"
                                    + " (line " + writeLine + "), so the read waits for the next cycle."
                            : " Fix: add `fence;` between `" + out.getName() + ".write(...)` and `"
                                    + raw.read.getName() + ".read()`, so the read waits for the next cycle.";
                    String message = file + ":" + (readLine < 0 ? "?" : String.valueOf(readLine))
                            + ": `" + raw.read.getName() + ".read()` waits in the same cycle for the answer"
                            + " to `" + out.getName() + ".write(...)`, and both go through `"
                            + peer + "`" + through + ", which only sees the request after this cycle"
                            + " -- this never completes (deadlock)." + fix;
                    transformErrors.add(message);
                    failedEntityNames.add(actor.getName());
                    // printed like the other transform errors: the result's error list alone reached
                    // the user only as "skipped -- its transform failed"
                    Diagnostics.print(message);
                    return;
                }
            }
        }
    }

    /**
     * The line of the last {@code port.write(...)} at or above {@code readLine} in the task that holds
     * {@code readRef}, for T31's suggested fix; -1 when it cannot be found (then the message names the
     * two statements instead of a line).
     */
    private static int lineOfWriteBefore(org.eclipse.emf.ecore.EObject readRef, String port, int readLine) {
        if (readRef == null || readLine < 0) {
            return -1;
        }
        org.eclipse.emf.ecore.EObject scope = org.eclipse.xtext.EcoreUtil2.getContainerOfType(readRef, Task.class);
        if (scope == null) {
            return -1;
        }
        int best = -1;
        for (com.neosyn.cg.cg.StatementWrite w
                : org.eclipse.xtext.EcoreUtil2.getAllContentsOfType(scope, com.neosyn.cg.cg.StatementWrite.class)) {
            if (w.getPort() == null || w.getPort().getVariable() == null
                    || !port.equals(w.getPort().getVariable().getName())) {
                continue;
            }
            org.eclipse.xtext.nodemodel.INode n = org.eclipse.xtext.nodemodel.util.NodeModelUtils.findActualNodeFor(w);
            if (n != null && n.getStartLine() <= readLine && n.getStartLine() > best) {
                best = n.getStartLine();
            }
        }
        return best;
    }

    /** A step of the walk: an input endpoint, inside the sub-network instances {@code path}. */
    private static final class Hop {
        final List<Instance> path;
        final Endpoint at;
        final Hop from;

        Hop(List<Instance> path, Endpoint at, Hop from) {
            this.path = path;
            this.at = at;
            this.from = from;
        }

        List<Object> key() {
            List<Object> key = new ArrayList<>(path);
            key.add(at);
            return key;
        }
    }

    private static final Set<String> FIFO_BUILTINS = Set.of("std.fifo.SynchronousFIFO", "std.fifo.AsynchronousFIFO");

    /**
     * Whether the request arriving at {@code first} can only come back as {@code reply}: a walk
     * from {@code first} along outputs that each hop can only write after reading the input the
     * request reached it on. Returns the top-level instances crossed, the reply's producer last,
     * or {@code null} when no such chain exists.
     * <p>{@code strict}: a task hop needs EVERY action writing the output to read the input
     * ({@link #replyNeedsRequest}); a sub-network or built-in ends the walk. TRAPS T31: the first
     * version looked at the direct consumer only, so {@code seq.c -> relay -> dut -> seq.r} still
     * hung silently on both backends.
     * <p>{@code !strict} (only asked when no request can be sent before the first reply): a task
     * hop needs no path from its initial state to a write of the output that skips reading the
     * input ({@link #firstOutputNeedsInput} -- a peer that reads, then answers a cycle later); a
     * SynchronousFIFO/AsynchronousFIFO's {@code dout} needs its {@code din}; a sub-network is
     * walked through. TRAPS T31 (S235): these four shapes still hung silently on all three
     * backends. Anything else ends the walk: missing a case keeps the old behaviour, a wrong
     * refusal would block a working design.
     */
    private List<String> requestReachesReply(DPN top, Endpoint first, Endpoint reply, boolean strict) {
        java.util.ArrayDeque<Hop> queue = new java.util.ArrayDeque<>();
        Set<List<Object>> seen = new HashSet<>();
        Hop start = new Hop(new ArrayList<>(), first, null);
        queue.add(start);
        seen.add(start.key());
        while (!queue.isEmpty()) {
            Hop hop = queue.poll();
            Instance inst = hop.at.getInstance();
            if (hop.path.isEmpty() && hop.at.equals(reply)) {
                List<String> via = new ArrayList<>();
                for (Hop h = hop.from; h != null; h = h.from) {
                    String name = h.path.isEmpty() ? h.at.getInstance().getName() : h.path.get(0).getName();
                    if (via.isEmpty() || !via.get(0).equals(name)) {
                        via.add(0, name);
                    }
                }
                return via;
            }
            DPN here = hop.path.isEmpty() ? top : (DPN) hop.path.get(hop.path.size() - 1).getEntity();
            List<Hop> next = new ArrayList<>();
            if (inst == null) {
                // an output port of the sub-network we are in: continue in its parent
                if (strict || hop.path.isEmpty()) {
                    continue;
                }
                List<Instance> up = new ArrayList<>(hop.path.subList(0, hop.path.size() - 1));
                Instance sub = hop.path.get(hop.path.size() - 1);
                DPN parent = up.isEmpty() ? top : (DPN) up.get(up.size() - 1).getEntity();
                for (com.neosyn.models.dpn.Connection c : parent.getOutgoing(sub)) {
                    if (c.getSourcePort() != null && c.getSourcePort().getName() != null
                            && c.getSourcePort().getName().equals(hop.at.getPort().getName())) {
                        next.add(new Hop(up, c.getTargetEndpoint(), hop));
                    }
                }
            } else if (inst.getEntity() instanceof DPN && !inst.getEntity().eIsProxy()) {
                if (strict) {
                    continue;
                }
                DPN inner = (DPN) inst.getEntity();
                List<Instance> down = new ArrayList<>(hop.path);
                down.add(inst);
                for (Port p : inner.getInputs()) {
                    if (p.getName() != null && p.getName().equals(hop.at.getPort().getName())) {
                        for (com.neosyn.models.dpn.Connection c : inner.getOutgoing(p)) {
                            next.add(new Hop(down, c.getTargetEndpoint(), hop));
                        }
                    }
                }
            } else if (inst.getEntity() instanceof Actor && !inst.getEntity().eIsProxy()
                    && com.neosyn.core.util.CoreUtil.getImplementation(inst.getEntity()) == null) {
                Actor actor = (Actor) inst.getEntity();
                Actor body = bodyOf(actor);
                Port in = body == actor ? hop.at.getPort() : named(body.getInputs(), hop.at.getPort());
                for (Port out : actor.getOutputs()) {
                    Port bodyOut = body == actor ? out : named(body.getOutputs(), out);
                    if (!handshaked(out) || in == null || bodyOut == null) {
                        continue;
                    }
                    boolean needs = replyNeedsRequest(body, bodyOut, in)
                            || (!strict && firstOutputNeedsInput(body, bodyOut, in));
                    if (needs) {
                        for (Endpoint to : here.getOutgoing(new Endpoint(inst, out))) {
                            next.add(new Hop(hop.path, to, hop));
                        }
                    }
                }
            } else if (!strict && hop.at.getPort() != null && "din".equals(hop.at.getPort().getName())
                    && FIFO_BUILTINS.contains(com.neosyn.models.util.BuiltinPortTypeResolver
                            .getEntityTypeFromInstance(inst))) {
                for (com.neosyn.models.dpn.Connection c : here.getOutgoing(inst)) {
                    if (c.getSourcePort() != null && "dout".equals(c.getSourcePort().getName())) {
                        next.add(new Hop(hop.path, c.getTargetEndpoint(), hop));
                    }
                }
            }
            for (Hop n : next) {
                if (seen.add(n.key())) {
                    queue.add(n);
                }
            }
        }
        return null;
    }

    /**
     * Whether {@code actor} cannot write {@code out} before it has read {@code in} once: no path
     * of its FSM from the initial state reaches an action that writes {@code out} without first
     * crossing one that reads {@code in} (an action that does both is fine: it waits for the
     * input). Guards are ignored, so a path that cannot run in practice only makes this say
     * {@code false} -- no refusal. Without an FSM, {@link #replyNeedsRequest} already says it all.
     */
    private static boolean firstOutputNeedsInput(Actor actor, Port out, Port in) {
        if (!actor.hasFsm() || actor.getFsm() == null || actor.getFsm().getInitialState() == null) {
            return false;
        }
        boolean writes = false;
        for (Action action : allActions(actor)) {
            if (action.getOutputPattern() != null && action.getOutputPattern().contains(out)) {
                writes = true;
            }
        }
        if (!writes) {
            return false;
        }
        java.util.ArrayDeque<com.neosyn.models.dpn.State> queue = new java.util.ArrayDeque<>();
        Set<com.neosyn.models.dpn.State> seen = new HashSet<>();
        queue.add(actor.getFsm().getInitialState());
        seen.add(actor.getFsm().getInitialState());
        while (!queue.isEmpty()) {
            com.neosyn.models.dpn.State state = queue.poll();
            for (com.neosyn.models.graph.Edge edge : state.getOutgoing()) {
                if (!(edge instanceof com.neosyn.models.dpn.Transition)) {
                    continue;
                }
                com.neosyn.models.dpn.Transition t = (com.neosyn.models.dpn.Transition) edge;
                Action action = t.getAction();
                if (action != null && action.getInputPattern() != null && action.getInputPattern().contains(in)) {
                    continue; // the input is read here: what follows is after a request
                }
                if (action == null || (action.getOutputPattern() != null && action.getOutputPattern().contains(out))) {
                    return false; // writes the output (or unknown) with no request read before
                }
                if (seen.add(t.getTarget())) {
                    queue.add(t.getTarget());
                }
            }
        }
        return true;
    }

    /**
     * A port whose read waits for a valid: push, stream, framed. A bare port ({@code in bool x})
     * is read every cycle without waiting, so it can never hold a cycle back. TRAPS T31 (S235):
     * the check took any synchronous port and refused `c.write(true); bool v = r.read();` on bare
     * ports, which runs; with the sub-network/specialization peers now seen, it also refused the
     * PWM cores' monitors (a bare `fault` written, a bare `hi` read, in one cycle).
     */
    private static boolean handshaked(Port port) {
        return port.isSynchronous() && port.getInterface() != null
                && port.getInterface() != com.neosyn.models.dpn.InterfaceType.BARE;
    }

    /**
     * {@code actor}, or, when this copy was skipped as already transformed (no actions), the actor
     * its name was transformed as -- see {@link #transformedActors}.
     */
    private Actor bodyOf(Actor actor) {
        if (!actor.getActions().isEmpty()) {
            return actor;
        }
        Actor done = transformedActors.get(actor.getName());
        return done != null && !done.getActions().isEmpty() ? done : actor;
    }

    /** The port of {@code ports} with the name of {@code port}, or null. */
    private static Port named(List<Port> ports, Port port) {
        for (Port p : ports) {
            if (p.getName() != null && p.getName().equals(port.getName())) {
                return p;
            }
        }
        return null;
    }

    /** The actor's actions and those its FSM's transitions run (the same ones, normally). */
    private static Set<Action> allActions(Actor actor) {
        Set<Action> actions = new java.util.LinkedHashSet<>(actor.getActions());
        if (actor.hasFsm() && actor.getFsm() != null) {
            for (com.neosyn.models.dpn.Transition t : actor.getFsm().getTransitions()) {
                if (t.getAction() != null) {
                    actions.add(t.getAction());
                }
            }
        }
        return actions;
    }

    /**
     * Whether every action of {@code actor} that writes {@code out} also waits for {@code in}:
     * then no {@code out} is sent before the first {@code in} arrives.
     */
    private static boolean everyWriterWaitsFor(Actor actor, Port out, Port in) {
        for (Action action : allActions(actor)) {
            if (action.getOutputPattern() != null && action.getOutputPattern().contains(out)
                    && (action.getInputPattern() == null || !action.getInputPattern().contains(in))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the peer can only produce {@code reply} by consuming {@code request}: EVERY action
     * that writes the reply also reads the request. SoC's bus slave writes its rdata in setup()
     * and on every cycle whatever its select does, so the decoder that selects it and reads it
     * back in one cycle is fine -- flagging it (the first version did) blocked a working design.
     */
    private static boolean replyNeedsRequest(Actor peer, Port reply, Port request) {
        boolean writesReply = false;
        for (Action action : peer.getActions()) {
            if (action.getOutputPattern() != null && action.getOutputPattern().contains(reply)) {
                writesReply = true;
                if (action.getInputPattern() == null || !action.getInputPattern().contains(request)) {
                    return false;
                }
            }
        }
        return writesReply;
    }

    private static boolean sameAction(Actor actor, Port out, Port in) {
        for (Action action : actor.getActions()) {
            if (action.getOutputPattern() != null && action.getInputPattern() != null
                    && action.getOutputPattern().contains(out) && action.getInputPattern().contains(in)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Transform a task to an actor through {@link IrPassChain} (the chain the test suite's
     * CgGenerator runs too), once per actor per run; a crash is recorded, not thrown.
     */
    public void transformTask(Task task, Actor actor) {
        String actorName = actor.getName();
        ServerUtils.debugLog("[Transform] transformTask: " + task.getName() + " -> " + actorName);

        // Skip if already transformed
        if (transformedActorNames.contains(actorName)) {
            ServerUtils.debugLog("[Transform]   SKIPPING (already transformed): " + actorName);
            return;
        }
        transformedActorNames.add(actorName);
        transformedActors.put(actorName, actor);

        try {
            String uri = task.eResource() == null || task.eResource().getURI() == null ? null
                    : task.eResource().getURI().toString();
            IrPassChain.transformTask(instantiator, task, actor, Diagnostics::warning, finding -> {
                if (uri != null) {
                    IrWarning w = IrWarning.of(uri, finding);
                    irWarnings.putIfAbsent(w.key(), w);
                }
            });
            ServerUtils.debugLog("[Transform]   Completed: " + actor.getActions().size() + " actions, " + countInstructions(actor) + " instructions for " + actorName);

        } catch (Exception e) {
            java.io.StringWriter sw = new java.io.StringWriter();
            e.printStackTrace(new java.io.PrintWriter(sw));
            ServerUtils.debugLog("[Transform] ERROR transforming " + actorName + ": " + e.getClass().getName() + ": " + e.getMessage() + "\n" + sw.toString());
            // Surface failures the way the LSP / CLI user actually sees them.
            // Without this, IR-gen NPEs silently produce malformed .ir files
            // and the downstream HDL pass drops the entity without telling anyone.
            transformErrors.add("Transform error in " + actorName + ": "
                    + e.getClass().getSimpleName() + " — " + e.getMessage());
            failedEntityNames.add(actorName);
            // TRAPS T261: a source with a syntax or link error already blocks the build, and a
            // half-parsed entity makes the transform fail in ways that say nothing about the
            // source ("Port not found for variable"). Printed first, that line hid the real
            // errors from a reader and from a model repairing its code. Keep it recorded, print
            // it only when the sources are clean -- then it IS the news.
            if (!hasParseOrLinkErrors(task)) {
                printError("Transform error in " + actorName + ": "
                        + e.getClass().getSimpleName() + " — " + e.getMessage()
                        + " (for the stack trace, re-run with -Dneosyn.debug.ir=true: it is written to ~/neosyn-ir-debug.log)");
            }
        }
    }

    private static boolean hasParseOrLinkErrors(org.eclipse.emf.ecore.EObject object) {
        org.eclipse.emf.ecore.resource.Resource r = object.eResource();
        if (r == null || r.getResourceSet() == null) {
            return false;
        }
        for (org.eclipse.emf.ecore.resource.Resource each : r.getResourceSet().getResources()) {
            if (!each.getErrors().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Count total instructions across all action body procedures.
     */
    private int countInstructions(Actor actor) {
        int total = 0;
        for (com.neosyn.models.dpn.Action action : actor.getActions()) {
            for (com.neosyn.models.ir.Block block : action.getBody().getBlocks()) {
                if (block instanceof com.neosyn.models.ir.BlockBasic) {
                    total += ((com.neosyn.models.ir.BlockBasic) block).getInstructions().size();
                }
            }
            for (com.neosyn.models.ir.Block block : action.getScheduler().getBlocks()) {
                if (block instanceof com.neosyn.models.ir.BlockBasic) {
                    total += ((com.neosyn.models.ir.BlockBasic) block).getInstructions().size();
                }
            }
        }
        return total;
    }
}
