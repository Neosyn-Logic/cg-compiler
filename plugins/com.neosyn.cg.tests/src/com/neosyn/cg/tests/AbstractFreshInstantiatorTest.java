/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import com.google.inject.Inject;
import com.neosyn.cg.instantiation.IInstantiator;
import org.junit.Before;

/**
 * Starts each test with an empty instantiator. It is one per injector, shared by all test classes, and
 * it finds the previous version of an entity by resource URI and position: every parsed string has the
 * same default URI, so an entity of an earlier test would pass for the previous version of this one.
 */
public abstract class AbstractFreshInstantiatorTest {

	@Inject
	private IInstantiator instantiator;

	/** Drops what earlier tests left in the instantiator. */
	@Before
	public void forgetEarlierTests() {
		instantiator.clearData();
	}
}
