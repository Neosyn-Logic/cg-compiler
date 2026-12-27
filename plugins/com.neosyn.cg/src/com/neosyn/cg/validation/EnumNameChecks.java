/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.validation;

import static org.eclipse.xtext.EcoreUtil2.getContainerOfType;

import com.neosyn.cg.CgUtil;
import com.neosyn.cg.cg.Bundle;
import com.neosyn.cg.cg.CgEntity;
import com.neosyn.cg.cg.CgPackage.Literals;
import com.neosyn.cg.cg.Module;
import com.neosyn.cg.cg.Named;
import com.neosyn.cg.cg.Struct;
import com.neosyn.cg.cg.Task;
import com.neosyn.cg.cg.VarDecl;
import com.neosyn.cg.cg.VarRef;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.resource.CgResourceStrategy;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.ecore.EObject;

/**
 * The enum-literal name rules of {@link CgValidator}: a bare name must not mean two different things, because
 * the scope would pick one of them without a word. (The {@code com.neosyn.cg.cg.Enum} of the grammar is written
 * in full everywhere to tell it from {@link Enum}.)
 */
final class EnumNameChecks {

	private final CheckReporter reporter;

	EnumNameChecks(CheckReporter reporter) {
		this.reporter = reporter;
	}

	/**
	 * A bare enum literal that two enums of its task or bundle declare: the scope resolves it to the first
	 * enum's literal, so {@code v == X} on a value of the second enum compares against the wrong number. The
	 * qualified {@code B.X} is unambiguous and not checked; a literal of the task's own enum shadowing an
	 * imported bundle's is ordinary inner-scope shadowing and not flagged either.
	 */
	void checkLiteralAmbiguous(VarRef ref) {
		if (ref.getObjects().size() != 1) {
			return;
		}

		Named target = ref.getObjects().get(0);
		boolean isEnumLiteral = target != null && !target.eIsProxy()
				&& target.eContainer() instanceof com.neosyn.cg.cg.Enum;
		if (!isEnumLiteral) {
			return;
		}
		com.neosyn.cg.cg.Enum own = (com.neosyn.cg.cg.Enum) target.eContainer();
		if (!(own.eContainer() instanceof CgEntity)) {
			return;
		}
		if (isImplicitBundle(own.eContainer())) {
			// A file can hold several implicit bundles: checkFileScopeAmbiguous looks at all of them.
			return;
		}

		// The enums of the same entity that declare the same literal name.
		String name = target.getName();
		List<String> enums = new ArrayList<>();
		enums.add(own.getName());
		for (com.neosyn.cg.cg.Enum other : ((CgEntity) own.eContainer()).getEnums()) {
			if (other != own && name != null && declaresLiteral(other, name)) {
				enums.add(other.getName());
			}
		}
		if (enums.size() > 1) {
			reporter.error("'" + name + "' is ambiguous: enums " + String.join(", ", enums)
					+ " all declare it (the bare name would pick " + own.getName() + "." + name + "). Write "
					+ String.join(" or ", qualified(enums, name)) + ".", ref, Literals.VAR_REF__OBJECTS, 0,
					IssueCodes.ERR_ENUM_LITERAL_AMBIGUOUS);
		}
	}

	/**
	 * A name in a task that is also an enum literal the task sees bare: its own enums, those of the entities
	 * enclosing it and the file-scope ones. A task's declarations shadow the literals (variables and ports win
	 * over enum literals in the scope), so with {@code enum Mode { STOP, GO }} and {@code const int GO = 5} a bare
	 * {@code GO} is the const: {@code case GO:} on a {@code Mode} compares with 5 and the GO branch never runs,
	 * on every backend. Legal, so a warning, once, at the shadowing declaration; the cure is to rename it
	 * ({@code Mode.GO} names the literal, but a bare use stays the const).
	 */
	void checkShadowsLiteral(Variable variable) {
		String name = variable.getName();
		boolean cannotShadow = name == null || variable.eContainer() instanceof com.neosyn.cg.cg.Enum
				|| CgUtil.isFunction(variable) || getContainerOfType(variable, Struct.class) != null;
		if (cannotShadow) {
			return;
		}
		Task task = getContainerOfType(variable, Task.class);
		if (task == null) {
			return;
		}

		String literal = visibleLiteralNamed(task, name);
		if (literal == null) {
			return;
		}

		String kind = kindOf(variable);
		reporter.warning("The " + kind + " '" + name + "' shadows the enum literal " + literal + ": a bare '" + name
				+ "' in this task is the " + kind + ", so `case " + name + ":` on a "
				+ literal.substring(0, literal.indexOf('.')) + " does not match " + literal + ". Rename the "
				+ kind + ".", variable, Literals.NAMED__NAME, -1, IssueCodes.WARN_SHADOWS_ENUM_LITERAL);
	}

	/** Walks outwards from the task: each enclosing entity, and the implicit bundles of the file. */
	private static String visibleLiteralNamed(Task task, String name) {
		String literal = null;
		for (EObject scope = task; scope != null && literal == null; scope = scope.eContainer()) {
			if (scope instanceof CgEntity) {
				literal = literalNamed((CgEntity) scope, name);
			} else if (scope instanceof Module) {
				for (CgEntity entity : ((Module) scope).getEntities()) {
					if (literal == null && isImplicitBundle(entity)) {
						literal = literalNamed(entity, name);
					}
				}
			}
		}
		return literal;
	}

	/** What the shadowing declaration is, in the words of the message. */
	private static String kindOf(Variable variable) {
		if (CgUtil.isPort(variable)) {
			return "port";
		}
		if (CgUtil.isLocal(variable)) {
			return CgUtil.isConstant(variable) ? "local const" : "local variable";
		}
		if (variable.eContainer() instanceof Variable) {
			return "parameter";
		}
		return CgUtil.isConstant(variable) ? "const" : "state variable";
	}

	/** {@code Enum.NAME} when an enum of {@code entity} declares a literal {@code name}, else null. */
	private static String literalNamed(CgEntity entity, String name) {
		for (com.neosyn.cg.cg.Enum enm : entity.getEnums()) {
			if (declaresLiteral(enm, name)) {
				return enm.getName() + "." + name;
			}
		}
		return null;
	}

	/**
	 * A file-scope enum's literals resolve bare in the whole file, beside the file-scope consts, and the
	 * declarations of a file may be split over several implicit bundles. A bare name that two of those declare
	 * ({@code HIGH} in two file-scope enums, or a literal {@code HIGH} and a {@code const u8 HIGH}) would resolve
	 * to whichever the scope chain holds first, without a word. Refused at the bare use, naming every
	 * declaration. A qualified {@code Mode.HIGH} is not checked, and a name the task itself declares shadows
	 * these without a target here.
	 */
	void checkFileScopeAmbiguous(VarRef ref) {
		if (ref.getObjects().size() != 1) {
			return;
		}
		Named target = ref.getObjects().get(0);
		if (!(target instanceof Variable) || target.eIsProxy() || target.getName() == null) {
			return;
		}

		Bundle home = getContainerOfType(target, Bundle.class);
		Module module = getContainerOfType(target, Module.class);
		if (home == null || module == null || !CgResourceStrategy.isImplicitBundle(home)) {
			return;
		}

		// Every enum and const of the file's implicit bundles that declares this name.
		String name = target.getName();
		List<String> enums = new ArrayList<>();
		List<String> declarations = new ArrayList<>();
		for (CgEntity entity : module.getEntities()) {
			if (isImplicitBundle(entity)) {
				collectDeclarations((Bundle) entity, name, enums, declarations);
			}
		}
		// Two consts of one name are a duplicate declaration, reported at the declaration.
		if (enums.isEmpty() || declarations.size() < 2) {
			return;
		}

		String picked = target.eContainer() instanceof com.neosyn.cg.cg.Enum
				? ((com.neosyn.cg.cg.Enum) target.eContainer()).getName() + "." + name
				: "const " + name;
		reporter.error("'" + name + "' is ambiguous at file scope: " + String.join(", ", declarations)
				+ " all declare it (the bare name would pick " + picked + "). " + fixFor(name, enums, declarations),
				ref, Literals.VAR_REF__OBJECTS, 0, IssueCodes.ERR_ENUM_LITERAL_AMBIGUOUS);
	}

	private static void collectDeclarations(Bundle bundle, String name, List<String> enums,
			List<String> declarations) {
		for (com.neosyn.cg.cg.Enum enm : bundle.getEnums()) {
			if (declaresLiteral(enm, name)) {
				enums.add(enm.getName());
				declarations.add(enm.getName() + "." + name);
			}
		}
		for (VarDecl decl : bundle.getDecls()) {
			for (Variable declared : decl.getVariables()) {
				if (name.equals(declared.getName())) {
					declarations.add("const " + name);
				}
			}
		}
	}

	private static String fixFor(String name, List<String> enums, List<String> declarations) {
		if (declarations.size() == enums.size()) {
			return "Write " + String.join(" or ", declarations) + ".";
		}
		return "Rename the const, or write " + String.join(" or ", qualified(enums, name)) + " for the literal.";
	}

	private static List<String> qualified(List<String> enums, String name) {
		return enums.stream().map(enumName -> enumName + "." + name).toList();
	}

	private static boolean declaresLiteral(com.neosyn.cg.cg.Enum enm, String name) {
		return enm.getLiterals().stream().anyMatch(lit -> name.equals(lit.getName()));
	}

	private static boolean isImplicitBundle(EObject entity) {
		return entity instanceof Bundle && CgResourceStrategy.isImplicitBundle((Bundle) entity);
	}
}
