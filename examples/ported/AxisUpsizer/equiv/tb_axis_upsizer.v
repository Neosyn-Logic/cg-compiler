// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: ORIGINAL verilog-axis axis_adapter configured 8 -> 32 bits (S_DATA_WIDTH=8, no input tkeep,
// M_DATA_WIDTH=32 with tkeep, tlast, 1-bit tuser) vs the Verilog generated from AxisUpsizer.cg. Same inputs every
// cycle; EVERY output compared on EVERY cycle (cycle-accurate).
// One documented exception: in the FIRST cycle after reset the original's s_axis_tready (= !s_axis_tvalid_reg,
// combinational) is already 1, the port's (a register, reset to 0) is 0; and the original's data-path registers
// (tdata/tkeep/tlast/tuser) keep loading while its synchronous reset is held, the port's are held in reset. So in
// that first cycle only m_axis_tvalid is compared; from the second cycle on, everything.
// Stimulus: the cocotb cases of test_axis_adapter.py (frame sizes 1..16 (= byte_lanes*4), 512, 64x1, incrementing
// payload, with and without the 3-of-4 idle / back-pressure pause pattern; a tuser frame; a 128-frame stress test),
// then
// unconstrained random inputs (not even AXI-legal), which checks the logic for every input, not just legal traffic.
`timescale 1ns/1ps
module tb;
  reg clk = 0; always #5 clk = ~clk;
  reg rst = 1;
  reg [7:0] s_tdata = 0; reg s_tvalid = 0, s_tlast = 0, s_tuser = 0, m_tready = 0;
  wire r_s_tready, r_m_tvalid, r_m_tlast, r_m_tuser; wire [31:0] r_m_tdata; wire [3:0] r_m_tkeep;
  wire d_s_tready, d_m_tvalid, d_m_tlast, d_m_tuser; wire [31:0] d_m_tdata; wire [3:0] d_m_tkeep;

  axis_adapter #(.S_DATA_WIDTH(8), .S_KEEP_ENABLE(0), .M_DATA_WIDTH(32), .M_KEEP_ENABLE(1), .M_KEEP_WIDTH(4),
                 .ID_ENABLE(0), .DEST_ENABLE(0), .USER_ENABLE(1), .USER_WIDTH(1)) ref_i (
    .clk(clk), .rst(rst),
    .s_axis_tdata(s_tdata), .s_axis_tkeep(1'b1), .s_axis_tvalid(s_tvalid), .s_axis_tready(r_s_tready),
    .s_axis_tlast(s_tlast), .s_axis_tid(8'd0), .s_axis_tdest(8'd0), .s_axis_tuser(s_tuser),
    .m_axis_tdata(r_m_tdata), .m_axis_tkeep(r_m_tkeep), .m_axis_tvalid(r_m_tvalid), .m_axis_tready(m_tready),
    .m_axis_tlast(r_m_tlast), .m_axis_tid(), .m_axis_tdest(), .m_axis_tuser(r_m_tuser));

  AxisUpsizer dut (
    .clock(clk), .reset_n(~rst),
    .s_axis_tdata(s_tdata), .s_axis_tvalid(s_tvalid), .s_axis_tready(d_s_tready),
    .s_axis_tlast(s_tlast), .s_axis_tuser(s_tuser),
    .m_axis_tdata(d_m_tdata), .m_axis_tkeep(d_m_tkeep), .m_axis_tvalid(d_m_tvalid), .m_axis_tready(m_tready),
    .m_axis_tlast(d_m_tlast), .m_axis_tuser(d_m_tuser));

  // ---- comparison: every cycle, every output ----
  integer cycles = 0, errors = 0, in_beats = 0, out_beats = 0, sb_err = 0;
  reg [8:0] sb [0:65535]; integer sb_w = 0, sb_r = 0, ln;   // scoreboard {tlast,tdata} per byte, on the ORIGINAL
  always @(negedge clk) if (!rst) begin
    cycles = cycles + 1;
    if (cycles == 1 ? (r_m_tvalid !== d_m_tvalid) :
        {r_s_tready, r_m_tvalid, r_m_tdata, r_m_tkeep, r_m_tlast, r_m_tuser} !==
        {d_s_tready, d_m_tvalid, d_m_tdata, d_m_tkeep, d_m_tlast, d_m_tuser}) begin
      errors = errors + 1;
      if (errors <= 10) $display("MISMATCH t=%0t ref: rdy=%b v=%b d=%h k=%b l=%b u=%b  port: rdy=%b v=%b d=%h k=%b l=%b u=%b", $time,
        r_s_tready, r_m_tvalid, r_m_tdata, r_m_tkeep, r_m_tlast, r_m_tuser, d_s_tready, d_m_tvalid, d_m_tdata, d_m_tkeep, d_m_tlast, d_m_tuser);
    end
  end
  // transfers counted at the edge, on the original (sanity: the stimulus really moves data)
  reg legal = 1;
  always @(posedge clk) if (!rst) begin
    if (s_tvalid && r_s_tready) begin in_beats = in_beats + 1; sb[sb_w[15:0]] = {s_tlast, s_tdata}; sb_w = sb_w + 1; end
    if (r_m_tvalid && m_tready) begin
      out_beats = out_beats + 1;
      for (ln = 0; ln < 4; ln = ln + 1) if (r_m_tkeep[ln]) begin
        // a byte is "last" if it is the last kept lane of a word with tlast
        if (legal && sb[sb_r[15:0]] !== {r_m_tlast && (ln == 3 || !r_m_tkeep[ln+1]), r_m_tdata[ln*8 +: 8]}) sb_err = sb_err + 1;
        sb_r = sb_r + 1;
      end
    end
  end

  // ---- AXI-legal source and sink ----
  integer seed = 32'h5eed;
  integer idle_mode = 0, bp_mode = 0, pcnt = 0, rnd_bp = 0, rnd_idle = 0;
  // pause generator = itertools.cycle([1,1,1,0]) of the cocotb test: paused 3 cycles of 4
  function pause(input integer mode, input integer k);
    pause = (mode == 1) ? ((k % 4) != 3) : (mode == 2) ? (($random(seed) & 3) == 0) : 0;
  endfunction
  always @(posedge clk) begin #1; pcnt = pcnt + 1; m_tready = !pause(bp_mode, pcnt); end

  task send_frame(input integer len, input integer start, input user);
    integer k;
    begin
      for (k = 0; k < len; k = k + 1) begin
        while (pause(idle_mode, pcnt)) begin s_tvalid = 0; @(posedge clk); #2; end
        s_tdata = start + k; s_tlast = (k == len - 1); s_tuser = user && (k == len - 1); s_tvalid = 1;
        @(posedge clk); while (!r_s_tready) @(posedge clk); #2;   // r_s_tready sampled at the edge = handshake
        s_tvalid = 0;
      end
    end
  endtask

  task drain; begin s_tvalid = 0; repeat (40) @(posedge clk); #2; end endtask

  integer i, j, f;
  initial begin
    if ($test$plusargs("vcd")) begin $dumpfile("tb.vcd"); $dumpvars(0, tb); end
    repeat (4) @(posedge clk); #2 rst = 0;
    // 1. run_test: sizes 1..4, 512, 64 x 1; idle x back-pressure in {none, cycle_pause}
    for (i = 0; i < 4; i = i + 1) begin
      idle_mode = i & 1; bp_mode = i >> 1;
      for (j = 1; j <= 16; j = j + 1) send_frame(j, 0, 0);
      send_frame(512, 0, 0);
      for (j = 0; j < 64; j = j + 1) send_frame(1, 0, 0);
      drain;
    end
    // 2. run_test_tuser_assert: one 32-byte frame with tuser set
    idle_mode = 0; bp_mode = 0; send_frame(32, 0, 1); drain;
    // 3. run_stress_test: 128 frames, random length 1..16, random idle and back-pressure
    idle_mode = 2; bp_mode = 2;
    for (f = 0; f < 128; f = f + 1) send_frame(1 + ($random(seed) & 15), f * 7, 0);
    drain;
    // 4. unconstrained random inputs (no protocol), 20000 cycles
    legal = 0; bp_mode = 3;
    for (i = 0; i < 20000; i = i + 1) begin
      @(posedge clk); #2;
      {s_tdata, s_tvalid, s_tlast, s_tuser} = $random(seed); m_tready = $random(seed);
    end
    @(negedge clk);
    $display("cycles_compared=%0d mismatches=%0d legal_in_beats=%0d (all) out_beats=%0d scoreboard_errors=%0d",
             cycles, errors, in_beats, out_beats, sb_err);
    if (errors == 0 && sb_err == 0 && cycles > 1000) $display("EQUIV PASS"); else $display("EQUIV FAIL");
    $finish;
  end
endmodule
