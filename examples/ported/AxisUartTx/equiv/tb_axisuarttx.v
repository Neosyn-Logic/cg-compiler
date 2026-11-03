// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: alexforencich uart_tx (original, verilog-uart@1b867e5)
// vs AxisUartTx (Verilog generated from AxisUartTx.cg). Both get the same inputs
// every cycle; tready, txd and busy are compared every cycle (cycle-exact).
// The original has a synchronous active-high reset, the port an asynchronous
// active-low one; both are driven from the same reset. Comparison starts on the
// second cycle after reset release: during reset and the first cycle after it
// the port's output registers hold 0 (C-ground output reset value) while the
// original's txd register holds 1.
`timescale 1ns/1ps
`default_nettype none
module tb;
    reg clk = 0;
    always #5 clk = ~clk;
    reg rst = 1;
    reg [7:0] tdata = 0;
    reg tvalid = 0;
    reg [15:0] prescale = 1;
    wire o_tready, o_txd, o_busy, p_tready, p_txd, p_busy;

    uart_tx #(.DATA_WIDTH(8)) orig (.clk(clk), .rst(rst), .s_axis_tdata(tdata), .s_axis_tvalid(tvalid),
        .s_axis_tready(o_tready), .txd(o_txd), .busy(o_busy), .prescale(prescale));
    AxisUartTx port (.clock(clk), .reset_n(~rst), .s_axis_tdata(tdata), .s_axis_tvalid(tvalid),
        .s_axis_tready(p_tready), .txd(p_txd), .busy(p_busy), .prescale(prescale));

    integer seed = 1, compared = 0, errors = 0, handshakes = 0, frames = 0, settle = 0, i, k;

    always @(negedge clk) begin
        if (rst) settle = 0;
        else begin
            settle = settle + 1;
            if (settle >= 2) begin
                compared = compared + 1;
                if ({o_tready, o_txd, o_busy} !== {p_tready, p_txd, p_busy}) begin
                    errors = errors + 1;
                    if (errors <= 10) $display("MISMATCH t=%0t orig tready/txd/busy=%b%b%b port=%b%b%b",
                        $time, o_tready, o_txd, o_busy, p_tready, p_txd, p_busy);
                end
            end
        end
    end
    always @(posedge clk) begin
        if (!rst && tvalid && o_tready) handshakes = handshakes + 1;
        if (!rst && o_busy && !o_txd && orig.bit_cnt == 9 && orig.prescale_reg == (prescale << 3) - 1) frames = frames + 1;
    end

    // AXI-compliant send: hold tvalid/tdata until the handshake
    task send(input [7:0] b, input integer gap);
        begin
            tdata <= b; tvalid <= 1;
            @(posedge clk); while (!o_tready) @(posedge clk);
            #1 tvalid <= 0;
            repeat (gap) @(posedge clk);
            #1;
        end
    endtask

    initial begin
        if ($value$plusargs("seed=%d", seed)) ;
        repeat (3) @(posedge clk); #1 rst = 0;
        // directed cases of the original test (test_uart_tx.py): prescale 1
        prescale = 1;
        for (i = 0; i < 9; i = i + 1) send(i == 0 ? 8'h00 : (8'h01 << (i - 1)), 0);
        for (i = 0; i < 9; i = i + 1) send((9'h1 << i) - 1, 0);
        repeat (100) @(posedge clk); #1;
        // AXI-compliant random: random bytes, gaps and prescale 1..3
        for (i = 0; i < 300; i = i + 1) begin
            if (($random(seed) & 15) == 0) prescale = 1 + {$random(seed)} % 3;
            send($random(seed), ({$random(seed)} % 4 == 0) ? {$random(seed)} % 120 : 0);
        end
        // unconstrained inputs: tvalid, tdata and prescale change at random,
        // with a few reset pulses in the middle of frames
        for (k = 0; k < 60000; k = k + 1) begin
            @(posedge clk); #1;
            tvalid = $random(seed); tdata = $random(seed);
            if (({$random(seed)} % 500) == 0) prescale = 1 + {$random(seed)} % 4;
            if (({$random(seed)} % 7000) == 0) rst = 1;
            else if (rst && ({$random(seed)} % 3) == 0) rst = 0;
        end
        rst = 0;
        repeat (200) @(posedge clk);
        $display("cycles compared: %0d  handshakes: %0d  frames started: %0d  mismatches: %0d", compared, handshakes, frames, errors);
        if (errors == 0 && compared > 0) $display("EQUIV PASS"); else $display("EQUIV FAIL");
        $finish;
    end
endmodule
