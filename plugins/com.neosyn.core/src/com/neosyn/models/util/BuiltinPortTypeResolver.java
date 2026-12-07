/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */

package com.neosyn.models.util;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;

import com.neosyn.models.dpn.Argument;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.dpn.Port;
import com.neosyn.models.ir.ExprInt;
import com.neosyn.models.ir.IrFactory;
import com.neosyn.models.ir.Type;
import com.neosyn.models.ir.TypeInt;
import com.neosyn.models.ir.Var;
import com.neosyn.models.ir.impl.IrResourceFactoryImpl;

/**
 * SINGLE SOURCE OF TRUTH for resolving built-in entity port types.
 *
 * <h2>Background</h2>
 * Built-in entities like {@code std.mem.SinglePortRAM} have parameterized port widths:
 * <ul>
 *   <li>{@code address} port width = ceil(log2(size)) bits</li>
 *   <li>{@code data} and {@code q} port widths = width bits</li>
 * </ul>
 *
 * When the IR is loaded from classpath, the port type has {@code size=-1} as a
 * placeholder. This class resolves the actual width based on instance arguments.
 *
 * <h2>Usage</h2>
 * <pre>
 * // During instantiation:
 * Type resolvedType = BuiltinPortTypeResolver.resolvePortType(
 *     "std.mem.SinglePortRAM", "address", sizeArg, widthArg);
 *
 * // Or with instance arguments directly:
 * Type resolvedType = BuiltinPortTypeResolver.resolvePortType(
 *     instance, port);
 * </pre>
 *
 * <h2>Supported Built-in Entities</h2>
 * <ul>
 *   <li>std.mem.SinglePortRAM - address, data, q ports</li>
 *   <li>std.mem.DualPortRAM - addressA/B, dataA/B, qA/B ports</li>
 *   <li>std.mem.PseudoDualPortRAM - same as DualPortRAM</li>
 *   <li>std.fifo.SynchronousFIFO - din, dout, full, empty, etc.</li>
 *   <li>std.fifo.AsynchronousFIFO - same as SynchronousFIFO</li>
 *   <li>std.lib.SynchronizerMux / SynchronizerFF / MuxDDR / DemuxDDR - din, dout, rising, falling</li>
 *   <li>std.math.Multiply - a, b (width), p (pwidth = 2 * width); std.math.Divide - a, b, q (width)</li>
 * </ul>
 */
public final class BuiltinPortTypeResolver {

	/** Known built-in entity prefixes */
	private static final String[] BUILTIN_PREFIXES = {
		"std.mem.",
		"std.fifo.",
		"std.lib.",
		"std.math."
	};

	/** Thread-safe cache for loaded built-in entities */
	private static final Map<String, Entity> entityCache = new HashMap<>();

	// Private constructor - utility class
	private BuiltinPortTypeResolver() {
	}

	/**
	 * Checks if a type name is a built-in entity type.
	 *
	 * @param typeName the fully qualified type name (e.g., "std.mem.SinglePortRAM")
	 * @return true if this is a built-in entity type
	 */
	public static boolean isBuiltinType(String typeName) {
		if (typeName == null) {
			return false;
		}
		for (String prefix : BUILTIN_PREFIXES) {
			if (typeName.startsWith(prefix)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Extracts the simple name from a fully qualified type name.
	 *
	 * @param typeName e.g., "std.mem.SinglePortRAM"
	 * @return e.g., "SinglePortRAM"
	 */
	public static String getSimpleName(String typeName) {
		if (typeName == null) {
			return null;
		}
		int lastDot = typeName.lastIndexOf('.');
		return lastDot >= 0 ? typeName.substring(lastDot + 1) : typeName;
	}

	/**
	 * Resolves the port type for a built-in entity instance.
	 * Extracts size and width arguments from the instance and computes the actual port width.
	 *
	 * @param instance the built-in entity instance with arguments
	 * @param port the port whose type needs resolving
	 * @return a Type with resolved width, or the original port type if not resolvable
	 */
	public static Type resolvePortType(Instance instance, Port port) {
		if (port == null || port.getType() == null) {
			return null;
		}

		// Extract size and width arguments from instance
		int size = getArgumentValue(instance, "size", -1);
		int width = getArgumentValue(instance, "width", -1);
		// the derived constants a design may also set explicitly (Mem/Fifo `depth`, Multiply `pwidth`)
		int depth = getExplicitProperty(instance, "depth");
		int pwidth = getExplicitProperty(instance, "pwidth");

		// Get entity type from instance properties or entity name
		String entityType = getEntityTypeFromInstance(instance);

		return resolvePortType(entityType, port.getName(), port.getType(), size, width, depth, pwidth);
	}

	/**
	 * TRAPS T316: the width of a built-in instance's port when it is KNOWN, or -1 when it cannot be told
	 * (a built-in this class does not model, a RAM/FIFO/DDR instance without the `width:`/`size:` its
	 * declaration requires, a port whose name did not resolve). A known width is what the generated HDL
	 * and Fast Sim give that port: the instance's arguments through the std library's own formulas
	 * (Math.cg / Mem.cg / Fifo.cg / Lib.cg), or, for an argument left out, the declared default that the
	 * built-in IR bakes on the port (Multiply 32/64, Divide 32, SynchronizerMux 16). A bool port is 1.
	 * The network checker compares this against the other end of a connection; -1 means "do not judge".
	 */
	public static int knownPortWidth(Instance instance, Port port) {
		if (port == null || port.getName() == null || port.getType() == null) {
			return -1;
		}
		Type type = port.getType();
		if (!(type instanceof TypeInt)) {
			int size = com.neosyn.models.ir.util.TypeUtil.getSize(type);
			return size > 0 ? size : -1;
		}
		String entityType = getEntityTypeFromInstance(instance);
		String simpleName = getSimpleName(entityType);
		if (!isBuiltinType(entityType) || simpleName == null) {
			return -1;
		}
		int size = getArgumentValue(instance, "size", -1);
		int width = getArgumentValue(instance, "width", -1);
		int depth = getExplicitProperty(instance, "depth");
		int pwidth = getExplicitProperty(instance, "pwidth");
		int baked = ((TypeInt) type).getSize();
		switch (simpleName) {
		case "Multiply":
		case "Divide":
		case "SynchronizerMux":
			// a declared default exists, and the IR bakes it: no argument = that default
			if (width <= 0 && pwidth <= 0) {
				return baked > 0 ? baked : -1;
			}
			break;
		default:
			break;
		}
		int resolved = resolvePortWidth(entityType, port.getName(), size, width, depth, pwidth);
		return resolved > 0 ? resolved : -1;
	}

	/**
	 * Resolves the port type given explicit parameters.
	 *
	 * @param entityType the entity type (e.g., "std.mem.SinglePortRAM")
	 * @param portName the port name (e.g., "address", "data", "q")
	 * @param originalType the original port type (may have size=-1)
	 * @param size the 'size' argument value (memory depth)
	 * @param width the 'width' argument value (data width in bits)
	 * @return a Type with resolved width, or the original type if not resolvable
	 */
	public static Type resolvePortType(String entityType, String portName, Type originalType, int size, int width) {
		return resolvePortType(entityType, portName, originalType, size, width, -1, -1);
	}

	/**
	 * As {@link #resolvePortType(String, String, Type, int, int)}, with the derived constants a design may
	 * set explicitly: {@code depth} (a RAM's address width) and {@code pwidth} (a Multiply's product);
	 * -1 = not set, derived from size / width as the std library declares it.
	 */
	public static Type resolvePortType(String entityType, String portName, Type originalType, int size, int width,
			int depth, int pwidth) {
		// Only resolve if the type is a parameterized int (size=-1)
		if (!(originalType instanceof TypeInt)) {
			return originalType;
		}

		TypeInt typeInt = (TypeInt) originalType;

		// Calculate the actual port width implied by the instance's arguments.
		int resolvedWidth = resolvePortWidth(entityType, portName, size, width, depth, pwidth);

		// A known width-parameterized port WITH concrete instance arguments wins
		// over any size already on the port. Some built-ins (SynchronizerMux/FF)
		// bake their DEFAULT const width (e.g. 16) onto the port instead of the
		// -1 placeholder that RAMs/FIFOs use; without this, an instance's
		// `width: 3` was ignored and the connection wire came out 16 bits wide
		// (iverilog: "expects 3 bits, got 16 — padding 13 high bits").
		boolean haveArgs = width > 0 || size > 0 || depth > 0 || pwidth > 0;
		if (resolvedWidth > 0 && haveArgs) {
			TypeInt resolvedType = IrFactory.eINSTANCE.createTypeInt();
			resolvedType.setSize(resolvedWidth);
			resolvedType.setSigned(typeInt.isSigned());
			return resolvedType;
		}

		if (typeInt.getSize() != -1) {
			// Valid baked size and no usable args (e.g. instance relies on the
			// default width) — keep it.
			return originalType;
		}

		// size == -1 placeholder but nothing to resolve from: return as-is
		// (downstream guards handle the invalid width).
		return originalType;
	}

	/**
	 * Creates a new Port with resolved type.
	 * This is a convenience method that creates a copy of the port with the resolved type.
	 *
	 * @param instance the built-in entity instance
	 * @param port the port to resolve
	 * @return a new Port with resolved type, or the original port if not resolvable
	 */
	public static Port createResolvedPort(Instance instance, Port port) {
		Type resolvedType = resolvePortType(instance, port);

		// If type didn't change, return original
		if (resolvedType == port.getType()) {
			return port;
		}

		// Create a new port with resolved type
		Port resolvedPort = DpnFactory.eINSTANCE.createPort();
		resolvedPort.setName(port.getName());
		resolvedPort.setType(resolvedType);
		resolvedPort.setInterface(port.getInterface());
		return resolvedPort;
	}

	/**
	 * Resolves the port width for a specific built-in entity port.
	 *
	 * @param entityType the entity type (e.g., "std.mem.SinglePortRAM")
	 * @param portName the port name (e.g., "address", "data", "q")
	 * @param size the 'size' argument (memory depth)
	 * @param width the 'width' argument (data width in bits)
	 * @return the resolved width in bits, or 0 if unknown
	 */
	public static int resolvePortWidth(String entityType, String portName, int size, int width) {
		return resolvePortWidth(entityType, portName, size, width, -1, -1);
	}

	/**
	 * As {@link #resolvePortWidth(String, String, int, int)}, with an explicit {@code depth} (address
	 * width of a RAM) and {@code pwidth} (product width of a Multiply); -1 = derive it as the std
	 * library declares: {@code depth = sizeof(size - 1)}, {@code pwidth = width * 2}.
	 */
	public static int resolvePortWidth(String entityType, String portName, int size, int width, int depthArg,
			int pwidthArg) {
		if (entityType == null || portName == null) {
			return 0;
		}

		String simpleName = getSimpleName(entityType);
		int depth = depthArg > 0 ? depthArg : size > 0 ? ceilLog2(size) : 0;

		switch (simpleName) {
		case "SinglePortRAM":
		case "DualPortRAM":
		case "PseudoDualPortRAM":
			// The port names here must match the built-in Verilog/VHDL modules EXACTLY. The
			// camelCase spellings below never matched anything: DualPortRAM declares
			// address_a/data_a/q_a (and _b), and PseudoDualPortRAM declares rd_address/wr_address.
			// Because an unmatched name resolves to 0, both dual-port RAMs silently fell back to
			// the placeholder 32-bit port type — benign at width <= 32 (an over-wide wire, which
			// iverilog reports as "Pruning N high bits"), but a SILENT TRUNCATION of real data at
			// width > 32. That is bug #16, which d69e41f only ever fixed for SinglePortRAM, whose
			// address/data/q names happen to match. The camelCase entries are kept in case some
			// other backend spells them that way.
			switch (portName) {
			case "address":
			case "address_a":
			case "address_b":
			case "rd_address":
			case "wr_address":
			case "addressA":
			case "addressB":
				return depth;
			case "data":
			case "data_a":
			case "data_b":
			case "dataA":
			case "dataB":
			case "q":
			case "q_a":
			case "q_b":
			case "qA":
			case "qB":
				return width;
			case "data_valid":
			case "data_a_valid":
			case "data_b_valid":
			case "write_enable":
			case "clock_enable":
				return 1;
			}
			break;

		case "SynchronousFIFO":
		case "AsynchronousFIFO":
			switch (portName) {
			case "din":
			case "dout":
				return width;
			case "full":
			case "empty":
			case "almost_full":
			case "almost_empty":
			case "read":
			case "write":
			case "valid":
				return 1;
			}
			break;

		case "SynchronizerMux":
		case "SynchronizerFF":
			switch (portName) {
			case "din":
			case "dout":
				return width > 0 ? width : 1;
			}
			break;

		case "Multiply":
			// std.math.Multiply (Math.cg): in int<width> a, b; out int<pwidth> p; pwidth = width * 2.
			// The IR bakes 32/32/64, so `width: 16` used to keep a 64-bit p (TRAPS T316).
			switch (portName) {
			case "a":
			case "b":
				return width > 0 ? width : 0;
			case "p":
				return pwidthArg > 0 ? pwidthArg : width > 0 ? 2 * width : 0;
			}
			break;

		case "Divide":
			// std.math.Divide (Math.cg): in int<width> a, b; out int<width> q.
			switch (portName) {
			case "a":
			case "b":
			case "q":
				return width > 0 ? width : 0;
			}
			break;

		case "MuxDDR":
		case "DemuxDDR":
			switch (portName) {
			case "din":
			case "dout":
			case "rising":
			case "falling":
				return width > 0 ? width : 1;
			}
			break;
		}

		return 0;
	}

	/**
	 * Gets an integer argument value from an instance.
	 *
	 * @param instance the instance
	 * @param argName the argument name ("size" or "width")
	 * @param defaultValue the default if not found
	 * @return the argument value or default
	 */
	public static int getArgumentValue(Instance instance, String argName, int defaultValue) {
		if (instance == null) {
			return defaultValue;
		}

		// Built-in instances carry their args as JSON properties
		// (e.g. `new std.lib.SynchronizerMux({width: 3})`), NOT as IR Arguments.
		// Check there first so a width/size override is actually honoured.
		com.google.gson.JsonObject props = instance.getProperties();
		if (props != null && props.has(argName)) {
			try {
				return props.get(argName).getAsInt();
			} catch (NumberFormatException | UnsupportedOperationException | IllegalStateException e) {
				// non-numeric property — fall through to the argument paths
			}
		}

		// First try using instance.getArgument() if available
		Argument arg = instance.getArgument(argName);
		if (arg != null && arg.getValue() instanceof ExprInt) {
			return ((ExprInt) arg.getValue()).getValue().intValue();
		}

		// Fall back to iterating over arguments
		for (Argument argument : instance.getArguments()) {
			Var variable = argument.getVariable();
			if (variable != null && argName.equals(variable.getName())) {
				if (argument.getValue() instanceof ExprInt) {
					return ((ExprInt) argument.getValue()).getValue().intValue();
				}
			}
		}

		return defaultValue;
	}

	/**
	 * A derived constant ({@code depth}, {@code pwidth}) as the DESIGN wrote it in the instance's
	 * properties, or -1. Read from the properties only, never the IR Arguments: an Argument for a
	 * derived constant can carry its default evaluated with the DEFAULT width (a Multiply of width 16
	 * came back with pwidth 64), while the HDL printers and Fast Sim derive it from the instance's own
	 * width unless the design set it (TRAPS T316).
	 */
	public static int getExplicitProperty(Instance instance, String name) {
		com.google.gson.JsonObject props = instance == null ? null : instance.getProperties();
		if (props != null && props.has(name)) {
			try {
				return props.get(name).getAsInt();
			} catch (NumberFormatException | UnsupportedOperationException | IllegalStateException e) {
				return -1;
			}
		}
		return -1;
	}

	/**
	 * Gets the entity type from an instance.
	 * First checks the 'entityType' property, then falls back to the entity name.
	 *
	 * @param instance the instance
	 * @return the entity type string, or null if not determinable
	 */
	public static String getEntityTypeFromInstance(Instance instance) {
		if (instance == null) {
			return null;
		}

		// Check properties first (for built-in entities)
		com.google.gson.JsonObject props = instance.getProperties();
		if (props != null && props.has("entityType")) {
			return props.get("entityType").getAsString();
		}

		// Fall back to entity name
		if (instance.getEntity() != null && !instance.getEntity().eIsProxy()) {
			return instance.getEntity().getName();
		}

		return null;
	}

	/**
	 * Computes ceiling of log base 2.
	 *
	 * @param n the value (typically memory depth)
	 * @return ceil(log2(n)), minimum 1
	 */
	public static int ceilLog2(int n) {
		if (n <= 1) {
			return 1;
		}
		return 32 - Integer.numberOfLeadingZeros(n - 1);
	}

	// =========================================================================
	// BUILT-IN ENTITY LOADING
	// Single source of truth for loading built-in entities from classpath
	// =========================================================================

	/**
	 * Loads a built-in entity from the classpath with caching.
	 * This is the SINGLE SOURCE OF TRUTH for loading built-in entities.
	 *
	 * <p>Built-in entities are shipped as pre-compiled IR files in the
	 * {@code builtin-ir/} directory inside the JAR.</p>
	 *
	 * @param typeName fully qualified entity name (e.g., "std.mem.SinglePortRAM")
	 * @return the loaded entity, or null if not found
	 */
	public static Entity loadBuiltinEntity(String typeName) {
		if (typeName == null || !isBuiltinType(typeName)) {
			return null;
		}

		// Check cache first (thread-safe read)
		synchronized (entityCache) {
			Entity cached = entityCache.get(typeName);
			if (cached != null) {
				return cached;
			}
		}

		// Load from classpath
		Entity entity = loadFromClasspath(typeName);

		// Cache the result (even null to avoid repeated load attempts)
		if (entity != null) {
			synchronized (entityCache) {
				entityCache.put(typeName, entity);
			}
		}

		return entity;
	}

	/**
	 * Gets an entity for an instance, loading from classpath if necessary.
	 * Returns the instance's entity if valid, otherwise loads from entityType property.
	 *
	 * @param instance the instance to get entity for
	 * @return the entity, or null if not resolvable
	 */
	public static Entity getEntityForInstance(Instance instance) {
		if (instance == null) {
			return null;
		}

		// Try the instance's entity first
		Entity entity = instance.getEntity();
		if (entity != null && !entity.eIsProxy() && entity.getName() != null) {
			return entity;
		}

		// Fall back to loading from entityType property
		String entityType = getEntityTypeFromInstance(instance);
		if (entityType != null && isBuiltinType(entityType)) {
			return loadBuiltinEntity(entityType);
		}

		return null;
	}

	/**
	 * Clears the entity cache. Call this when starting a new compilation session.
	 */
	public static void clearCache() {
		synchronized (entityCache) {
			entityCache.clear();
		}
	}

	/**
	 * Loads a built-in entity IR from classpath (no caching).
	 */
	private static Entity loadFromClasspath(String typeName) {
		// Convert entity name to classpath resource path
		// e.g., "std.mem.SinglePortRAM" -> "builtin-ir/std/mem/SinglePortRAM.ir"
		String resourcePath = "builtin-ir/" + typeName.replace('.', '/') + ".ir";

		InputStream is = BuiltinPortTypeResolver.class.getClassLoader().getResourceAsStream(resourcePath);
		if (is == null) {
			return null;
		}

		try {
			ResourceSet resourceSet = new ResourceSetImpl();
			resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap()
				.put("ir", new IrResourceFactoryImpl());

			URI uri = URI.createURI("classpath:/" + resourcePath);
			Resource resource = resourceSet.createResource(uri);
			resource.load(is, null);

			if (!resource.getContents().isEmpty()) {
				Object obj = resource.getContents().get(0);
				if (obj instanceof Entity) {
					Entity entity = (Entity) obj;
					// Ensure properties is not null (IR files may not serialize empty properties)
					if (entity.getProperties() == null) {
						entity.setProperties(new com.google.gson.JsonObject());
					}
					return entity;
				}
			}
		} catch (IOException e) {
			// Silently fail - caller should handle null return
		} finally {
			try {
				is.close();
			} catch (IOException e) {
				// Ignore close errors
			}
		}

		return null;
	}
}
