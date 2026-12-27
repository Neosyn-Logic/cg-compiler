/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.conversion;

/**
 * This class defines a string lexer.
 */
public class StringLexer {

	private static final int OCTAL_RADIX = 8;

	private static final int HEX_RADIX = 16;

	private final String buffer;

	private int index;

	/**
	 * Creates a lexer positioned after the opening quote of {@code buffer}.
	 *
	 * @param buffer a quoted char or string literal
	 */
	public StringLexer(String buffer) {
		this.buffer = buffer;
		index = 1;
	}

	private int getEscapedNumber(int length, int radix) {
		int num = Integer.parseUnsignedInt(buffer.substring(index, index + length), radix);
		index += length;
		return num;
	}

	/**
	 * Reads the next character, resolving an escape sequence ({@code \n}, an octal or a hexadecimal code).
	 *
	 * @return the code of the character
	 */
	public int getNextChar() {
		char c = buffer.charAt(index);
		index++;
		if (c != '\\') {
			return c;
		}
		return getEscapedChar();
	}

	/** Reads what follows a backslash: an octal code first, then a hexadecimal one or a one-letter escape. */
	private int getEscapedChar() {
		int octalLength = countOctalDigits();
		if (octalLength > 0) {
			return getEscapedNumber(octalLength, OCTAL_RADIX);
		}

		char c = buffer.charAt(index);
		index++;
		return switch (c) {
			case 'x' -> getEscapedNumber(2, HEX_RADIX);
			case 'u' -> getEscapedNumber(4, HEX_RADIX);
			case 'U' -> getEscapedNumber(8, HEX_RADIX);
			case 'b' -> '\b';
			case 'f' -> '\f';
			case 'n' -> '\n';
			case 'r' -> '\r';
			case 't' -> '\t';
			// ', " and \ stand for themselves.
			default -> c;
		};
	}

	/** How many octal digits start at the current position. */
	private int countOctalDigits() {
		int length = 0;
		char c = buffer.charAt(index);
		while (c >= '0' && c <= '7') {
			length++;
			if (!hasMoreChars(index + length)) {
				break;
			}
			c = buffer.charAt(index + length);
		}
		return length;
	}

	/**
	 * Tells whether characters remain before the closing quote.
	 *
	 * @return true if {@link #getNextChar()} can be called
	 */
	public boolean hasMoreChars() {
		return hasMoreChars(index);
	}

	private boolean hasMoreChars(int index) {
		return index < buffer.length() - 1;
	}
}
