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

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.CgFactory;
import com.neosyn.cg.cg.Module;
import org.eclipse.emf.common.util.URI;
import org.junit.Test;

/** The package a file gets from its path, or from the line it declares, when it is not obvious from the text. */
public class ModulePackagesTest {

	private static String pathPackage(String uri) {
		return CgUtil.packageFromPath(URI.createURI(uri));
	}

	@Test
	public void foldersBelowSrcNameThePackage() {
		assertEquals("a.b", pathPackage("file:///w/proj/src/a/b/X.cg"));
	}

	@Test
	public void aFileDirectlyInSrcTakesTheProjectFolderName() {
		assertEquals("proj", pathPackage("file:///w/proj/src/X.cg"));
	}

	@Test
	public void aFileUnderNoSrcTakesItsFolderName() {
		assertEquals("proj", pathPackage("file:///w/proj/X.cg"));
	}

	@Test
	public void aFileAtTheRootGetsTheDefaultPackage() {
		assertEquals("main", pathPackage("file:///X.cg"));
	}

	@Test
	public void folderNamesBecomeIdentifiers() {
		assertEquals("_9x_y", pathPackage("file:///w/proj/src/9x-y/X.cg"));
	}

	@Test
	public void aDeclaredPackageWins() {
		Module module = CgFactory.eINSTANCE.createModule();
		module.setPackage("p.q");
		assertEquals("p.q", CgUtil.packageOf(module));
	}

	@Test
	public void anEmptyOrMissingPackageFallsBackToTheDefault() {
		Module module = CgFactory.eINSTANCE.createModule();
		assertEquals("main", CgUtil.packageOf(module));
		module.setPackage("");
		assertEquals("main", CgUtil.packageOf(module));
	}
}
