/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.services;

import com.neosyn.cg.cg.TypeDecl;
import com.neosyn.cg.instantiation.IInstantiator;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Type;
import java.math.BigInteger;

/** The IR type of a written type such as {@code u8}, {@code int<W>}, {@code bool} or {@code short}. */
final class TypeDeclTyper {

	private static final IrFactory ir = IrFactory.eINSTANCE;

	/** The width of an `int`, which a bare `signed` or `unsigned` also means. */
	private static final int DEFAULT_WIDTH = 32;

	private static final String SPEC_BOOL = "bool";

	private static final String SPEC_FLOAT = "float";

	private static final String SPEC_VOID = "void";

	private static final String SPEC_CHAR = "char";

	private final IInstantiator instantiator;

	private final Entity entity;

	TypeDeclTyper(IInstantiator instantiator, Entity entity) {
		this.instantiator = instantiator;
		this.entity = entity;
	}

	/** Returns the IR type written by {@code type}; a size given by a generic parameter is evaluated. */
	Type typeOf(TypeDecl type) {
		String spec = type.getSpec();
		Type special = specialType(spec);
		if (special != null) {
			return special;
		}

		boolean signed = type.isSigned() || !type.isUnsigned();
		// A signed or unsigned with no qualifier is an implicit "int". If the type is used in a TypeGen the
		// size will be overridden.
		int size = DEFAULT_WIDTH;
		if (spec != null && !spec.isEmpty()) {
			boolean unsignedPrefix = spec.charAt(0) == 'u';
			String rest = unsignedPrefix ? spec.substring(1) : spec;
			signed = signed && !unsignedPrefix;
			if (SPEC_CHAR.equals(rest)) {
				// Unless explicitly signed, a char is unsigned.
				signed = type.isSigned();
			}
			size = widthOf(rest, unsignedPrefix ? rest : spec.substring(1));
		}

		if (type.getSize() != null) {
			size = instantiator.evaluateInt(entity, type.getSize());
		}
		return ir.createTypeInt(size, signed);
	}

	/** The type of `bool`, `float` and `void`; null for any other specifier. */
	private static Type specialType(String spec) {
		if (SPEC_BOOL.equals(spec)) {
			return ir.createTypeBool();
		}
		if (SPEC_FLOAT.equals(spec)) {
			return ir.createTypeFloat();
		}
		return SPEC_VOID.equals(spec) ? ir.createTypeVoid() : null;
	}

	/** The width of a C-like name (`char`, `short`, `int`, `long`), else the number written like {@code i15}. */
	private static int widthOf(String name, String digits) {
		return switch (name) {
			case SPEC_CHAR -> 8;
			case "short" -> 16;
			case "int" -> 32;
			case "long" -> 64;
			default -> new BigInteger(digits).intValue();
		};
	}
}
