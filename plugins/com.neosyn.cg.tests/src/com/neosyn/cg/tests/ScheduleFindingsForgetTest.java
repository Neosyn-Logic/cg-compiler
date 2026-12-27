/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.neosyn.cg.cg.CgFactory;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.internal.scheduler.Schedule;
import com.neosyn.cg.internal.scheduler.ScheduleFindings;
import com.neosyn.models.dpn.Actor;
import com.neosyn.models.dpn.DpnFactory;
import java.lang.reflect.Method;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;

/**
 * Forgetting an actor's findings (done before the actor is scheduled again) must also clear the
 * carried re-reads, or a rescheduled actor keeps stale entries (duplicate or wrong "read before the clock
 * break" warnings).
 */
public class ScheduleFindingsForgetTest {

	@Test
	public void forgetClearsCarriedRereads() throws Exception {
		Actor actor = DpnFactory.eINSTANCE.createActor();
		VarRef ref = CgFactory.eINSTANCE.createVarRef();
		Method record = ScheduleFindings.class.getDeclaredMethod("recordCarriedReread", Actor.class, VarRef.class,
				EObject.class, String.class);
		// The recorder is package-private and this test lives in another package.
		record.setAccessible(true);
		record.invoke(null, actor, ref, ref, "a second write");
		assertEquals(1, ScheduleFindings.carriedRereads(actor).size());

		Schedule.forgetReadsAfterWrite(actor);

		assertTrue(ScheduleFindings.carriedRereads(actor).isEmpty());
	}
}
