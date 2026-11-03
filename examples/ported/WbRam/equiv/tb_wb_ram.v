// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: ORIGINAL verilog-wishbone wb_ram (DATA_WIDTH=32, ADDR_WIDTH=8 -> 64 words,
// SELECT_WIDTH=4) vs the Verilog generated from WbRam.cg. Same inputs every cycle; dat_o and ack_o compared on EVERY
// cycle (cycle-accurate: both are registers). The original has no reset (its memory is zeroed by an initial block);
// the port's reset_n is pulsed once at time 0 and then held high.
// Stimulus, after test_wb_ram.py: test 1 write, test 2 read, test 3/4 writes and reads of 1..7 bytes at offsets 0..3
// (split into word accesses with the matching byte selects), then 5000 random classic accesses (random gaps; stb is
// still up in the ack clock, as a classic master does), then unconstrained random inputs every cycle. The master model checks
// every read against a reference memory.
`timescale 1ns/1ps
module tb;
  reg clk = 0; always #5 clk = ~clk;
  reg rst = 1;
  reg [7:0] adr = 0; reg [31:0] dat = 0; reg we = 0; reg [3:0] sel = 0; reg stb = 0, cyc = 0;
  wire [31:0] r_dat, d_dat; wire r_ack, d_ack;
  wb_ram #(.DATA_WIDTH(32), .ADDR_WIDTH(8), .SELECT_WIDTH(4)) ref_i (.clk(clk), .adr_i(adr), .dat_i(dat), .dat_o(r_dat),
    .we_i(we), .sel_i(sel), .stb_i(stb), .ack_o(r_ack), .cyc_i(cyc));
  WbRam dut (.clock(clk), .reset_n(~rst), .adr_i(adr), .dat_i(dat), .dat_o(d_dat),
    .we_i(we), .sel_i(sel), .stb_i(stb), .ack_o(d_ack), .cyc_i(cyc));

  integer cycles = 0, errors = 0, accesses = 0, rd_err = 0, seed = 32'h77a, k;
  always @(negedge clk) if (!rst) begin
    cycles = cycles + 1;
    if ({r_dat, r_ack} !== {d_dat, d_ack}) begin
      errors = errors + 1;
      if (errors <= 10) $display("MISMATCH t=%0t adr=%h we=%b sel=%h ref dat=%h ack=%b  port dat=%h ack=%b", $time,
        adr, we, sel, r_dat, r_ack, d_dat, d_ack);
    end
  end

  reg [31:0] model [0:63]; reg [31:0] got; integer hold;
  initial for (k = 0; k < 64; k = k + 1) model[k] = 0;
  task access(input [7:0] a, input w, input [3:0] s, input [31:0] d);
    begin
      @(posedge clk); #1 adr = a; we = w; sel = s; dat = d; stb = 1; cyc = 1;
      @(posedge clk); while (!r_ack) @(posedge clk);
      got = r_dat; accesses = accesses + 1;
      if (!w && got !== model[a[7:2]]) begin rd_err = rd_err + 1; if (rd_err <= 5) $display("READ t=%0t a=%h got=%h model=%h", $time, a, got, model[a[7:2]]); end
      if (w) for (k = 0; k < 4; k = k + 1) if (s[k]) model[a[7:2]][k*8 +: 8] = d[k*8 +: 8];
      // the strobe was up during the ack clock (classic Wishbone); the RAM must not take it twice
      #1 stb = 0; cyc = 0; we = 0;
    end
  endtask
  // write `len` bytes of incrementing data at byte address `ba` (as word accesses with byte selects)
  task write_bytes(input [7:0] ba, input integer len, input [7:0] first);
    integer b; reg [3:0] s; reg [31:0] d; reg [7:0] wa;
    begin
      b = 0;
      while (b < len) begin
        wa = (ba + b) & 8'hFC; s = 0; d = 0;
        while (b < len && ((ba + b) & 8'hFC) == wa) begin s[(ba + b) & 3] = 1; d[((ba + b) & 3) * 8 +: 8] = first + b; b = b + 1; end
        access(wa, 1, s, d);
      end
    end
  endtask

  integer len, off, i;
  initial begin
    hold = 0;
    #12 rst = 0;
    access(8'h04, 1, 4'hF, 32'h44332211);      // test 1: write
    access(8'h04, 0, 4'hF, 0);                 // test 2: read
    for (len = 1; len < 8; len = len + 1)      // test 3 / 4: various writes and reads
      for (off = 0; off < 4; off = off + 1) begin
        write_bytes(8'h40 + off, len, 8'h11);
        for (i = 0; i < 3; i = i + 1) access(8'h40 + i * 4, 0, 4'hF, 0);
      end
    for (i = 0; i < 5000; i = i + 1) begin
      repeat ($random(seed) & 3) @(posedge clk);
      access($random(seed), $random(seed), $random(seed), $random(seed));
    end
    for (i = 0; i < 20000; i = i + 1) begin
      @(posedge clk); #1; adr = $random(seed); dat = $random(seed); {we, sel, stb, cyc} = $random(seed);
    end
    @(negedge clk);
    $display("cycles_compared=%0d mismatches=%0d accesses=%0d readback_errors=%0d", cycles, errors, accesses, rd_err);
    if (errors == 0 && rd_err == 0 && cycles > 20000) $display("EQUIV PASS"); else $display("EQUIV FAIL");
    $finish;
  end
  initial begin #50000000; $display("TIMEOUT"); $display("EQUIV FAIL"); $finish; end
endmodule
