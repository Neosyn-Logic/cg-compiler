/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.internal.instantiation;

import com.neosyn.cg.cg.ExpressionFile;
import com.neosyn.cg.cg.Variable;
import com.neosyn.cg.validation.IssueCodes;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeArray;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.util.TypePrinter;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * Reads the elements of a constant array from a file: <code>i32 data[25088] = file("w1.hex");</code>.
 * The file is read when the design is validated, and the values go into the same IR as
 * inline literals, so nothing downstream knows the difference.
 *
 * <p>Format: the <code>$readmemh</code> subset. Words in hex (<code>file("x.txt", dec)</code>: decimal)
 * separated by whitespace or newlines, <code>//</code> and <code>/* *&#47;</code> comments. No
 * <code>@address</code>. A hex word is the element's bits: <code>FF</code> in an <code>i8</code> is
 * -1 (two's complement at the element width).
 */
public final class ArrayFileLoader {

	/** Either the values, or one error (message and stable code), never both. */
	public static final class Result {
		public final List<BigInteger> values;
		public final String error;
		public final String code;
		public final File file;

		Result(File file, List<BigInteger> values) {
			this.file = file;
			this.values = values;
			this.error = null;
			this.code = null;
		}

		Result(File file, String code, String error) {
			this.file = file;
			this.values = null;
			this.error = error;
			this.code = code;
		}

		public boolean isError() {
			return error != null;
		}
	}

	/** One word of the file with the line it came from. */
	private static final class Word {
		final String text;
		final int line;

		Word(String text, int line) {
			this.text = text;
			this.line = line;
		}
	}

	private static final class Parsed {
		final String stamp;
		final List<Word> words;

		Parsed(String stamp, List<Word> words) {
			this.stamp = stamp;
			this.words = words;
		}
	}

	private static final Map<String, Parsed> CACHE = new ConcurrentHashMap<>();

	private ArrayFileLoader() {
	}

	/** The directory of the .cg file that holds the given node. */
	public static File directoryOf(EObject node) {
		Resource resource = node.eResource();
		if (resource != null && resource.getURI() != null) {
			URI uri = resource.getURI();
			if (uri.isFile()) {
				File parent = new File(uri.toFileString()).getAbsoluteFile().getParentFile();
				if (parent != null) {
					return parent;
				}
			}
		}
		return new File("").getAbsoluteFile();
	}

	/** Resolves the path of a <code>file(...)</code> relative to its .cg file. */
	public static File resolve(ExpressionFile expr) {
		File path = new File(expr.getPath());
		return path.isAbsolute() ? path : new File(directoryOf(expr), expr.getPath());
	}

	/**
	 * Loads the file of the given expression for an array of the given type.
	 *
	 * @param expr
	 *            the <code>file(...)</code> expression, contained in the array's variable
	 * @param type
	 *            the declared type of that variable
	 */
	public static Result load(ExpressionFile expr, Type type) {
		File file = resolve(expr);
		String shown = expr.getPath();
		String name = expr.eContainer() instanceof Variable variable ? variable.getName() : "?";

		Result invalid = checkDeclaration(expr, type, file, name);
		if (invalid != null) {
			return invalid;
		}

		TypeArray array = (TypeArray) type;
		TypeInt element = (TypeInt) array.getElementType();
		int declared = array.getDimensions().get(0);

		if (!file.isFile()) {
			return new Result(file, IssueCodes.ERR_FILE_INIT_NOT_FOUND,
					"file '" + shown + "' not found (looked in " + file.getAbsoluteFile().getParent() + ")");
		}
		List<Word> words;
		try {
			words = words(file);
		} catch (IOException e) {
			return new Result(file, IssueCodes.ERR_FILE_INIT_NOT_FOUND,
					"file '" + shown + "' cannot be read (" + e.getMessage() + ")");
		}

		return convert(file, words, element, "dec".equals(formatOf(expr)), declared, name);
	}

	private static String formatOf(ExpressionFile expr) {
		return expr.getFormat() == null ? "hex" : expr.getFormat();
	}

	/** Checks the function, the format and the declared type; returns the error, or null when all three are fine. */
	private static Result checkDeclaration(ExpressionFile expr, Type type, File file, String name) {
		String shown = expr.getPath();
		if (!"file".equals(expr.getFunction())) {
			return new Result(file, IssueCodes.ERR_FILE_INIT_FORMAT, "'" + expr.getFunction() + "(\"" + shown
					+ "\")' is not an initial value: only file(\"path\") reads a file");
		}

		String format = formatOf(expr);
		if (!"hex".equals(format) && !"dec".equals(format)) {
			return new Result(file, IssueCodes.ERR_FILE_INIT_FORMAT,
					"file(\"" + shown + "\", " + format + "): the format is hex or dec");
		}

		boolean oneDimensionalInts = type instanceof TypeArray array && array.getDimensions().size() == 1
				&& array.getElementType() instanceof TypeInt;
		if (!oneDimensionalInts) {
			return new Result(file, IssueCodes.ERR_FILE_INIT_TYPE, "file(\"" + shown + "\") fills a one-dimensional "
					+ "integer array, but '" + name + "' is " + new TypePrinter().toString(type));
		}
		return null;
	}

	/** Converts the words of the file to element values, or returns the first error. */
	private static Result convert(File file, List<Word> words, TypeInt element, boolean dec, int declared,
			String name) {
		String base = file.getName();
		int bits = element.getSize();
		boolean signed = element.isSigned();
		BigInteger modulus = BigInteger.ONE.shiftLeft(bits);
		BigInteger half = BigInteger.ONE.shiftLeft(bits - 1);
		List<BigInteger> values = new ArrayList<>(words.size());
		for (Word word : words) {
			String text = word.text;
			if (text.startsWith("@")) {
				return new Result(file, IssueCodes.ERR_FILE_INIT_ADDRESS, base + " line " + word.line
						+ ": '" + text + "' is an @address, which file() does not support: list the words in order");
			}
			BigInteger value;
			try {
				value = parse(text, dec);
			} catch (NumberFormatException e) {
				return new Result(file, IssueCodes.ERR_FILE_INIT_BAD_TOKEN, base + " line " + word.line
						+ ": bad token '" + text + "' (" + (dec ? "decimal number" : "hex digits") + " expected)");
			}

			String typeText = new TypePrinter().toString(element);
			if (dec) {
				// A decimal word is the value itself and must be in the element's range.
				BigInteger min = signed ? half.negate() : BigInteger.ZERO;
				BigInteger max = signed ? half.subtract(BigInteger.ONE) : modulus.subtract(BigInteger.ONE);
				if (value.compareTo(min) < 0 || value.compareTo(max) > 0) {
					return tooWide(file, base, word, typeText, bits);
				}
			} else {
				// A hex word is the element's bits: read as two's complement for a signed element.
				if (value.compareTo(modulus) >= 0) {
					return tooWide(file, base, word, typeText, bits);
				}
				if (signed && value.compareTo(half) >= 0) {
					value = value.subtract(modulus);
				}
			}
			values.add(value);
		}
		if (values.size() != declared) {
			return new Result(file, IssueCodes.ERR_FILE_INIT_COUNT, base + " has " + values.size()
					+ " entries, " + name + "[] declares " + declared);
		}
		return new Result(file, values);
	}

	private static Result tooWide(File file, String base, Word word, String typeText, int bits) {
		return new Result(file, IssueCodes.ERR_FILE_INIT_TOO_WIDE, base + " line " + word.line + ": value '"
				+ word.text + "' does not fit " + typeText + " (" + bits + " bits)");
	}

	private static BigInteger parse(String text, boolean dec) {
		if (dec) {
			if (!text.matches("-?[0-9]+")) {
				throw new NumberFormatException(text);
			}
			return new BigInteger(text);
		}
		// $readmemh allows `_` and x/z digits; only plain hex digits are loadable here
		String digits = text.replace("_", "");
		if (digits.isEmpty() || !digits.matches("[0-9a-fA-F]+")) {
			throw new NumberFormatException(text);
		}
		return new BigInteger(digits, 16);
	}

	private static List<Word> words(File file) throws IOException {
		String stamp = file.lastModified() + ":" + file.length();
		String key = file.getAbsolutePath();
		Parsed cached = CACHE.get(key);
		if (cached != null && cached.stamp.equals(stamp)) {
			return cached.words;
		}
		String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
		List<Word> words = new ArrayList<>();
		int line = 1;
		int i = 0;
		int n = text.length();
		while (i < n) {
			char c = text.charAt(i);
			if (c == '\n') {
				line++;
				i++;
			} else if (Character.isWhitespace(c)) {
				i++;
			} else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
				while (i < n && text.charAt(i) != '\n') {
					i++;
				}
			} else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
				i += 2;
				while (i < n && !(text.charAt(i) == '*' && i + 1 < n && text.charAt(i + 1) == '/')) {
					if (text.charAt(i) == '\n') {
						line++;
					}
					i++;
				}
				i += 2;
			} else {
				int start = i;
				while (i < n && !Character.isWhitespace(text.charAt(i))) {
					i++;
				}
				words.add(new Word(text.substring(start, i), line));
			}
		}
		if (CACHE.size() > 16) {
			CACHE.clear();
		}
		CACHE.put(key, new Parsed(stamp, words));
		return words;
	}
}
