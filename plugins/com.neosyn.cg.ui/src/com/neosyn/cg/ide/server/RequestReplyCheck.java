/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import com.neosyn.cg.cg.StatementWrite;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.internal.scheduler.Schedule;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Endpoint;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.lsp4j.Position;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

/**
 * {@code c.write(x); v = r.read();} in one scheduled action, where the request {@code c} can only come back
 * as the reply {@code r}. The action's guard waits for {@code r} before it may send {@code c}, so it never
 * fires: {@code simulate} printed nothing until a 10-million-cycle timeout, and the HDL was equally dead,
 * while {@code generate} said "Success!". Flagged only when the source wrote first (recorded by
 * Schedule.read), the FINAL action still holds both ports, and a walk from the request reaches the reply
 * ({@link RequestReplyWalk#requestReachesReply}). `fence;` splits the action.
 */
final class RequestReplyCheck {

	/** The diagnostic code of the refusal; the extension reads it to offer the quick fix. */
	private static final String CODE = "T31";

	/** The write that makes a read wait: its port, the instances the request crosses, and its line. */
	private static final class Request {
		final Port out;
		final List<String> via;
		final int line;

		Request(Port out, List<String> via, int line) {
			this.out = out;
			this.via = via;
			this.line = line;
		}
	}

	private final RequestReplyWalk walk;
	private final List<String> transformErrors;
	private final Map<String, IrWarning> irWarnings;
	private final Set<String> failedEntityNames;

	/** Creates a check that reports into the collections of the run it belongs to. */
	RequestReplyCheck(RequestReplyWalk walk, List<String> transformErrors, Map<String, IrWarning> irWarnings,
			Set<String> failedEntityNames) {
		this.walk = walk;
		this.transformErrors = transformErrors;
		this.irWarnings = irWarnings;
		this.failedEntityNames = failedEntityNames;
	}

	/** Checks one task of a network; every read that can never complete is reported, each with its own message. */
	void check(DPN dpn, Instance instance, Actor actor) {
		for (Schedule.ReadAfterWrite raw : Schedule.readsAfterWrite(actor)) {
			Endpoint reply = new Endpoint(instance, raw.read);
			Endpoint replyFrom = dpn.getIncoming(reply);
			if (replyFrom == null || !RequestReplyWalk.handshaked(raw.read)) {
				continue;
			}

			INode node = NodeModelUtils.findActualNodeFor(raw.ref);
			int readLine = node == null ? -1 : node.getStartLine();
			Request request = latestRequest(dpn, instance, actor, raw, reply, readLine);
			if (request != null) {
				report(actor, raw, request, readLine);
			}
		}
	}

	/**
	 * Finds the write that deadlocks the read, or null. A Multiply/Divide peer has TWO request ports (a, b);
	 * the fix names the LATER write, or `fence;` after the first one leaves the second in the read's cycle.
	 */
	private Request latestRequest(DPN dpn, Instance instance, Actor actor, Schedule.ReadAfterWrite raw,
			Endpoint reply, int readLine) {
		Request best = null;
		for (Port out : raw.writtenBefore) {
			if (!RequestReplyWalk.handshaked(out) || !RequestReplyWalk.sameAction(actor, out, raw.read)) {
				continue;
			}
			// When EVERY action that writes the request also waits for the reply, no request can ever be
			// sent before the first reply -- so a chain that needs one request to produce the first reply (a
			// multi-cycle peer, a FIFO, a sub-network, a Multiply/Divide) is a deadlock too. Without that,
			// only the strict per-action rule.
			boolean writersWait = RequestReplyWalk.everyWriterWaitsFor(actor, out, raw.read);
			for (Endpoint to : dpn.getOutgoing(new Endpoint(instance, out))) {
				// A peer that needs several requests before its first answer (a layer reading a whole vector)
				// never gets them when this task sends the last one in the action that waits for the answer.
				boolean firstRequest = writersWait
						|| RequestSupply.tooFewBeforeAnswer(actor, out, raw.read, walk.requestsNeededBy(to));
				List<String> via = walk.requestReachesReply(dpn, to, reply, true);
				if (via == null && firstRequest) {
					via = walk.requestReachesReply(dpn, to, reply, false);
				}
				if (via == null || via.isEmpty()) {
					continue;
				}
				int line = lineOfWriteBefore(raw.ref, out.getName(), readLine);
				if (best == null || line > best.line) {
					best = new Request(out, via, line);
				}
				break;
			}
		}
		return best;
	}

	/** Records the deadlock as a transform error, an editor error with a quick fix, and a printed line. */
	private void report(Actor actor, Schedule.ReadAfterWrite raw, Request request, int readLine) {
		Port out = request.out;
		List<String> via = request.via;
		String peer = via.remove(via.size() - 1);
		String file = raw.ref.eResource() != null && raw.ref.eResource().getURI() != null
				? raw.ref.eResource().getURI().lastSegment() : "?";
		StringBuilder through = new StringBuilder();
		for (String hop : via) {
			through.append(through.length() == 0 ? " (through `" : "`, `").append(hop);
		}
		if (through.length() > 0) {
			through.append("`)");
		}

		// Keep the refusal, and SAY where the fix goes (a line, not a rule).
		String fix;
		if (request.line > 0) {
			fix = " Fix: add `fence;` on a new line right after `" + out.getName() + ".write(...)`"
					+ " (line " + request.line + "), so the read waits for the next cycle.";
		} else {
			fix = " Fix: add `fence;` between `" + out.getName() + ".write(...)` and `"
					+ raw.read.getName() + ".read()`, so the read waits for the next cycle.";
		}
		String message = file + ":" + (readLine < 0 ? "?" : String.valueOf(readLine))
				+ ": `" + raw.read.getName() + ".read()` waits in the same cycle for the answer"
				+ " to `" + out.getName() + ".write(...)`, and both go through `"
				+ peer + "`" + through + ", which only sees the request after this cycle"
				+ " -- this never completes (deadlock)." + fix;
		transformErrors.add(message);

		// And in the editor, on save: an error with a quick fix.
		IrWarning editorError = editorError(raw.ref, out.getName(), readLine,
				message.substring(message.indexOf(": ") + 2));
		if (editorError != null) {
			irWarnings.putIfAbsent(editorError.key(), editorError);
		}
		failedEntityNames.add(actor.getName());
		// Printed like the other transform errors: the result's error list alone reached the user only as
		// "skipped -- its transform failed".
		Diagnostics.print(message);
	}

	/**
	 * The line of the last {@code port.write(...)} at or above {@code readLine} in the task that holds
	 * {@code readRef}, for the suggested fix of the refusal; -1 when it cannot be found (then the message
	 * names the two statements instead of a line).
	 */
	private static int lineOfWriteBefore(EObject readRef, String port, int readLine) {
		INode node = writeNodeBefore(readRef, port, readLine);
		return node == null ? -1 : node.getStartLine();
	}

	/** The node of the last {@code port.write(...)} at or above {@code readLine}; null if none. */
	private static INode writeNodeBefore(EObject readRef, String port, int readLine) {
		if (readRef == null || readLine < 0) {
			return null;
		}
		EObject scope = EcoreUtil2.getContainerOfType(readRef, Task.class);
		if (scope == null) {
			return null;
		}
		INode best = null;
		for (StatementWrite write : EcoreUtil2.getAllContentsOfType(scope, StatementWrite.class)) {
			boolean writesPort = write.getPort() != null && write.getPort().getVariable() != null
					&& port.equals(write.getPort().getVariable().getName());
			if (!writesPort) {
				continue;
			}
			INode node = NodeModelUtils.findActualNodeFor(write);
			boolean isLatestSoFar = node != null && node.getStartLine() <= readLine
					&& (best == null || node.getStartLine() > best.getStartLine());
			if (isLatestSoFar) {
				best = node;
			}
		}
		return best;
	}

	/**
	 * The refusal in the editor: an ERROR on the read's line, with a quick fix that puts {@code fence;} right
	 * after the write -- on a new line with the write's indent, or just after its {@code ;} when the read
	 * shares the write's line. Null when the source is unknown.
	 */
	private static IrWarning editorError(EObject readRef, String port, int readLine, String message) {
		if (readRef == null || readRef.eResource() == null || readRef.eResource().getURI() == null || readLine < 0) {
			return null;
		}
		String uri = readRef.eResource().getURI().toString();
		INode write = writeNodeBefore(readRef, port, readLine);
		if (write == null) {
			return IrWarning.error(uri, readLine, CODE, message, null, 0, 0, null);
		}

		String text = write.getRootNode().getText();
		int at;
		String insert;
		if (write.getEndLine() >= readLine) {
			// The read shares the write's line: the fence goes right after the write's `;`.
			at = write.getEndOffset();
			insert = " fence;";
		} else {
			at = endOfLine(text, write.getEndOffset());
			insert = (text.indexOf("\r\n") >= 0 ? "\r\n" : "\n") + indentOfLine(text, write.getOffset()) + "fence;";
		}
		Position position = CgInlayHintService.positionAt(text, at);
		return IrWarning.error(uri, readLine, CODE, message, "Add `fence;` after `" + port + ".write(...)`",
				position.getLine(), position.getCharacter(), insert);
	}

	/** Returns the offset where the line holding {@code offset} ends, before its line break. */
	private static int endOfLine(String text, int offset) {
		int at = text.indexOf('\n', offset);
		if (at < 0) {
			return text.length();
		}
		if (at > 0 && text.charAt(at - 1) == '\r') {
			return at - 1;
		}
		return at;
	}

	/** Returns the leading blanks of the line holding {@code offset}. */
	private static String indentOfLine(String text, int offset) {
		int lineStart = text.lastIndexOf('\n', offset - 1) + 1;
		int end = lineStart;
		while (end < text.length() && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) {
			end++;
		}
		return text.substring(lineStart, end);
	}
}
