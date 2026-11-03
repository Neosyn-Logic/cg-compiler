// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: nandland SPI_Master (original, spi-master@1ab5819) vs SpiMaster
// (Verilog generated from SpiMaster.cg), in four configurations, each the monomorphised module of
// one instance of the C-ground test network:
//   SPI_MODE 0, CLKS_PER_HALF_BIT 2  vs  SpiMaster_test_m0
//   SPI_MODE 1, CLKS_PER_HALF_BIT 3  vs  SpiMaster_test_m1
//   SPI_MODE 2, CLKS_PER_HALF_BIT 2  vs  SpiMaster_test_m2
//   SPI_MODE 3, CLKS_PER_HALF_BIT 4  vs  SpiMaster_test_m3   (the original test bench's configuration)
// Each pair gets the same inputs every cycle; all six outputs are compared every cycle (cycle-exact)
// from the second cycle after reset release. Both resets are asynchronous active-low; in reset the
// original's o_SPI_Clk reads CPOL (1 in modes 2 and 3), the port's output registers read 0.
`timescale 1ns/1ps
`default_nettype none
module tb;
    reg clk = 0;
    always #5 clk = ~clk;
    reg rst_n = 0;
    reg [7:0] txb [0:3];
    reg [3:0] dv = 0;
    reg [3:0] loop_en = 0;          // MISO = the original's MOSI (the original bench's loopback)
    reg [3:0] miso_rnd = 0;
    wire [3:0] o_rdy, o_rxdv, o_clk, o_mosi, p_rdy, p_rxdv, p_clk, p_mosi;
    wire [7:0] o_rx [0:3];
    wire [7:0] p_rx [0:3];
    wire [3:0] miso = (loop_en & o_mosi) | (~loop_en & miso_rnd);

`define PAIR(I, MODE, CPHB, PORTMOD) \
    SPI_Master #(.SPI_MODE(MODE), .CLKS_PER_HALF_BIT(CPHB)) orig``I (.i_Rst_L(rst_n), .i_Clk(clk), \
        .i_TX_Byte(txb[I]), .i_TX_DV(dv[I]), .o_TX_Ready(o_rdy[I]), .o_RX_DV(o_rxdv[I]), .o_RX_Byte(o_rx[I]), \
        .o_SPI_Clk(o_clk[I]), .i_SPI_MISO(miso[I]), .o_SPI_MOSI(o_mosi[I])); \
    PORTMOD port``I (.clock(clk), .reset_n(rst_n), .i_TX_Byte(txb[I]), .i_TX_DV(dv[I]), .o_TX_Ready(p_rdy[I]), \
        .o_RX_DV(p_rxdv[I]), .o_RX_Byte(p_rx[I]), .o_SPI_Clk(p_clk[I]), .i_SPI_MISO(miso[I]), .o_SPI_MOSI(p_mosi[I]));

    `PAIR(0, 0, 2, SpiMaster_test_m0)
    `PAIR(1, 1, 3, SpiMaster_test_m1)
    `PAIR(2, 2, 2, SpiMaster_test_m2)
    `PAIR(3, 3, 4, SpiMaster_test_m3)

    integer seed = 1, compared = 0, errors = 0, bytes = 0, settle = 0, resets = 0, i, k, rlen = 0, p;
    reg [7:0] sent;

    always @(negedge clk) begin
        if (!rst_n) settle = 0;
        else begin
            settle = settle + 1;
            if (settle >= 2) begin
                for (p = 0; p < 4; p = p + 1) begin
                    compared = compared + 1;
                    if ({o_rdy[p], o_rxdv[p], o_rx[p], o_clk[p], o_mosi[p]} !== {p_rdy[p], p_rxdv[p], p_rx[p], p_clk[p], p_mosi[p]}) begin
                        errors = errors + 1;
                        if (errors <= 10) $display("MISMATCH t=%0t mode %0d: orig rdy%b rxdv%b rx%h clk%b mosi%b  port rdy%b rxdv%b rx%h clk%b mosi%b",
                            $time, p, o_rdy[p], o_rxdv[p], o_rx[p], o_clk[p], o_mosi[p], p_rdy[p], p_rxdv[p], p_rx[p], p_clk[p], p_mosi[p]);
                    end
                    if (o_rxdv[p]) bytes = bytes + 1;
                end
            end
        end
    end

    // the original bench's SendSingleByte, on all four pairs at once
    task send_all(input [7:0] b);
        begin
            @(posedge clk); #1; txb[0] = b; txb[1] = b; txb[2] = b; txb[3] = b; dv = 4'hF;
            @(posedge clk); #1; dv = 0;
            @(posedge clk); while (o_rdy !== 4'hF) @(posedge clk);
            #1;
        end
    endtask

    initial begin
        if ($value$plusargs("seed=%d", seed)) ;
        for (p = 0; p < 4; p = p + 1) txb[p] = 0;
        repeat (10) @(posedge clk); #1 rst_n = 1;
        // directed: the original test bench (loopback MOSI -> MISO; C1, BE, EF)
        loop_en = 4'hF;
        send_all(8'hC1); send_all(8'hBE); send_all(8'hEF);
        repeat (10) @(posedge clk); #1;
        // protocol-following random: a start pulse whenever a master is ready (random delay), random bytes,
        // random MISO (changing at random times) or loopback
        for (k = 0; k < 40000; k = k + 1) begin
            @(posedge clk); #1;
            dv = 0;
            for (p = 0; p < 4; p = p + 1) begin
                if (o_rdy[p] && ({$random(seed)} % 6) == 0) begin dv[p] = 1; txb[p] = $random(seed); end
                if (({$random(seed)} % 3) == 0) miso_rnd[p] = $random(seed);
            end
            if (({$random(seed)} % 2000) == 0) loop_en = $random(seed);
        end
        // unconstrained: start pulses at any time (also mid-transfer), longer pulses, random bytes and MISO,
        // asynchronous resets of 1 to 4 cycles
        loop_en = 0;
        for (k = 0; k < 60000; k = k + 1) begin
            @(posedge clk); #1;
            for (p = 0; p < 4; p = p + 1) begin
                dv[p] = ({$random(seed)} % 25) == 0;
                txb[p] = $random(seed);
                miso_rnd[p] = $random(seed);
            end
            if (!rst_n) begin
                rlen = rlen - 1;
                if (rlen == 0) rst_n = 1;
            end else if (({$random(seed)} % 5000) == 0) begin
                #2 rst_n = 0; rlen = 1 + {$random(seed)} % 4; resets = resets + 1;
            end
        end
        rst_n = 1; dv = 0;
        repeat (200) @(posedge clk);
        $display("cycles compared: %0d (4 configurations summed)  bytes received: %0d  resets: %0d  mismatches: %0d",
            compared, bytes, resets, errors);
        if (errors == 0 && compared > 0) $display("EQUIV PASS"); else $display("EQUIV FAIL");
        $finish;
    end
endmodule
