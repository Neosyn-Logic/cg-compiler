// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: no2misc i2c_master (original, no2misc@eb5448b; DW=3, TW=0, CLOCK_STRETCH=0)
// vs I2cMaster (Verilog generated from I2cMaster.cg). Same sda_i, data_in, ack_in, cmd and stb every
// cycle; scl_oe, sda_oe, data_out, ack_out, err_out and ready/rdy compared every cycle (cycle-exact)
// from the second cycle after reset release, with two masks:
//  - a bit the ORIGINAL holds as X is not compared (cmd_cur, bit_cnt and data_reg have no reset there,
//    so data_out/ack_out are X until the first strobe);
//  - after a reset in the middle of the run, data_out/ack_out are compared again only from the next
//    strobe: the original's reset leaves data_reg alone (it even loads it on a strobe during reset),
//    the port's asynchronous reset clears it. Every other output is compared throughout.
// Phase 1 is a real open-drain bus: sda_i = (master releases SDA) AND (a random slave releases SDA),
// the slave changing its level only while SCL is low; commands are strobed only while ready.
`timescale 1ns/1ps
`default_nettype none
module tb;
    reg clk = 0;
    always #5 clk = ~clk;
    reg rst = 1;
    reg [7:0] din = 0;
    reg ain = 0;
    reg [1:0] cmd = 0;
    reg stb = 0;
    reg bus_mode = 1;               // 1: sda_i is the open-drain bus; 0: sda_i is a random wire
    reg slave_pull = 0;
    reg sda_rnd = 1;
    wire o_scl, o_sda, o_ack, o_err, o_rdy, p_scl, p_sda, p_ack, p_err, p_rdy;
    wire [7:0] o_dout, p_dout;
    wire sda_i = bus_mode ? (~o_sda & ~slave_pull) : sda_rnd;

    i2c_master #(.DW(3), .TW(0), .CLOCK_STRETCH(0)) orig (.scl_oe(o_scl), .scl_i(1'b1), .sda_oe(o_sda), .sda_i(sda_i),
        .data_in(din), .ack_in(ain), .cmd(cmd), .stb(stb), .data_out(o_dout), .ack_out(o_ack), .err_out(o_err),
        .ready(o_rdy), .clk(clk), .rst(rst));
    I2cMaster port (.clock(clk), .reset_n(~rst), .scl_oe(p_scl), .sda_oe(p_sda), .sda_i(sda_i), .data_in(din),
        .ack_in(ain), .cmd(cmd), .stb(stb), .data_out(p_dout), .ack_out(p_ack), .err_out(p_err), .rdy(p_rdy));

    integer seed = 1, compared = 0, errors = 0, cmds = 0, settle = 0, resets = 0, k, rlen = 0, b;
    reg data_valid = 0;            // data_out/ack_out comparable (see above)
    reg mism;

    always @(posedge clk) begin
        if (rst) data_valid <= 0;
        else if (stb) data_valid <= 1;
    end

    always @(negedge clk) begin
        if (rst) settle = 0;
        else begin
            settle = settle + 1;
            if (settle >= 2) begin
                compared = compared + 1;
                mism = {o_scl, o_sda, o_err, o_rdy} !== {p_scl, p_sda, p_err, p_rdy};
                if (data_valid) begin
                    for (b = 0; b < 8; b = b + 1)
                        if (o_dout[b] !== 1'bx && o_dout[b] !== p_dout[b]) mism = 1;
                    if (o_ack !== 1'bx && o_ack !== p_ack) mism = 1;
                end
                if (mism) begin
                    errors = errors + 1;
                    if (errors <= 10) $display("MISMATCH t=%0t orig scl%b sda%b d%h a%b e%b r%b  port scl%b sda%b d%h a%b e%b r%b",
                        $time, o_scl, o_sda, o_dout, o_ack, o_err, o_rdy, p_scl, p_sda, p_dout, p_ack, p_err, p_rdy);
                end
            end
        end
    end

    // strobe one command while ready, then wait until ready again
    task command(input [1:0] c, input [7:0] d, input a);
        begin
            cmd = c; din = d; ain = a; stb = 1; cmds = cmds + 1;
            @(posedge clk); #1 stb = 0;
            @(posedge clk); #1;
            while (!o_rdy) begin
                @(posedge clk); #1;
                if (o_scl && ({$random(seed)} % 4) == 0) slave_pull = $random(seed);
            end
            repeat ({$random(seed)} % 4) @(posedge clk);
            #1;
        end
    endtask

    integer i;
    initial begin
        if ($value$plusargs("seed=%d", seed)) ;
        repeat (3) @(posedge clk); #1 rst = 0;
        repeat (3) @(posedge clk); #1;
        // directed: the C-ground test's transaction list (write 3 bytes, read 2 with ACK then NACK, a NACKed address)
        command(0, 0, 0); command(2, 8'hA0, 0); command(2, 8'h3C, 0); command(2, 8'hC3, 0); command(1, 0, 0);
        command(0, 0, 0); command(2, 8'hA1, 0); command(3, 0, 0); command(3, 0, 1); command(1, 0, 0);
        command(0, 0, 0); command(2, 8'h42, 0); command(1, 0, 0);
        // random command streams on the bus with a random slave
        for (i = 0; i < 1500; i = i + 1)
            command($random(seed), $random(seed), $random(seed));
        // unconstrained: strobes at any time (also mid-command), random commands and data, SDA a random wire,
        // synchronous resets of 1 to 4 cycles
        bus_mode = 0;
        for (k = 0; k < 60000; k = k + 1) begin
            @(posedge clk); #1;
            stb = ({$random(seed)} % 40) == 0;
            cmd = $random(seed); din = $random(seed); ain = $random(seed);
            if (({$random(seed)} % 5) == 0) sda_rnd = $random(seed);
            if (rst) begin
                rlen = rlen - 1;
                if (rlen == 0) rst = 0;
            end else if (({$random(seed)} % 5000) == 0) begin
                rst = 1; rlen = 1 + {$random(seed)} % 4; resets = resets + 1;
            end
        end
        rst = 0; stb = 0;
        repeat (400) @(posedge clk);
        $display("cycles compared: %0d  commands (protocol phase): %0d  resets: %0d  mismatches: %0d", compared, cmds, resets, errors);
        if (errors == 0 && compared > 0) $display("EQUIV PASS"); else $display("EQUIV FAIL");
        $finish;
    end
endmodule
