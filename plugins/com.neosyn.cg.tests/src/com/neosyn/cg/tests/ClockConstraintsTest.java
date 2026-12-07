/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Copyright (c) Neosyn. C⏚ ("C-Ground") is the open-source continuation
 * of the Synflow Cx toolchain, originally developed by Synflow.
 */
package com.neosyn.cg.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.neosyn.cg.ide.server.ClockConstraints;
import com.neosyn.cg.ide.server.ClockConstraints.Crossing;
import com.neosyn.models.dpn.DPN;
import com.neosyn.models.dpn.DpnFactory;
import com.neosyn.models.dpn.Entity;
import com.neosyn.models.dpn.Instance;

/**
 * #252 step 1: {@code --clock-period <clock>=<ns>} and the create_clock text. End to end (the file beside the
 * design top, xdc for amd, the warning for an unknown clock, no file for a testbench) is in tools/qa/regress.sh,
 * the clk*: rows. Step 2 (the set_max_delay -datapath_only per std crossing): the crossing walk on hand-built networks
 * and its text; tools/qa/repro/252 has the same shapes as a .cg file plus the Vivado check.
 */
public class ClockConstraintsTest {

    @Test
    public void parsesClockEqualsNs() {
        Map.Entry<String, Double> e = ClockConstraints.parse("clk_25M=40");
        assertEquals("clk_25M", e.getKey());
        assertEquals(40.0, e.getValue(), 0);
        assertEquals(6.667, ClockConstraints.parse(" clock = 6.667 ").getValue(), 1e-9);
    }

    @Test
    public void refusesWhatIsNotAPositivePeriod() {
        for (String bad : Arrays.asList(null, "", "clock", "clock=", "=8", "clock=abc", "clock=0", "clock=-2",
                "clock=Infinity", "clock=NaN")) {
            assertNull(bad, ClockConstraints.parse(bad));
        }
    }

    @Test
    public void givenPeriodHasNoEditLine() {
        Map<String, Double> periods = new LinkedHashMap<>();
        periods.put("clock", 8.0);
        String text = ClockConstraints.text("probe.P", "P.sdc", Arrays.asList("clock"), periods);
        assertTrue(text, text.contains("create_clock -name clock -period 8.000 [get_ports clock]\n"));
        assertFalse(text, text.contains("EDIT"));
    }

    @Test
    public void missingPeriodIsTenNsMarkedEdit() {
        Map<String, Double> periods = new LinkedHashMap<>();
        periods.put("rd_clock", 5.0);
        String text = ClockConstraints.text("probe.P", "P.xdc", Arrays.asList("rd_clock", "wr_clock"), periods);
        assertTrue(text, text.contains("create_clock -name rd_clock -period 5.000 [get_ports rd_clock]\n"));
        assertTrue(text, text.contains("# EDIT: no period was given for wr_clock; 10.000 ns (100 MHz) is a placeholder.\n"
                + "create_clock -name wr_clock -period 10.000 [get_ports wr_clock]\n"));
        assertFalse(text, text.contains("EDIT: no period was given for rd_clock"));
    }

    @Test
    public void editorSettingIsChecked() {
        Map<String, Double> periods = new LinkedHashMap<>();
        periods.put("clock", 8.0);
        assertNull(ClockConstraints.invalid(periods));
        assertNull(ClockConstraints.invalid(null));
        periods.put("clk2", -1.0);
        assertTrue(ClockConstraints.invalid(periods).startsWith("Invalid clock period clk2"));
    }

    // ---- step 2: clock-domain crossings ----

    private static DPN network(String name, String... clocks) {
        DPN dpn = DpnFactory.eINSTANCE.createDPN();
        dpn.setName(name);
        JsonObject props = new JsonObject();
        JsonArray array = new JsonArray();
        for (String c : clocks) {
            array.add(c);
        }
        props.add("clocks", array);
        dpn.setProperties(props);
        return dpn;
    }

    /** An instance of {@code type} whose clock ports map to the parent's clocks: {@code port, parentClock, ...}. */
    private static Instance instance(DPN parent, String name, String type, String... clockMap) {
        Instance inst = DpnFactory.eINSTANCE.createInstance();
        inst.setName(name);
        JsonObject props = new JsonObject();
        props.addProperty("entityType", type);
        JsonObject clocks = new JsonObject();
        for (int i = 0; i < clockMap.length; i += 2) {
            clocks.addProperty(clockMap[i], clockMap[i + 1]);
        }
        props.add("clocks", clocks);
        inst.setProperties(props);
        parent.getInstances().add(inst);
        return inst;
    }

    private static Map<String, Double> periods(Object... kv) {
        Map<String, Double> periods = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            periods.put((String) kv[i], ((Number) kv[i + 1]).doubleValue());
        }
        return periods;
    }

    @Test
    public void synchronizerInsideASubNetworkFollowsTheRenamedClocks() {
        // Flag { clocks: [ci, co]; flag = SynchronizerFF(din_clock: ci, dout_clock: co) }, instantiated as
        // fl = Flag(ci: slow, co: fast): the crossing is slow -> fast at fl/flag.
        DPN flag = network("p.Flag", "ci", "co");
        instance(flag, "flag", "std.lib.SynchronizerFF", "din_clock", "ci", "dout_clock", "co");
        DPN top = network("p.Top", "fast", "slow");
        instance(top, "fl", "p.Flag", "ci", "slow", "co", "fast");
        Map<String, Entity> byName = new HashMap<>();
        byName.put(flag.getName(), flag);

        List<Crossing> found = ClockConstraints.crossings(top, byName::get);
        assertEquals(1, found.size());
        assertEquals("fl/flag (std.lib.SynchronizerFF): slow -> fast", found.get(0).toString());

        String text = ClockConstraints.text(top.getName(), "Top.xdc", Arrays.asList("fast", "slow"),
                periods("fast", 5, "slow", 20), found);
        assertTrue(text, text.contains("# fl/flag (std.lib.SynchronizerFF): slow -> fast\n"
                + "set_max_delay -datapath_only -from [get_clocks slow] -to [get_cells -hierarchical -filter"
                + " {NAME =~ fl/flag/ff_reg* || NAME =~ */fl/flag/ff_reg*}] 5.000\n"));
        assertFalse(text, text.contains("set_clock_groups"));
    }

    @Test
    public void synchronizerMuxConstrainsTheToggleAndTheHeldValue() {
        DPN top = network("p.Top", "MDC", "clock_MAC_Rx");
        instance(top, "sync_mux_Rx", "std.lib.SynchronizerMux", "din_clock", "MDC", "dout_clock", "clock_MAC_Rx");
        String text = ClockConstraints.text(top.getName(), "Top.xdc", Arrays.asList("MDC", "clock_MAC_Rx"),
                periods("MDC", 400, "clock_MAC_Rx", 8), ClockConstraints.crossings(top, n -> null));
        assertTrue(text, text.contains("set_max_delay -datapath_only -from [get_clocks MDC] -to [get_cells -hierarchical"
                + " -filter {NAME =~ sync_mux_Rx/sync/ff_reg* || NAME =~ */sync_mux_Rx/sync/ff_reg*}] 8.000\n"));
        assertTrue(text, text.contains("set_max_delay -datapath_only -from [get_clocks MDC] -to [get_cells -hierarchical"
                + " -filter {NAME =~ sync_mux_Rx/dout_reg* || NAME =~ */sync_mux_Rx/dout_reg*}] 8.000\n"));
    }

    @Test
    public void dualClockFifoConstrainsBothGrayPointersAndTheRamRead() {
        DPN top = network("p.Top", "wclk", "rclk");
        instance(top, "fifo", "std.fifo.AsynchronousFIFO", "din_clock", "wclk", "dout_clock", "rclk");
        List<Crossing> found = ClockConstraints.crossings(top, n -> null);
        assertEquals(1, found.size());
        // no period for rclk: the 10 ns placeholder counts, the faster (wclk, 4 ns) wins
        String text = ClockConstraints.text(top.getName(), "Top.xdc", Arrays.asList("wclk", "rclk"),
                periods("wclk", 4), found);
        assertTrue(text, text.contains("set_max_delay -datapath_only -from [get_clocks wclk] -to [get_cells -hierarchical"
                + " -filter {NAME =~ fifo/sync_wr_to_rd/meta_reg* || NAME =~ */fifo/sync_wr_to_rd/meta_reg*}] 4.000\n"));
        assertTrue(text, text.contains("set_max_delay -datapath_only -from [get_clocks rclk] -to [get_cells -hierarchical"
                + " -filter {NAME =~ fifo/sync_rd_to_wr/meta_reg* || NAME =~ */fifo/sync_rd_to_wr/meta_reg*}] 4.000\n"));
        assertTrue(text, text.contains("set_max_delay -datapath_only -from [get_clocks wclk] -through [get_pins"
                + " -hierarchical -filter {(NAME =~ fifo/ram/ram_reg*/* || NAME =~ */fifo/ram/ram_reg*/*) && DIRECTION == OUT}]"
                + " -to [get_clocks rclk] 4.000\n"));
        // an .sdc (not Vivado) lists the same lines, commented out
        String sdc = ClockConstraints.text(top.getName(), "Top.sdc", Arrays.asList("wclk", "rclk"), periods("wclk", 4),
                found);
        assertTrue(sdc, sdc.contains("\n# set_max_delay -datapath_only -from [get_clocks wclk] -to [get_cells"));
        assertFalse(sdc, sdc.contains("\nset_max_delay"));
    }

    @Test
    public void oneClockOrNoStdCrossingLeavesTheFileUnchanged() {
        // a FIFO and a synchronizer whose two clocks are the SAME top clock are not crossings
        DPN cross = network("p.Cross", "ci", "co");
        instance(cross, "fifo", "std.fifo.AsynchronousFIFO", "din_clock", "ci", "dout_clock", "co");
        DPN top = network("p.Top", "clock");
        instance(top, "same", "p.Cross", "ci", "clock", "co", "clock");
        instance(top, "ff", "std.lib.SynchronizerFF", "din_clock", "clock", "dout_clock", "clock");
        instance(top, "work", "p.Task", "clock", "clock");
        Map<String, Entity> byName = new HashMap<>();
        byName.put(cross.getName(), cross);
        List<Crossing> found = ClockConstraints.crossings(top, byName::get);
        assertTrue(found.toString(), found.isEmpty());

        Map<String, Double> periods = periods("clock", 8);
        String step1 = ClockConstraints.text(top.getName(), "Top.xdc", Arrays.asList("clock"), periods);
        assertEquals(step1, ClockConstraints.text(top.getName(), "Top.xdc", Arrays.asList("clock"), periods, found));
        assertEquals(step1, ClockConstraints.text(top.getName(), "Top.xdc", Arrays.asList("clock"), periods,
                Collections.emptyList()));
        assertFalse(step1, step1.contains("set_max_delay"));
        // a task top (not a network) has no crossing
        assertTrue(ClockConstraints.crossings(DpnFactory.eINSTANCE.createActor(), byName::get).isEmpty());
    }
}
