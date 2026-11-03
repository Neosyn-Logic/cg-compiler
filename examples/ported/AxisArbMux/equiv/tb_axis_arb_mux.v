// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: ORIGINAL verilog-axis axis_arb_mux (S_COUNT=4, 8-bit, tlast, 1-bit tuser,
// ARB_TYPE_ROUND_ROBIN=1, ARB_LSB_HIGH_PRIORITY=1; with arbiter.v + priority_encoder.v) vs the Verilog generated
// from AxisArbMux.cg. Same inputs every cycle; EVERY output compared on EVERY cycle (cycle-accurate).
// One documented exception: in the FIRST cycle after reset the original's s_axis_tready (= ~s_axis_tvalid_reg | ...,
// combinational) is already 4'b1111, the port's (a register, reset to 0) is 0; compared from the second cycle on.
// Stimulus, from test_axis_arb_mux.py: run_test (frame sizes 1..4, 512, 64x1 from each source in turn, with and
// without the 3-of-4 idle / back-pressure pattern), run_arb_test (16-beat frames: src0, then src1 x3, then src0
// again after src1's first frame + 8 cycles), run_stress_test (128 random frames on EVERY source at once, random
// idle and back-pressure), then unconstrained random inputs. A scoreboard on the ORIGINAL checks every source's
// beats come out in order and that frames never interleave (data = source << 6 | sequence).
`timescale 1ns/1ps
module tb;
  reg clk = 0; always #5 clk = ~clk;
  reg rst = 1;
  reg [31:0] s_tdata = 0; reg [3:0] s_tvalid = 0, s_tlast = 0, s_tuser = 0; reg m_tready = 0;
  wire [3:0] r_s_tready, d_s_tready; wire r_m_tvalid, r_m_tlast, r_m_tuser, d_m_tvalid, d_m_tlast, d_m_tuser;
  wire [7:0] r_m_tdata, d_m_tdata;

  axis_arb_mux #(.S_COUNT(4), .DATA_WIDTH(8), .KEEP_ENABLE(0), .ID_ENABLE(0), .DEST_ENABLE(0), .USER_ENABLE(1),
                 .USER_WIDTH(1), .LAST_ENABLE(1), .UPDATE_TID(0), .ARB_TYPE_ROUND_ROBIN(1),
                 .ARB_LSB_HIGH_PRIORITY(1)) ref_i (
    .clk(clk), .rst(rst),
    .s_axis_tdata(s_tdata), .s_axis_tkeep(4'hF), .s_axis_tvalid(s_tvalid), .s_axis_tready(r_s_tready),
    .s_axis_tlast(s_tlast), .s_axis_tid(32'd0), .s_axis_tdest(32'd0), .s_axis_tuser(s_tuser),
    .m_axis_tdata(r_m_tdata), .m_axis_tkeep(), .m_axis_tvalid(r_m_tvalid), .m_axis_tready(m_tready),
    .m_axis_tlast(r_m_tlast), .m_axis_tid(), .m_axis_tdest(), .m_axis_tuser(r_m_tuser));

  AxisArbMux dut (.clock(clk), .reset_n(~rst),
    .s_axis_tdata(s_tdata), .s_axis_tvalid(s_tvalid), .s_axis_tready(d_s_tready),
    .s_axis_tlast(s_tlast), .s_axis_tuser(s_tuser),
    .m_axis_tdata(d_m_tdata), .m_axis_tvalid(d_m_tvalid), .m_axis_tready(m_tready),
    .m_axis_tlast(d_m_tlast), .m_axis_tuser(d_m_tuser));

  integer cycles = 0, errors = 0, in_beats = 0, out_beats = 0, sb_err = 0, k;
  always @(negedge clk) if (!rst) begin
    cycles = cycles + 1;
    if ({r_s_tready | {4{cycles == 1}}, r_m_tvalid, r_m_tdata, r_m_tlast, r_m_tuser} !==
        {d_s_tready | {4{cycles == 1}}, d_m_tvalid, d_m_tdata, d_m_tlast, d_m_tuser}) begin
      errors = errors + 1;
      if (errors <= 10) $display("MISMATCH t=%0t ref: rdy=%b v=%b d=%h l=%b u=%b  port: rdy=%b v=%b d=%h l=%b u=%b", $time,
        r_s_tready, r_m_tvalid, r_m_tdata, r_m_tlast, r_m_tuser, d_s_tready, d_m_tvalid, d_m_tdata, d_m_tlast, d_m_tuser);
    end
  end
  // scoreboard on the ORIGINAL: per-source sequence numbers, no interleaving inside a frame
  reg legal = 1; reg [5:0] exp_seq [0:3]; reg in_frame = 0; reg [1:0] frame_src = 0;
  initial for (k = 0; k < 4; k = k + 1) exp_seq[k] = 0;
  always @(posedge clk) if (!rst) begin
    for (k = 0; k < 4; k = k + 1) if (s_tvalid[k] && r_s_tready[k]) in_beats = in_beats + 1;
    if (r_m_tvalid && m_tready) begin
      out_beats = out_beats + 1;
      if (legal) begin
        if (r_m_tdata[5:0] !== exp_seq[r_m_tdata[7:6]]) sb_err = sb_err + 1;
        if (in_frame && r_m_tdata[7:6] !== frame_src) sb_err = sb_err + 1;
        exp_seq[r_m_tdata[7:6]] = r_m_tdata[5:0] + 1;
        in_frame = !r_m_tlast; frame_src = r_m_tdata[7:6];
      end
    end
  end

  // ---- AXI-legal sources (one per input) and sink ----
  integer seed = 32'h0a4b;
  integer idle_mode = 0, bp_mode = 0, pcnt = 0;
  reg [5:0] seq [0:3];
  initial for (k = 0; k < 4; k = k + 1) seq[k] = 0;
  function pause(input integer mode, input integer c);
    pause = (mode == 1) ? ((c % 4) != 3) : (mode == 2) ? (($random(seed) & 3) == 0) : 0;
  endfunction
  always @(posedge clk) begin #1; pcnt = pcnt + 1; if (bp_mode != 3) m_tready = !pause(bp_mode, pcnt); end

  task automatic send_frame(input integer p, input integer len, input user);
    integer b;
    begin
      for (b = 0; b < len; b = b + 1) begin
        while (pause(idle_mode, pcnt)) begin s_tvalid[p] = 0; @(posedge clk); #2; end
        s_tdata[p*8 +: 8] = {p[1:0], seq[p]}; seq[p] = seq[p] + 1;
        s_tlast[p] = (b == len - 1); s_tuser[p] = user && (b == len - 1); s_tvalid[p] = 1;
        @(posedge clk); while (!r_s_tready[p]) @(posedge clk); #2;
        s_tvalid[p] = 0;
      end
    end
  endtask
  task drain; begin s_tvalid = 0; repeat (40) @(posedge clk); #2; end endtask

  task automatic stress(input integer p);
    integer f; begin for (f = 0; f < 128; f = f + 1) send_frame(p, 1 + ($random(seed) & 15), ($random(seed) & 7) == 0); end
  endtask

  initial begin #50000000; $display("TIMEOUT cycles=%0d", cycles); $display("EQUIV FAIL"); $finish; end
  integer i, j, p;
  reg arb_done1;
  initial begin
    if ($test$plusargs("vcd")) begin $dumpfile("tb.vcd"); $dumpvars(0, tb); end
    repeat (4) @(posedge clk); #2 rst = 0;
    // 1. run_test, for each source in turn
    for (p = 0; p < 4; p = p + 1)
      for (i = 0; i < 4; i = i + 1) begin
        idle_mode = i & 1; bp_mode = i >> 1;
        for (j = 1; j <= 4; j = j + 1) send_frame(p, j, 0);
        send_frame(p, 512, 0);
        for (j = 0; j < 64; j = j + 1) send_frame(p, 1, 0);
        drain;
      end
    // 2. run_arb_test
    idle_mode = 0; bp_mode = 0; arb_done1 = 0;
    fork
      begin send_frame(0, 16, 0); end
      begin send_frame(1, 16, 0); arb_done1 = 1; send_frame(1, 16, 0); send_frame(1, 16, 0); end
      begin wait (arb_done1); repeat (8) @(posedge clk); #2; send_frame(0, 16, 0); end
    join
    drain;
    // 3. run_stress_test: all four sources at once, random idle and back-pressure
    idle_mode = 2; bp_mode = 2;
    fork stress(0); stress(1); stress(2); stress(3); join
    drain;
    // 4. unconstrained random inputs
    legal = 0; bp_mode = 3;
    for (i = 0; i < 20000; i = i + 1) begin
      @(posedge clk); #2;
      s_tdata = $random(seed); {s_tvalid, s_tlast, s_tuser, m_tready} = $random(seed);
    end
    @(negedge clk);
    $display("cycles_compared=%0d mismatches=%0d legal_in_beats=%0d (all) out_beats=%0d scoreboard_errors=%0d",
             cycles, errors, in_beats, out_beats, sb_err);
    if (errors == 0 && sb_err == 0 && cycles > 1000) $display("EQUIV PASS"); else $display("EQUIV FAIL");
    $finish;
  end
endmodule
