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

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.ide.server.CgDiagnostician;
import com.neosyn.cg.validation.CgValidator;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.emf.common.util.BasicDiagnostic;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.validation.EValidatorRegistrar;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Only the ports of another instance can be used. Naming anything else there ({@code c.count}) is one
 * link error that says so, whatever surrounds it, and no validator trips over the unresolved name.
 */
@RunWith(XtextRunner.class)
@InjectWith(CgInjectorProvider.class)
public class InstanceMemberAccessTest {

	@Inject
	private ParseHelper<Module> parseHelper;

	@Inject
	private Injector injector;

	private static String source(String statement) {
		return "package t;\n"
				+ "task Counter {\n    out u8 o;\n    u8 count;\n    u8 arr[4];\n"
				+ "    void loop() { count++; arr[0] = count; o.write(count); }\n}\n"
				+ "network Top {\n    out u8 y;\n    c = new Counter();\n    r = new task {\n"
				+ "        void loop() {\n            " + statement + "\n        }\n    };\n}\n";
	}

	/** The link errors and the validation errors of {@code statement}. */
	private List<String> errors(String statement) throws Exception {
		Module module = parseHelper.parse(source(statement), URI.createFileURI("/t/Top.cg"),
				injector.getInstance(XtextResourceSet.class));
		EcoreUtil.resolveAll(module);
		List<String> errors = module.eResource().getErrors().stream().map(Resource.Diagnostic::getMessage)
				.collect(Collectors.toList());
		Diagnostician diagnostician = CgDiagnostician.create(injector.getInstance(EValidatorRegistrar.class),
				injector.getInstance(CgValidator.class), "com.neosyn.cg.Cg");
		BasicDiagnostic chain = new BasicDiagnostic();
		diagnostician.validate(module, chain, diagnostician.createDefaultContext());
		chain.getChildren().stream().filter(d -> d.getSeverity() == Diagnostic.ERROR)
				.forEach(d -> errors.add(d.getMessage()));
		return errors;
	}

	private void assertOneError(String member, String statement) throws Exception {
		assertEquals(statement, List.of("c." + member + " cannot be resolved: only the ports of another instance"
				+ " can be used, not its variables. Send the value through a port"), errors(statement));
	}

	@Test
	public void portsOfAnotherInstanceAreFine() throws Exception {
		assertEquals(List.of(), errors("y.write(c.o.read());"));
	}

	@Test
	public void readingVariable() throws Exception {
		assertOneError("count", "y.write(c.count);");
		assertOneError("count", "u8 z = c.count; y.write(z);");
		assertOneError("count", "if (c.count == 1) y.write(1);");
		assertOneError("arr", "y.write(c.arr[0]);");
	}

	@Test
	public void writingVariable() throws Exception {
		assertOneError("count", "c.count = 1; y.write(1);");
		assertOneError("count", "c.count += 1; y.write(1);");
		assertOneError("count", "c.count++; y.write(1);");
	}

	@Test
	public void namesThatDoNotExist() throws Exception {
		assertOneError("nothing", "y.write(c.nothing);");
		assertOneError("read", "y.write(c.read);");
	}

	/** A link that succeeds after one that failed must not disturb the diagnostics. */
	@Test
	public void portNamedAfterVariable() throws Exception {
		assertOneError("count", "y.write(c.count); y.write(c.o.read());");
	}
}
