/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.cg.tests;

import com.google.inject.AbstractModule;
import com.google.inject.name.Names;
import com.neosyn.core.ICodeGenerator;
import com.neosyn.core.IFileWriter;

/**
 * Test-specific Guice module that provides minimal bindings needed for tests.
 * This module doesn't depend on Eclipse Platform runtime components.
 */
public class TestNeosynModule extends AbstractModule {

	public static final String VERILOG = "Verilog";

	@Override
	protected void configure() {
		// Bind file writer to test implementation
		bind(IFileWriter.class).to(TestFileWriter.class);

		// Bind the open-source Verilog generator (the only backend in this repo).
		try {
			Class<?> verilogGen =
					Class.forName("com.neosyn.neosynide.internal.generators.verilog.VerilogCodeGenerator");
			bind(ICodeGenerator.class).annotatedWith(Names.named(VERILOG))
					.to(verilogGen.asSubclass(ICodeGenerator.class));
		} catch (ClassNotFoundException ignored) {
			// Generator not available in test environment
		}
	}

	/**
	 * Simple file writer implementation for tests.
	 */
	public static class TestFileWriter implements IFileWriter {
		/** Temp dirs created by this JVM: deleted by a shutdown hook, nothing is left in /tmp. */
		private static final java.util.List<java.nio.file.Path> CREATED =
				new java.util.concurrent.CopyOnWriteArrayList<>();

		static {
			Runtime.getRuntime().addShutdownHook(new Thread(() -> {
				// -Dneosyn.test.keepTmp=true keeps them for debugging
				if (Boolean.getBoolean("neosyn.test.keepTmp")) {
					CREATED.forEach(d -> System.err.println("kept test output dir: " + d));
					return;
				}
				CREATED.forEach(TestFileWriter::deleteTree);
			}, "neosyn-test-tmp-cleanup"));
		}

		private java.nio.file.Path outputFolder;

		/** Creates a writer; the temp folder is made on first use. */
		public TestFileWriter() {
			// the temp dir is created on first use, so a writer that is redirected by
			// setOutputFolder or never written to leaves nothing behind
		}

		private java.nio.file.Path folder() {
			if (outputFolder == null) {
				try {
					outputFolder = java.nio.file.Files.createTempDirectory("neosyn-test");
					CREATED.add(outputFolder);
				} catch (java.io.IOException e) {
					outputFolder = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "neosyn-test");
				}
			}
			return outputFolder;
		}

		private static void deleteTree(java.nio.file.Path dir) {
			try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(dir)) {
				walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> {
					try {
						java.nio.file.Files.deleteIfExists(f);
					} catch (java.io.IOException ignored) {
						// Ignore
					}
				});
			} catch (java.io.IOException | java.io.UncheckedIOException ignored) {
				// already gone
			}
		}

		@Override
		public boolean exists(String fileName) {
			return java.nio.file.Files.exists(folder().resolve(fileName));
		}

		@Override
		public String getAbsolutePath(String fileName) {
			return folder().resolve(fileName).toAbsolutePath().toString().replace('\\', '/');
		}

		@Override
		public void remove(String fileName) {
			try {
				java.nio.file.Files.deleteIfExists(folder().resolve(fileName));
			} catch (java.io.IOException ignored) {
				// Ignore
			}
		}

		@Override
		public void setOutputFolder(String folder) {
			this.outputFolder = java.nio.file.Path.of(folder);
			try {
				java.nio.file.Files.createDirectories(this.outputFolder);
			} catch (java.io.IOException ignored) {
				// Ignore
			}
		}

		@Override
		public void write(String fileName, CharSequence contents) {
			try {
				java.nio.file.Path file = folder().resolve(fileName);
				java.nio.file.Files.createDirectories(file.getParent());
				java.nio.file.Files.writeString(file, contents);
			} catch (java.io.IOException e) {
				throw new RuntimeException("Failed to write test file: " + fileName, e);
			}
		}

		@Override
		public void write(String fileName, java.io.InputStream source) {
			try {
				java.nio.file.Path file = folder().resolve(fileName);
				java.nio.file.Files.createDirectories(file.getParent());
				java.nio.file.Files.copy(source, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			} catch (java.io.IOException e) {
				throw new RuntimeException("Failed to write test file: " + fileName, e);
			}
		}
	}
}
