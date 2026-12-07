/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.ide.server;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.neosyn.core.IProperties;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;
import com.neosyn.models.util.BuiltinPortTypeResolver;

/**
 * One constraints file per design root: a {@code create_clock} for each of its clock ports (#252 step 1, decision
 * 11-26). The period comes from {@code --clock-period <clock>=<ns>} or the {@code neosyn.cg.clockPeriods} setting;
 * a clock with no period gets {@value #DEFAULT_NS} ns and an {@code EDIT} line, so the file is never silently
 * wrong. {@code --target-vendor amd} writes {@code <Top>.xdc} (Vivado); every other vendor {@code <Top>.sdc} -- the
 * {@code create_clock} line is the same SDC command in both.
 *
 * <p>Step 2 (decision 11-26): every clock-domain crossing through a std synchronizer ({@code std.lib.SynchronizerFF},
 * {@code std.lib.SynchronizerMux}) or a dual-clock FIFO ({@code std.fifo.AsynchronousFIFO}) gets a
 * {@code set_max_delay -datapath_only} -- never {@code set_clock_groups}, which would also hide a crossing nobody
 * synchronized. The bound is the FASTER of the two clocks' periods: a synchronizer's first flop wants the route short
 * against the destination clock (it eats the metastability settling time), and a Gray pointer's bits must not skew
 * by more than one source period; the smaller period satisfies both. Each constraint starts at the source CLOCK and
 * ends on the std block's first destination flops, named by their path in the generated HDL
 * ({@code <instance>/.../<reg>_reg*}, the same in Verilog and VHDL, and kept by Vivado when it flattens the
 * hierarchy), so it covers exactly the crossing whatever drives it, and needs no source register name. The FIFO's
 * RAM read is constrained THROUGH the RAM's output pins, which exist whether Vivado maps it to LUTs, flops or a block
 * RAM (a block RAM has no fabric path between its two ports, so the constraint then simply covers no path). The
 * syntax ({@code get_cells -filter}, {@code -datapath_only}) is Vivado's: an {@code .sdc} (another vendor) lists the
 * same lines commented out, for the user to translate. A design with one clock, or no std crossing, is unchanged.
 */
public final class ClockConstraints {

    public static final double DEFAULT_NS = 10.0;

    static final String SYNC_FF = "std.lib.SynchronizerFF";
    static final String SYNC_MUX = "std.lib.SynchronizerMux";
    static final String ASYNC_FIFO = "std.fifo.AsynchronousFIFO";

    /** One crossing: a std block at {@code path} (instance names from the top, '/'-separated), between two TOP clocks. */
    public static final class Crossing {
        public final String path;
        public final String type;
        public final String from;
        public final String to;

        public Crossing(String path, String type, String from, String to) {
            this.path = path;
            this.type = type;
            this.from = from;
            this.to = to;
        }

        @Override
        public String toString() {
            return path + " (" + type + "): " + from + " -> " + to;
        }
    }

    private ClockConstraints() {
    }

    /** Parse {@code clock=ns}; a bad shape or a period that is not a positive number gives null. */
    public static Map.Entry<String, Double> parse(String spec) {
        int eq = spec == null ? -1 : spec.indexOf('=');
        if (eq <= 0 || eq == spec.length() - 1) {
            return null;
        }
        String name = spec.substring(0, eq).trim();
        double ns;
        try {
            ns = Double.parseDouble(spec.substring(eq + 1).trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (name.isEmpty() || !(ns > 0) || Double.isInfinite(ns)) {
            return null;
        }
        return new java.util.AbstractMap.SimpleImmutableEntry<>(name, ns);
    }

    /** The problem with a period map from the editor, or null when every entry is a positive number. */
    public static String invalid(Map<String, Double> periods) {
        if (periods == null) {
            return null;
        }
        for (Map.Entry<String, Double> e : periods.entrySet()) {
            Double ns = e.getValue();
            if (e.getKey() == null || e.getKey().trim().isEmpty() || ns == null || !(ns > 0) || ns.isInfinite()) {
                return "Invalid clock period " + e.getKey() + "=" + ns + " (expected <clock>=<ns>, a positive number of ns)";
            }
        }
        return null;
    }

    /** The clock port names of an entity, in declaration order (empty for a combinational one). */
    static List<String> clocksOf(Entity entity) {
        List<String> clocks = new ArrayList<>();
        if (entity.getProperties() != null && entity.getProperties().has(IProperties.PROP_CLOCKS)) {
            JsonArray array = entity.getProperties().getAsJsonArray(IProperties.PROP_CLOCKS);
            for (JsonElement e : array) {
                clocks.add(e.getAsString());
            }
        }
        return clocks;
    }

    /** The text of one constraints file. */
    public static String text(String topName, String fileName, List<String> clocks, Map<String, Double> periods) {
        return text(topName, fileName, clocks, periods, java.util.Collections.emptyList());
    }

    /** The text of one constraints file, with its clock-domain crossings (none = the step-1 text, byte for byte). */
    public static String text(String topName, String fileName, List<String> clocks, Map<String, Double> periods,
            List<Crossing> crossings) {
        StringBuilder b = new StringBuilder();
        b.append("# ").append(fileName).append(" -- timing constraints for ").append(topName)
                .append(", generated by Neosyn.\n");
        b.append("# Set a period with --clock-period <clock>=<ns> or the neosyn.cg.clockPeriods setting.\n");
        for (String clock : clocks) {
            Double ns = periods == null ? null : periods.get(clock);
            if (ns == null) {
                b.append("# EDIT: no period was given for ").append(clock).append("; ")
                        .append(format(DEFAULT_NS)).append(" ns (100 MHz) is a placeholder.\n");
                ns = DEFAULT_NS;
            }
            b.append("create_clock -name ").append(clock).append(" -period ").append(format(ns))
                    .append(" [get_ports ").append(clock).append("]\n");
        }
        if (crossings != null && !crossings.isEmpty()) {
            boolean xdc = fileName.endsWith(".xdc");
            b.append("\n# Clock-domain crossings through std synchronizers and dual-clock FIFOs: each crossing path is\n")
                    .append("# bounded by the faster clock's period, without clock skew (set_max_delay -datapath_only).\n");
            if (!xdc) {
                b.append("# Vivado syntax, commented out: get_cells -filter and -datapath_only differ per tool, so write\n")
                        .append("# the equivalent for yours.\n");
            }
            String c = xdc ? "" : "# ";
            for (Crossing x : crossings) {
                String ns = format(Math.min(period(periods, x.from), period(periods, x.to)));
                b.append("# ").append(x.path).append(" (").append(x.type).append("): ").append(x.from).append(" -> ")
                        .append(x.to).append('\n');
                String head = c + "set_max_delay -datapath_only -from [get_clocks " + x.from + "]";
                if (ASYNC_FIFO.equals(x.type)) {
                    // write pointer into the read domain, read pointer back into the write domain (Gray, one bit
                    // changes per clock), and the RAM read that the pointers protect
                    b.append(head).append(" -to ").append(cells(x.path + "/sync_wr_to_rd/meta_reg*")).append(' ')
                            .append(ns).append('\n');
                    b.append(c).append("set_max_delay -datapath_only -from [get_clocks ").append(x.to).append("] -to ")
                            .append(cells(x.path + "/sync_rd_to_wr/meta_reg*")).append(' ').append(ns).append('\n');
                    b.append(head).append(" -through ").append(outPins(x.path + "/ram/ram_reg*/*"))
                            .append(" -to [get_clocks ").append(x.to).append("] ").append(ns).append('\n');
                } else if (SYNC_MUX.equals(x.type)) {
                    // the toggle into its synchronizer, and the held value it then loads
                    b.append(head).append(" -to ").append(cells(x.path + "/sync/ff_reg*")).append(' ').append(ns)
                            .append('\n');
                    b.append(head).append(" -to ").append(cells(x.path + "/dout_reg*")).append(' ').append(ns)
                            .append('\n');
                } else {
                    b.append(head).append(" -to ").append(cells(x.path + "/ff_reg*")).append(' ').append(ns)
                            .append('\n');
                }
            }
        }
        return b.toString();
    }

    private static double period(Map<String, Double> periods, String clock) {
        Double ns = periods == null ? null : periods.get(clock);
        return ns == null ? DEFAULT_NS : ns;
    }

    /** Leaf cells by full hierarchical name: from this top, or from a wrapper that instantiates it. */
    private static String cells(String pattern) {
        return "[get_cells -hierarchical -filter {NAME =~ " + pattern + " || NAME =~ */" + pattern + "}]";
    }

    private static String outPins(String pattern) {
        return "[get_pins -hierarchical -filter {(NAME =~ " + pattern + " || NAME =~ */" + pattern
                + ") && DIRECTION == OUT}]";
    }

    /**
     * The crossings under {@code top}: every SynchronizerFF / SynchronizerMux / AsynchronousFIFO instance, at any
     * depth, whose din_clock and dout_clock come from two DIFFERENT clocks of the top. {@code lookup} gives a
     * network by name (null for a task or a built-in). Instance names are the C⏚ ones; the backends print them
     * unchanged unless a name is a keyword of the target language (then renamed, and not matched here).
     */
    public static List<Crossing> crossings(Entity top, Function<String, Entity> lookup) {
        List<Crossing> found = new ArrayList<>();
        if (top instanceof DPN) {
            Map<String, String> env = new LinkedHashMap<>();
            for (String clock : clocksOf(top)) {
                env.put(clock, clock);
            }
            walk((DPN) top, "", env, lookup, found, new LinkedHashSet<>());
        }
        return found;
    }

    private static void walk(DPN network, String prefix, Map<String, String> env, Function<String, Entity> lookup,
            List<Crossing> found, Set<String> stack) {
        if (!stack.add(network.getName())) {
            return; // a cycle cannot compile, but never loop on one
        }
        for (Instance instance : network.getInstances()) {
            String type = BuiltinPortTypeResolver.getEntityTypeFromInstance(instance);
            JsonObject map = instance.getProperties() == null ? null
                    : instance.getProperties().getAsJsonObject(IProperties.PROP_CLOCKS);
            if (type == null || map == null) {
                continue;
            }
            Map<String, String> inner = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : map.entrySet()) {
                if (e.getValue() != null && e.getValue().isJsonPrimitive()) {
                    String outer = e.getValue().getAsString();
                    inner.put(e.getKey(), env.getOrDefault(outer, outer));
                }
            }
            String path = prefix + instance.getName();
            if (SYNC_FF.equals(type) || SYNC_MUX.equals(type) || ASYNC_FIFO.equals(type)) {
                String from = inner.get("din_clock");
                String to = inner.get("dout_clock");
                if (from != null && to != null && !from.equals(to)) {
                    found.add(new Crossing(path, type, from, to));
                }
            } else {
                Entity child = lookup == null ? null : lookup.apply(type);
                if (child instanceof DPN) {
                    walk((DPN) child, path + "/", inner, lookup, found, stack);
                }
            }
        }
        stack.remove(network.getName());
    }

    static String format(double ns) {
        return String.format(Locale.ROOT, "%.3f", ns);
    }

    /**
     * Write {@code <genDir>/<package path>/<Top>.xdc|.sdc} for every design root that has a clock; returns the paths
     * written. A period for a clock no design root has goes into {@code warnings}.
     */
    static List<String> write(String genDir, String vendor, Iterable<Entity> designRoots, Map<String, Double> periods,
            List<String> warnings, Function<String, Entity> lookup) throws IOException {
        String ext = "amd".equals(vendor) ? "xdc" : "sdc";
        List<String> written = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Entity top : designRoots) {
            List<String> clocks = clocksOf(top);
            seen.addAll(clocks);
            if (clocks.isEmpty()) {
                continue;
            }
            String simple = top.getSimpleName();
            File file = new File(genDir, top.getName().replace('.', File.separatorChar) + "." + ext);
            file.getParentFile().mkdirs();
            Files.write(file.toPath(), text(top.getName(), simple + "." + ext, clocks, periods, crossings(top, lookup))
                    .getBytes(StandardCharsets.UTF_8));
            written.add(file.getPath());
        }
        if (periods != null) {
            Map<String, Double> unused = new LinkedHashMap<>(periods);
            unused.keySet().removeAll(seen);
            for (String clock : unused.keySet()) {
                String w = "--clock-period " + clock + ": no design top has a clock named " + clock
                        + (seen.isEmpty() ? "" : " (their clocks: " + String.join(", ", seen) + ")");
                warnings.add(w);
                Diagnostics.warning(w);
            }
        }
        return written;
    }
}
