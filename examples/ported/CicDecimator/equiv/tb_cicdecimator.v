// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: alexforencich cic_decimator (WIDTH=16, RMAX=8, M=2, N=3, REG_WIDTH=28; the ORIGINAL) vs
// the generated C⏚ port CicDecimator. Transaction-level: both get the same sample sequence through their
// valid/ready inputs (random gaps) with random output back-pressure; the i-th OUTPUT TRANSFER of each is compared
// bit-exact, and the number of outputs must match. The original's input/output handshakes are combinationally coupled
// (an output is offered only alongside an input sample); the port's FSM has its own schedule, so not cycle by cycle.
// Segments: every rate value 0..15 (0 and 9..15 act as 8), each from reset, 700 samples: full-scale square waves
// (register wrap-around), steps, impulses and random samples.
`timescale 1ns/1ps
module tb;
  localparam NS = 700, MAXO = NS + 8;
  reg clk = 0, rst = 1; always #5 clk = ~clk;
  reg [15:0] xs [0:NS-1];
  reg [3:0] rate = 0;

  // ---------------- original ----------------
  reg [15:0] o_in = 0; reg o_in_v = 0; wire o_in_r; wire [27:0] o_out; wire o_out_v; reg o_out_r = 0;
  cic_decimator #(.WIDTH(16), .RMAX(8), .M(2), .N(3)) orig (.clk(clk), .rst(rst),
      .input_tdata(o_in), .input_tvalid(o_in_v), .input_tready(o_in_r),
      .output_tdata(o_out), .output_tvalid(o_out_v), .output_tready(o_out_r), .rate(rate));
  // ---------------- port ----------------
  reg [15:0] p_in = 0; reg p_in_v = 0; wire p_in_r; wire [27:0] p_out; wire p_out_v; reg p_out_r = 0;
  CicDecimator port (.clock(clk), .reset_n(~rst), .x(p_in), .x_valid(p_in_v), .x_ready(p_in_r), .rate(rate),
                     .y(p_out), .y_valid(p_out_v), .y_ready(p_out_r));

  reg [27:0] oy [0:MAXO-1]; reg [27:0] py [0:MAXO-1];
  integer oi, pi, on, pn;   // inputs consumed, outputs collected
  always @(posedge clk) if (!rst) begin
    if (o_in_v && o_in_r) begin oi <= oi + 1; o_in_v <= 0; end
    if (o_out_v && o_out_r) begin oy[on] <= o_out; on <= on + 1; end
    if (p_in_v && p_in_r) begin pi <= pi + 1; p_in_v <= 0; end
    if (p_out_v && p_out_r) begin py[pn] <= p_out; pn <= pn + 1; end
  end
  always @(negedge clk) if (!rst) begin
    if (!o_in_v && oi < NS && ($urandom % 4 != 0)) begin o_in_v = 1; o_in = xs[oi]; end
    if (!p_in_v && pi < NS && ($urandom % 4 != 0)) begin p_in_v = 1; p_in = xs[pi]; end
    o_out_r = ($urandom % 3 != 0); p_out_r = ($urandom % 3 != 0);
  end

  integer seg, k, errors = 0, total = 0, t0;
  initial begin
    for (seg = 0; seg < 16; seg = seg + 1) begin
      // stimulus of this segment
      for (k = 0; k < NS; k = k + 1) begin
        if (k < 100)      xs[k] = ((k / 20) % 2) ? 16'h8000 : 16'h7FFF;      // full-scale square wave
        else if (k < 140) xs[k] = 16'd1000;                                  // step
        else if (k < 180) xs[k] = (k == 150) ? 16'h7FFF : 16'd0;             // impulse
        else if (k < 200) xs[k] = 16'h8000;                                  // most negative DC
        else              xs[k] = $urandom;                                  // random
      end
      rst = 1; rate = seg; o_in_v = 0; p_in_v = 0; oi = 0; pi = 0; on = 0; pn = 0;
      repeat (3) @(negedge clk); rst = 0;
      t0 = 0;
      while ((oi < NS || pi < NS) && t0 < 100000) begin @(negedge clk); t0 = t0 + 1; end
      repeat (40) @(negedge clk);   // let a last offered output drain (none is pending: outputs ride on inputs)
      if (on !== pn) begin errors = errors + 1; $display("MISMATCH rate=%0d: %0d original outputs vs %0d port outputs", seg, on, pn); end
      for (k = 0; k < on && k < pn; k = k + 1) begin
        total = total + 1;
        if (oy[k] !== py[k]) begin
          errors = errors + 1;
          if (errors < 10) $display("MISMATCH rate=%0d output #%0d: original %h port %h", seg, k, oy[k], py[k]);
        end
      end
      $display("rate=%0d: %0d samples in, %0d outputs each", seg, NS, on);
    end
    if (errors == 0) $display("PASS: %0d output transactions bit-exact over 16 rate segments (%0d input samples)", total, 16*NS);
    else $display("FAIL: %0d mismatches", errors);
    $finish;
  end
endmodule
