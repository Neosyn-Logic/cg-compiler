/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal;

import static org.eclipse.xtext.validation.ValidationMessageAcceptor.INSIGNIFICANT_INDEX;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * This class defines an error marker. Like a diagnostic but more lightweight.
 */
public final class ErrorMarker {

	/** Xtext issue code, or null. Only a coded marker can BLOCK a CLI build; see the coded constructor. */
	private final String code;

	private final EStructuralFeature feature;

	private final int index;

	private final String message;

	private final EObject source;

	/** True for a warning, false for an error. */
	private final boolean warning;

	/**
	 * Creates an error without a message.
	 *
	 * @param source the element the error is about
	 */
	public ErrorMarker(EObject source) {
		this(null, source, null, INSIGNIFICANT_INDEX);
	}

	/**
	 * Creates an error on a whole element.
	 *
	 * @param message the text
	 * @param source the element the error is about
	 */
	public ErrorMarker(String message, EObject source) {
		this(message, source, null, INSIGNIFICANT_INDEX);
	}

	/**
	 * Creates an error on a feature of an element.
	 *
	 * @param message the text
	 * @param source the element the error is about
	 * @param feature the feature the error is about
	 */
	public ErrorMarker(String message, EObject source, EStructuralFeature feature) {
		this(message, source, feature, INSIGNIFICANT_INDEX);
	}

	/**
	 * Creates an error on one value of a feature of an element.
	 *
	 * @param message the text
	 * @param source the element the error is about
	 * @param feature the feature the error is about
	 * @param index the position in the feature
	 */
	public ErrorMarker(String message, EObject source, EStructuralFeature feature, int index) {
		this(message, source, feature, index, null);
	}

	/**
	 * Creates a marker carrying an Xtext ISSUE CODE.
	 *
	 * <p>Markers reach the user through {@code CgValidator.printErrors}, which forwards them to
	 * {@code acceptError}. A diagnostic with no issue code cannot match
	 * {@code ValidationHelper.BLOCKING_ISSUE_CODES}, so it is surfaced as a non-blocking
	 * {@code warning:} however severe it is, and the CLI carries on and builds the design anyway: a
	 * connection the compiler had already found broken would still produce a simulation that runs the
	 * broken graph and reports success. Pass a code for any marker that must be able to stop a build.
	 *
	 * @param message the text
	 * @param source the element the error is about
	 * @param feature the feature the error is about
	 * @param index the position in the feature
	 * @param code the issue code
	 */
	public ErrorMarker(String message, EObject source, EStructuralFeature feature, int index, String code) {
		this(message, source, feature, index, code, false);
	}

	/**
	 * Creates a marker that is a WARNING, reported as one everywhere. The other markers are errors, shown as
	 * warnings by the CLI and the editor unless their code blocks, but still errors to a caller that validates
	 * the resource directly.
	 *
	 * @param message the text
	 * @param source the element the error is about
	 * @param feature the feature the error is about
	 * @param index the position in the feature
	 * @param code the issue code
	 * @param warning true for a warning
	 */
	public ErrorMarker(String message, EObject source, EStructuralFeature feature, int index, String code,
			boolean warning) {
		this.message = message;
		this.source = source;
		this.feature = feature;
		this.index = index;
		this.code = code;
		this.warning = warning;
	}

	/**
	 * Creates a new marker with the given message and using the same source, feature, index as the
	 * given marker.
	 *
	 * @param message the text
	 * @param marker the marker whose position, code and severity are copied
	 */
	public ErrorMarker(String message, ErrorMarker marker) {
		this.message = message;
		this.source = marker.getSource();
		this.feature = marker.getFeature();
		this.index = marker.getIndex();
		this.code = marker.getCode();
		this.warning = marker.isWarning();
	}

	/**
	 * Returns the issue code.
	 *
	 * @return the code, or null
	 */
	public String getCode() {
		return code;
	}

	/**
	 * Returns the feature the error is about.
	 *
	 * @return the feature, or null
	 */
	public EStructuralFeature getFeature() {
		return feature;
	}

	/**
	 * Returns the position in the feature.
	 *
	 * @return the index
	 */
	public int getIndex() {
		return index;
	}

	/**
	 * Returns the text of the error.
	 *
	 * @return the message
	 */
	public String getMessage() {
		return message;
	}

	/**
	 * Returns the element the error is about.
	 *
	 * @return the source
	 */
	public EObject getSource() {
		return source;
	}

	/**
	 * Tells whether this is a warning.
	 *
	 * @return true for a warning, false for an error
	 */
	public boolean isWarning() {
		return warning;
	}
}
