// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: alexforencich uart_rx (original, verilog-uart@1b867e5)
// vs AxisUartRx (Verilog generated from AxisUartRx.cg). Same inputs every cycle;
// tdata, tvalid, busy, overrun_error and frame_error compared every cycle
// (cycle-exact) from the first cycle after reset release. All of the original's
// outputs reset to 0, like the port's, so no cycle needs to be skipped.
`timescale 1ns/1ps
`default_nettype none
module tb;
    reg clk = 0;
    always #5 clk = ~clk;
    reg rst = 1;
    reg rxd = 1;
    reg tready = 1;
    reg [15:0] prescale = 1;
    wire [7:0] o_tdata, p_tdata;
    wire o_tvalid, o_busy, o_ovr, o_ferr, p_tvalid, p_busy, p_ovr, p_ferr;

    uart_rx #(.DATA_WIDTH(8)) orig (.clk(clk), .rst(rst), .m_axis_tdata(o_tdata), .m_axis_tvalid(o_tvalid),
        .m_axis_tready(tready), .rxd(rxd), .busy(o_busy), .overrun_error(o_ovr), .frame_error(o_ferr),
        .prescale(prescale));
    AxisUartRx port (.clock(clk), .reset_n(~rst), .m_axis_tdata(p_tdata), .m_axis_tvalid(p_tvalid),
        .m_axis_tready(tready), .rxd(rxd), .busy(p_busy), .overrun_error(p_ovr), .frame_error(p_ferr),
        .prescale(prescale));

    integer seed = 1, compared = 0, errors = 0, bytes = 0, ferrs = 0, ovrs = 0, settle = 0, i, k;

    always @(negedge clk) begin
        if (rst) settle = 0;
        else begin
            settle = settle + 1;
            compared = compared + 1;
            if ({o_tdata, o_tvalid, o_busy, o_ovr, o_ferr} !== {p_tdata, p_tvalid, p_busy, p_ovr, p_ferr}) begin
                errors = errors + 1;
                if (errors <= 10) $display("MISMATCH t=%0t orig %h %b%b%b%b port %h %b%b%b%b", $time,
                    o_tdata, o_tvalid, o_busy, o_ovr, o_ferr, p_tdata, p_tvalid, p_busy, p_ovr, p_ferr);
            end
            if (o_tvalid && tready) bytes = bytes + 1;
            if (o_ferr) ferrs = ferrs + 1;
            if (o_ovr) ovrs = ovrs + 1;
        end
    end

    // one 8N1 frame; stop = the stop bit level; bit time = prescale * 8 cycles
    task frame(input [7:0] b, input stop, input integer gap);
        integer j;
        begin
            rxd = 0; repeat (prescale * 8) @(posedge clk); #1;
            for (j = 0; j < 8; j = j + 1) begin rxd = b[j]; repeat (prescale * 8) @(posedge clk); #1; end
            rxd = stop; repeat (prescale * 8) @(posedge clk); #1;
            rxd = 1; repeat (gap) @(posedge clk); #1;
        end
    endtask

    initial begin
        if ($value$plusargs("seed=%d", seed)) ;
        repeat (3) @(posedge clk); #1 rst = 0;
        repeat (10) @(posedge clk); #1;
        // directed cases of the original test (test_uart_rx.py): prescale 1, consumer always ready
        prescale = 1;
        for (i = 0; i < 9; i = i + 1) frame(i == 0 ? 8'h00 : (8'h01 << (i - 1)), 1, 2);
        for (i = 0; i < 9; i = i + 1) frame((9'h1 << i) - 1, 1, 2);
        // random frames: random prescale 1..3, gaps, a broken stop bit now and then,
        // short glitches on the idle line, and a consumer that is not always ready
        for (i = 0; i < 500; i = i + 1) begin
            if (({$random(seed)} % 16) == 0) prescale = 1 + {$random(seed)} % 3;
            tready = ({$random(seed)} % 4) != 0;
            if (({$random(seed)} % 12) == 0) begin
                rxd = 0; repeat (1 + {$random(seed)} % (prescale * 4)) @(posedge clk); #1; rxd = 1;
                repeat (prescale * 8) @(posedge clk); #1;
            end
            frame($random(seed), ({$random(seed)} % 10) != 0, {$random(seed)} % 20);
        end
        // unconstrained: the line, ready and prescale change at random, with resets
        for (k = 0; k < 60000; k = k + 1) begin
            @(posedge clk); #1;
            if (({$random(seed)} % 6) == 0) rxd = $random(seed);
            if (({$random(seed)} % 9) == 0) tready = $random(seed);
            if (({$random(seed)} % 700) == 0) prescale = 1 + {$random(seed)} % 4;
            if (({$random(seed)} % 7000) == 0) rst = 1;
            else if (rst && ({$random(seed)} % 3) == 0) rst = 0;
        end
        rst = 0;
        repeat (200) @(posedge clk);
        $display("cycles compared: %0d  bytes taken: %0d  frame errors: %0d  overruns: %0d  mismatches: %0d",
            compared, bytes, ferrs, ovrs, errors);
        if (errors == 0 && compared > 0) $display("EQUIV PASS"); else $display("EQUIV FAIL");
        $finish;
    end
endmodule
