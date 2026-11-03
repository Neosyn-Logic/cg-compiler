// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: projf tmds_encoder_dvi (original, projf-explore@dd212c2)
// vs TmdsEncoder (Verilog generated from TmdsEncoder.cg). Same data_in, ctrl_in and de
// every cycle; tmds compared every cycle (cycle-exact) from the second cycle after reset
// release (in reset the original's register holds the ctrl-00 symbol, the port's reads 0).
`timescale 1ns/1ps
`default_nettype none
module tb;
    reg clk = 0;
    always #5 clk = ~clk;
    reg rst = 1;
    reg [7:0] d = 0;
    reg [1:0] c = 0;
    reg de = 0;
    wire [9:0] o_t, p_t;

    tmds_encoder_dvi orig (.clk_pix(clk), .rst_pix(rst), .data_in(d), .ctrl_in(c), .de(de), .tmds(o_t));
    TmdsEncoder port (.clock(clk), .reset_n(~rst), .data_in(d), .ctrl_in(c), .de(de), .tmds(p_t));

    integer seed = 1, compared = 0, errors = 0, datasyms = 0, settle = 0, resets = 0, i, j, k, rlen = 0;

    always @(negedge clk) begin
        if (rst) settle = 0;
        else begin
            settle = settle + 1;
            if (settle >= 2) begin
                compared = compared + 1;
                if (o_t !== p_t) begin
                    errors = errors + 1;
                    if (errors <= 10) $display("MISMATCH t=%0t orig=%b port=%b", $time, o_t, p_t);
                end
            end
        end
    end
    always @(posedge clk) if (!rst && de) datasyms = datasyms + 1;

    initial begin
        if ($value$plusargs("seed=%d", seed)) ;
        repeat (3) @(posedge clk); #1 rst = 0;
        // directed: each control code, then every byte 0..255 in order, eight times, each pass
        // preceded by a different byte to start from a different bias, with no blanking in between
        for (i = 0; i < 4; i = i + 1) begin de = 0; c = i; repeat (5) @(posedge clk); #1; end
        de = 1;
        for (j = 0; j < 8; j = j + 1) begin
            d = j * 37; @(posedge clk); #1;
            for (i = 0; i < 256; i = i + 1) begin d = i; @(posedge clk); #1; end
        end
        // every byte repeated 20 times (bias walks to its extremes)
        for (i = 0; i < 256; i = i + 1) begin d = i; repeat (20) @(posedge clk); #1; end
        de = 0; repeat (10) @(posedge clk); #1;
        // video-like: lines of 1..100 random pixels and 1..20 blanking cycles with a random ctrl code
        for (i = 0; i < 1500; i = i + 1) begin
            de = 1;
            repeat (1 + {$random(seed)} % 100) begin d = $random(seed); @(posedge clk); #1; end
            de = 0; c = $random(seed);
            repeat (1 + {$random(seed)} % 20) @(posedge clk); #1;
        end
        // unconstrained: every input random every cycle, with resets of 1 to 4 cycles
        for (k = 0; k < 60000; k = k + 1) begin
            @(posedge clk); #1;
            d = $random(seed); c = $random(seed); de = ({$random(seed)} % 8) != 0;
            if (rst) begin
                rlen = rlen - 1;
                if (rlen == 0) rst = 0;
            end else if (({$random(seed)} % 5000) == 0) begin
                rst = 1; rlen = 1 + {$random(seed)} % 4; resets = resets + 1;
            end
        end
        rst = 0;
        repeat (20) @(posedge clk);
        $display("cycles compared: %0d  data symbols: %0d  resets: %0d  mismatches: %0d", compared, datasyms, resets, errors);
        if (errors == 0 && compared > 0) $display("EQUIV PASS"); else $display("EQUIV FAIL");
        $finish;
    end
endmodule
