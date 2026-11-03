// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: nanamake/r22sdf FFT64 (module FFT = 3 x SdfUnit + Butterfly + Multiply + DelayBuffer +
// Twiddle64, WIDTH 16; the ORIGINAL) vs the generated C⏚ port Fft64. Transaction-level, per frame: the original is a
// single-path delay-feedback pipeline that needs 64 consecutive samples per frame (di_en) and streams a frame out 71
// cycles later (do_en); the port buffers a frame and computes it in place, so the outputs are compared sample by sample
// in output order, not cycle by cycle. Frames: the original project's own sim/fft_64/input4.txt and input5.txt, then
// random frames (full range, small amplitudes, impulses, constants, -32768 everywhere), fed to the original sometimes
// back to back and sometimes with gaps; the port gets random input gaps and random output back-pressure.
`timescale 1ns/1ps
module tb;
  localparam NF = 400, NS = NF * 64;
  reg clk = 0, rst = 1; always #5 clk = ~clk;
  reg [15:0] vr [0:NS-1]; reg [15:0] vi [0:NS-1];
  reg [15:0] mem [0:127];
  integer f, k, kind;
  initial begin
    $readmemh({`ORIGINAL_SRC, "/sim/fft_64/input4.txt"}, mem);
    for (k = 0; k < 64; k = k + 1) begin vr[k] = mem[2*k]; vi[k] = mem[2*k+1]; end
    $readmemh({`ORIGINAL_SRC, "/sim/fft_64/input5.txt"}, mem);
    for (k = 0; k < 64; k = k + 1) begin vr[64+k] = mem[2*k]; vi[64+k] = mem[2*k+1]; end
    for (f = 2; f < NF; f = f + 1) begin
      kind = f % 6;
      for (k = 0; k < 64; k = k + 1) begin
        case (kind)
          0: begin vr[f*64+k] = $urandom; vi[f*64+k] = $urandom; end
          1: begin vr[f*64+k] = $signed($urandom) >>> 8; vi[f*64+k] = $signed($urandom) >>> 8; end
          2: begin vr[f*64+k] = (k == f % 64) ? 16'h7FFF : 0; vi[f*64+k] = (k == (f*7) % 64) ? 16'h8000 : 0; end
          3: begin vr[f*64+k] = 16'h8000; vi[f*64+k] = 16'h8000; end
          4: begin vr[f*64+k] = 16'h7FFF; vi[f*64+k] = ($urandom % 2) ? 16'h7FFF : 16'h8000; end
          default: begin vr[f*64+k] = $urandom; vi[f*64+k] = 0; end
        endcase
      end
    end
  end

  // ---------------- original ----------------
  reg di_en = 0; reg [15:0] di_re = 0, di_im = 0; wire do_en; wire [15:0] do_re, do_im;
  FFT #(.WIDTH(16)) orig (.clock(clk), .reset(rst), .di_en(di_en), .di_re(di_re), .di_im(di_im),
                          .do_en(do_en), .do_re(do_re), .do_im(do_im));
  reg [15:0] r_or [0:NS-1]; reg [15:0] r_oi [0:NS-1];
  integer no = 0, fo;
  always @(posedge clk) if (do_en) begin r_or[no] <= do_re; r_oi[no] <= do_im; no <= no + 1; end
  initial begin
    @(negedge clk); @(negedge clk); rst = 0; @(negedge clk);
    for (fo = 0; fo < NF; fo = fo + 1) begin
      if ($urandom % 2) begin di_en = 0; repeat ($urandom % 100) @(negedge clk); end  // a gap, or back to back
      for (k = 0; k < 64; k = k + 1) begin di_en = 1; di_re = vr[fo*64+k]; di_im = vi[fo*64+k]; @(negedge clk); end
    end
    di_en = 0;
  end

  // ---------------- port ----------------
  reg [15:0] pr = 0, pi_ = 0; reg pr_v = 0, pi_v = 0; wire pr_r, pi_r;
  wire [15:0] por, poi; wire por_v, poi_v; reg por_r = 0, poi_r = 0;
  Fft64 port (.clock(clk), .reset_n(~rst), .re(pr), .re_valid(pr_v), .re_ready(pr_r), .im(pi_), .im_valid(pi_v), .im_ready(pi_r),
              .outRe(por), .outRe_valid(por_v), .outRe_ready(por_r), .outIm(poi), .outIm_valid(poi_v), .outIm_ready(poi_r));
  reg [15:0] r_pr [0:NS-1]; reg [15:0] r_pi [0:NS-1];
  integer ipr = 0, ipi = 0, npr = 0, npi = 0;
  always @(posedge clk) if (!rst) begin
    if (pr_v && pr_r) begin ipr <= ipr + 1; pr_v <= 0; end
    if (pi_v && pi_r) begin ipi <= ipi + 1; pi_v <= 0; end
    if (por_v && por_r) begin r_pr[npr] <= por; npr <= npr + 1; end
    if (poi_v && poi_r) begin r_pi[npi] <= poi; npi <= npi + 1; end
  end
  always @(negedge clk) if (!rst) begin
    if (!pr_v && ipr < NS && ($urandom % 4 != 0)) begin pr_v = 1; pr = vr[ipr]; end
    if (!pi_v && ipi < NS && ($urandom % 4 != 0)) begin pi_v = 1; pi_ = vi[ipi]; end
    por_r = ($urandom % 3 != 0); poi_r = ($urandom % 3 != 0);
  end

  integer errors = 0, j;
  initial begin
    wait (no == NS && npr == NS && npi == NS);
    repeat (5) @(negedge clk);
    if (no != NS) begin errors = errors + 1; $display("MISMATCH: original produced %0d outputs, expected %0d", no, NS); end
    for (j = 0; j < NS; j = j + 1)
      if (r_or[j] !== r_pr[j] || r_oi[j] !== r_pi[j]) begin
        errors = errors + 1;
        if (errors < 10) $display("MISMATCH frame %0d output %0d: original %h %h | port %h %h", j / 64, j % 64, r_or[j], r_oi[j], r_pr[j], r_pi[j]);
      end
    if (errors == 0) $display("PASS: %0d frames (%0d complex outputs) bit-exact, incl. the original project's input4/input5 vectors", NF, NS);
    else $display("FAIL: %0d mismatches", errors);
    $finish;
  end
  initial begin #500000000; $display("FAIL: timeout (original %0d, port %0d %0d)", no, npr, npi); $finish; end
endmodule
