/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.validation;

import static com.neosyn.cg.validation.IssueCodes.ERR_TYPE_MISMATCH;

import com.neosyn.cg.services.VoidCxSwitch;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeBool;
import com.neosyn.models.ir.util.TypePrinter;
import com.neosyn.models.ir.util.TypeUtil;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.validation.ValidationMessageAcceptor;

/**
 * Abstract checker that provides "error" and "warning" protected methods similar to Validator.
 */
public abstract class Checker extends VoidCxSwitch {

	/** Receives the diagnostics; set at construction or later through {@link #setValidator}. */
	protected ValidationMessageAcceptor acceptor;

	/** Creates a checker whose acceptor is set later with {@link #setValidator}. */
	public Checker() {
		// The acceptor is injected afterwards.
	}

	/** Creates a checker that reports to the given acceptor. */
	public Checker(ValidationMessageAcceptor acceptor) {
		this.acceptor = acceptor;
	}

	/**
	 * Checks the expression can be assigned to the variable.
	 *
	 * @param typeTgt type of target
	 * @param typeSrc type of source
	 * @param source AST node to use to signal an error
	 */
	protected void checkAssign(Type typeTgt, Type typeSrc, EObject source,
			EStructuralFeature feature, int index) {
		if (typeTgt == null || typeSrc == null) {
			return;
		}

		if (!TypeUtil.canAssign(typeSrc, typeTgt)) {
			reportTypeMismatch(typeTgt, typeSrc, source, feature, index);
		}
	}

	/**
	 * Checks the expression can be assigned to the variable, and implicitly cast to bool if needed.
	 *
	 * @param typeTgt type of target
	 * @param typeSrc type of source
	 * @param source AST node to use to signal an error
	 */
	protected void checkAssignImplicitBool(Type typeTgt, Type typeSrc, EObject source,
			EStructuralFeature feature, int index) {
		if (typeTgt == null || typeSrc == null) {
			return;
		}

		if (!TypeUtil.canAssignBool(typeSrc, typeTgt)) {
			reportTypeMismatch(typeTgt, typeSrc, source, feature, index);
		}
	}

	/**
	 * The one-line fix for the commonest type mismatch: comparisons are bool, arithmetic is int, and
	 * there is no implicit conversion either way. Empty for every other pair.
	 */
	static String boolIntHint(Type from, Type to) {
		boolean fromBool = from instanceof TypeBool;
		boolean toBool = to instanceof TypeBool;
		if (fromBool && !toBool && !(to instanceof TypeArray)) {
			return " — C⏚ has no implicit bool/int conversion; write `c ? 1 : 0` to turn a bool into a number";
		}
		if (toBool && !fromBool && !(from instanceof TypeArray)) {
			return " — C⏚ has no implicit bool/int conversion; write `x != 0` to turn a number into a bool";
		}
		return "";
	}

	/**
	 * Like {@link #checkAssignImplicitBool} but tolerates integer narrowing (silent truncation to the
	 * target width). Use for assignments to a LOCAL variable of an explicitly declared width: the width
	 * is the intent. Genuinely incompatible assignments (e.g. array-to-scalar, non-size-1-int-to-bool)
	 * still error. Interface boundaries keep the strict check.
	 */
	protected void checkAssignAllowTruncation(Type typeTgt, Type typeSrc, EObject source,
			EStructuralFeature feature, int index) {
		if (typeTgt == null || typeSrc == null) {
			return;
		}

		if (!TypeUtil.canAssignBoolTruncating(typeSrc, typeTgt)) {
			reportTypeMismatch(typeTgt, typeSrc, source, feature, index);
		}
	}

	/** Reports an error with no issue code on the given feature and index. */
	protected void error(String message, EObject source, EStructuralFeature feature, int index) {
		error(message, source, feature, index, null);
	}

	/** Reports an error with an issue code on the given feature and index. */
	protected void error(String message, EObject source, EStructuralFeature feature, int index,
			String code, String... issueData) {
		acceptor.acceptError(message, source, feature, index, code, issueData);
	}

	/** Reports an error with an issue code on the whole feature. */
	protected void error(String message, EObject source, EStructuralFeature feature, String code,
			String... issueData) {
		acceptor.acceptError(message, source, feature,
				ValidationMessageAcceptor.INSIGNIFICANT_INDEX, code, issueData);
	}

	/**
	 * Sets the acceptor when it is not known at construction time (for example when this checker is
	 * injected).
	 *
	 * @param acceptor receives the diagnostics from now on
	 */
	public void setValidator(ValidationMessageAcceptor acceptor) {
		this.acceptor = acceptor;
	}

	/** Reports a warning with no issue code on the whole feature. */
	protected void warning(String message, EObject source, EStructuralFeature feature) {
		warning(message, source, feature, ValidationMessageAcceptor.INSIGNIFICANT_INDEX);
	}

	/** Reports a warning with no issue code on the given feature and index. */
	protected void warning(String message, EObject source, EStructuralFeature feature, int index) {
		warning(message, source, feature, index, null);
	}

	/** Reports a warning with an issue code on the whole feature. */
	protected void warning(String message, EObject source, EStructuralFeature feature, String code,
			String... issueData) {
		warning(message, source, feature, ValidationMessageAcceptor.INSIGNIFICANT_INDEX, code, issueData);
	}

	/** Reports a warning with an issue code on the given feature and index. */
	protected void warning(String message, EObject source, EStructuralFeature feature, int index,
			String code, String... issueData) {
		acceptor.acceptWarning(message, source, feature, index, code, issueData);
	}

	private void reportTypeMismatch(Type typeTgt, Type typeSrc, EObject source,
			EStructuralFeature feature, int index) {
		TypePrinter printer = new TypePrinter();
		String message = "Type mismatch: cannot convert from " + printer.toString(typeSrc) + " to "
				+ printer.toString(typeTgt) + boolIntHint(typeSrc, typeTgt);
		error(message, source, feature, index, ERR_TYPE_MISMATCH);
	}

}
