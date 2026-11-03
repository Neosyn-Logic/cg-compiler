// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: alexforencich sine_dds (phase_accumulator + sine_dds_lut; PHASE_WIDTH 32, OUTPUT_WIDTH 16;
// the ORIGINAL) in its fixed-step configuration (INITIAL_PHASE / INITIAL_PHASE_STEP set, the phase and phase-step
// inputs idle) vs the generated C⏚ port SineDds, in the three configurations its test network instantiates
// (monomorphized modules SineDds_test_up / _down / _odd). Free-running generators: each gets random output
// back-pressure; the outputs are compared per transfer. The original's 6-register pipeline makes its transfer k+6
// carry the sample of phase k (its first six transfers are pipeline fill: five zeros, then the sample for its
// LUT's reset phase 0, checked separately); the port's transfer k is the sample of phase k.
`timescale 1ns/1ps
module tb;
  localparam N = 20000, FILL = 6;
  reg clk = 0, rst = 1; always #5 clk = ~clk;

  // one original + one port per configuration
  wire [15:0] oi [0:2]; wire [15:0] oq [0:2]; wire ov [0:2]; reg or_ [0:2];
  wire [15:0] pi_ [0:2]; wire [15:0] pq [0:2]; wire piv [0:2]; wire pqv [0:2]; reg pir [0:2]; reg pqr [0:2];
  sine_dds #(.PHASE_WIDTH(32), .OUTPUT_WIDTH(16), .INITIAL_PHASE(0), .INITIAL_PHASE_STEP(32'h01000000)) o0 (
    .clk(clk), .rst(rst), .input_phase_tdata(32'd0), .input_phase_tvalid(1'b0), .input_phase_tready(),
    .input_phase_step_tdata(32'd0), .input_phase_step_tvalid(1'b0), .input_phase_step_tready(),
    .output_sample_i_tdata(oi[0]), .output_sample_q_tdata(oq[0]), .output_sample_tvalid(ov[0]), .output_sample_tready(or_[0]));
  sine_dds #(.PHASE_WIDTH(32), .OUTPUT_WIDTH(16), .INITIAL_PHASE(32'h40000000), .INITIAL_PHASE_STEP(32'hFFF00000)) o1 (
    .clk(clk), .rst(rst), .input_phase_tdata(32'd0), .input_phase_tvalid(1'b0), .input_phase_tready(),
    .input_phase_step_tdata(32'd0), .input_phase_step_tvalid(1'b0), .input_phase_step_tready(),
    .output_sample_i_tdata(oi[1]), .output_sample_q_tdata(oq[1]), .output_sample_tvalid(ov[1]), .output_sample_tready(or_[1]));
  sine_dds #(.PHASE_WIDTH(32), .OUTPUT_WIDTH(16), .INITIAL_PHASE(0), .INITIAL_PHASE_STEP(32'd21474836)) o2 (
    .clk(clk), .rst(rst), .input_phase_tdata(32'd0), .input_phase_tvalid(1'b0), .input_phase_tready(),
    .input_phase_step_tdata(32'd0), .input_phase_step_tvalid(1'b0), .input_phase_step_tready(),
    .output_sample_i_tdata(oi[2]), .output_sample_q_tdata(oq[2]), .output_sample_tvalid(ov[2]), .output_sample_tready(or_[2]));
  SineDds_test_up   p0 (.clock(clk), .reset_n(~rst), .sampleI(pi_[0]), .sampleI_valid(piv[0]), .sampleI_ready(pir[0]),
                        .sampleQ(pq[0]), .sampleQ_valid(pqv[0]), .sampleQ_ready(pqr[0]));
  SineDds_test_down p1 (.clock(clk), .reset_n(~rst), .sampleI(pi_[1]), .sampleI_valid(piv[1]), .sampleI_ready(pir[1]),
                        .sampleQ(pq[1]), .sampleQ_valid(pqv[1]), .sampleQ_ready(pqr[1]));
  SineDds_test_odd  p2 (.clock(clk), .reset_n(~rst), .sampleI(pi_[2]), .sampleI_valid(piv[2]), .sampleI_ready(pir[2]),
                        .sampleQ(pq[2]), .sampleQ_valid(pqv[2]), .sampleQ_ready(pqr[2]));

  reg [15:0] r_oi [0:2][0:N+FILL-1]; reg [15:0] r_oq [0:2][0:N+FILL-1];
  reg [15:0] r_pi [0:2][0:N-1]; reg [15:0] r_pq [0:2][0:N-1];
  integer no [0:2]; integer npi [0:2]; integer npq [0:2];
  integer c;
  initial for (c = 0; c < 3; c = c + 1) begin no[c] = 0; npi[c] = 0; npq[c] = 0; or_[c] = 0; pir[c] = 0; pqr[c] = 0; end
  always @(posedge clk) if (!rst) for (c = 0; c < 3; c = c + 1) begin
    if (ov[c] && or_[c] && no[c] < N + FILL) begin r_oi[c][no[c]] <= oi[c]; r_oq[c][no[c]] <= oq[c]; no[c] <= no[c] + 1; end
    if (piv[c] && pir[c] && npi[c] < N) begin r_pi[c][npi[c]] <= pi_[c]; npi[c] <= npi[c] + 1; end
    if (pqv[c] && pqr[c] && npq[c] < N) begin r_pq[c][npq[c]] <= pq[c]; npq[c] <= npq[c] + 1; end
  end
  integer d;
  always @(negedge clk) if (!rst) for (d = 0; d < 3; d = d + 1) begin
    or_[d] = ($urandom % 3 != 0); pir[d] = ($urandom % 3 != 0); pqr[d] = ($urandom % 3 != 0);
  end

  integer errors = 0, j, cfg;
  initial begin
    repeat (3) @(negedge clk); rst = 0;
    wait (no[0] == N + FILL && no[1] == N + FILL && no[2] == N + FILL && npi[0] == N && npi[1] == N && npi[2] == N
          && npq[0] == N && npq[1] == N && npq[2] == N);
    @(negedge clk);
    for (cfg = 0; cfg < 3; cfg = cfg + 1) begin
      for (j = 0; j < 5; j = j + 1)
        if (r_oi[cfg][j] !== 0 || r_oq[cfg][j] !== 0) begin errors = errors + 1; $display("MISMATCH cfg %0d fill #%0d", cfg, j); end
      if (r_oi[cfg][5] !== 16'h7FFF || r_oq[cfg][5] !== 16'hFF9B) begin errors = errors + 1; $display("MISMATCH cfg %0d fill #5 %h %h", cfg, r_oi[cfg][5], r_oq[cfg][5]); end
      for (j = 0; j < N; j = j + 1)
        if (r_oi[cfg][j + FILL] !== r_pi[cfg][j] || r_oq[cfg][j + FILL] !== r_pq[cfg][j]) begin
          errors = errors + 1;
          if (errors < 10) $display("MISMATCH cfg %0d sample %0d: original %h %h | port %h %h", cfg, j, r_oi[cfg][j+FILL], r_oq[cfg][j+FILL], r_pi[cfg][j], r_pq[cfg][j]);
        end
    end
    if (errors == 0) $display("PASS: 3 configurations x %0d samples bit-exact (step 2^24 from 0, -2^20 from 2^30, 21474836 from 0), pipeline fill checked", N);
    else $display("FAIL: %0d mismatches", errors);
    $finish;
  end
endmodule
