/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.conversion;

import com.google.inject.Inject;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.eclipse.xtext.common.services.DefaultTerminalConverters;
import org.eclipse.xtext.conversion.IValueConverter;
import org.eclipse.xtext.conversion.ValueConverter;
import org.eclipse.xtext.conversion.impl.KeywordAlternativeConverter;
import org.eclipse.xtext.conversion.impl.QualifiedNameValueConverter;

/**
 * Converts "true" and "false" to booleans, and hexadecimal to integer.
 */
public class CgValueConverter extends DefaultTerminalConverters {

	@Inject
	private BOOLValueConverter boolValueConverter;

	@Inject
	private CHARValueConverter charValueConverter;

	@Inject
	private BigDecimalValueConverter floatConverter;

	@Inject
	private QualifiedNameValueConverter fullyQualifiedNameConverter;

	@Inject
	private BigIntegerValueConverter integerConverter;

	@Inject
	private CgQualifiedNameValueConverter qualifiedNameValueConverter;

	@Inject
	private STRINGValueConverter stringValueConverter;

	@Inject
	private KeywordAlternativeConverter validIDConverter;

	// One instance per rule: a KeywordAlternativeConverter is bound to the rule it is set up with.
	@Inject
	private KeywordAlternativeConverter nameConverter;

	@Inject
	private KeywordAlternativeConverter memberNameConverter;

	@ValueConverter(rule = "BOOL")
	public IValueConverter<Boolean> getBoolConverter() {
		return boolValueConverter;
	}

	@ValueConverter(rule = "CHAR")
	public IValueConverter<BigInteger> getCharConverter() {
		return charValueConverter;
	}

	@ValueConverter(rule = "FLOAT")
	public IValueConverter<BigDecimal> getFloatConverter() {
		return floatConverter;
	}

	@ValueConverter(rule = "FullyQualifiedName")
	public IValueConverter<String> getFullyQualifiedNameConverter() {
		return fullyQualifiedNameConverter;
	}

	@ValueConverter(rule = "INTEGER")
	public IValueConverter<BigInteger> getIntegerConverter() {
		return integerConverter;
	}

	@ValueConverter(rule = "QualifiedName")
	public IValueConverter<String> getQualifiedNameValueConverter() {
		return qualifiedNameValueConverter;
	}

	@ValueConverter(rule = "ValidID")
	public IValueConverter<String> getValidIDConverter() {
		return validIDConverter;
	}

	/** `VarName`: ID or a contextual keyword (`in`, `out`, `sync`, `ready`, `ack`). */
	@ValueConverter(rule = "VarName")
	public IValueConverter<String> getNameConverter() {
		return nameConverter;
	}

	/** `MemberName`: as `VarName` without `ready`, for names also reached after a `.`. */
	@ValueConverter(rule = "MemberName")
	public IValueConverter<String> getMemberNameConverter() {
		return memberNameConverter;
	}

	/**
	 * Returns the converter of {@code STRING} tokens.
	 *
	 * @return the string converter
	 */
	@ValueConverter(rule = "STRING")
	public IValueConverter<String> STRING() {
		return stringValueConverter;
	}

}
