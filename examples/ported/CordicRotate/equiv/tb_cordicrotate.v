// SPDX-License-Identifier: MPL-2.0
// Copyright (c) Neosyn
// Equivalence test bench: GGChe cordic_top (= cordic + atan_lut; INOUT 16, PHASE 18, 16 iterations, guard 4/4, phase
// output on; the ORIGINAL) vs the generated C⏚ port CordicRotate. Transaction-level: both get the same (x, y, phase)
// triples through valid/ready inputs with random gaps, and every output channel has its own random back-pressure;
// the i-th value on each output channel is compared bit-exact. The original takes a new input in the cycle its last
// output beat is accepted and does micro-rotation 0 in that cycle; the port's FSM schedules differently, so the
// comparison is per transaction, not per cycle.
`timescale 1ns/1ps
module tb;
  localparam N_CORNER = 40, N_RAND = 6000, N = N_CORNER + N_RAND;
  reg clk = 0, rstn = 0; always #5 clk = ~clk;
  reg [15:0] vx [0:N-1]; reg [15:0] vy [0:N-1]; reg [17:0] vp [0:N-1];
  integer k;
  localparam [17:0] PI = 18'h20000;   // pi = 2^17 (the -pi code)
  initial begin
    // cos/sin of the quadrant boundaries and their neighbours, saturation, extreme inputs, zero vector
    for (k = 0; k < 24; k = k + 1) begin vx[k] = 16'd19898; vy[k] = 0; end
    vp[0]=0; vp[1]=18'd65536; vp[2]=-18'sd65536; vp[3]=18'd32768; vp[4]=PI; vp[5]=18'd21845; vp[6]=18'd131071;
    vp[7]=18'd65535; vp[8]=18'd65537; vp[9]=-18'sd65535; vp[10]=-18'sd65537; vp[11]=18'h20001; vp[12]=1; vp[13]=-18'sd1;
    vp[14]=18'd98304; vp[15]=-18'sd98304; vp[16]=18'd43690; vp[17]=-18'sd43690; vp[18]=18'd100000; vp[19]=-18'sd100000;
    vp[20]=18'd131000; vp[21]=-18'sd131000; vp[22]=18'd70000; vp[23]=-18'sd70000;
    vx[24]=16'h7FFF; vy[24]=16'h7FFF; vp[24]=18'd32768;  vx[25]=16'h8000; vy[25]=16'h8000; vp[25]=0;
    vx[26]=16'h8000; vy[26]=16'h8000; vp[26]=PI;         vx[27]=16'h7FFF; vy[27]=16'h8000; vp[27]=-18'sd32768;
    vx[28]=0; vy[28]=0; vp[28]=18'd12345;                vx[29]=-16'sd19898; vy[29]=0; vp[29]=18'd43690;
    vx[30]=16'd10000; vy[30]=-16'sd20000; vp[30]=-18'sd50000; vx[31]=16'h7FFF; vy[31]=0; vp[31]=0;
    vx[32]=16'h8000; vy[32]=0; vp[32]=0;                 vx[33]=0; vy[33]=16'h7FFF; vp[33]=18'd65536;
    vx[34]=16'h7FFF; vy[34]=16'h7FFF; vp[34]=PI;         vx[35]=16'h8000; vy[35]=16'h7FFF; vp[35]=18'd32768;
    vx[36]=1; vy[36]=-16'sd1; vp[36]=18'd77777;           vx[37]=16'd23170; vy[37]=16'd23170; vp[37]=-18'sd32768;
    vx[38]=16'h7FFF; vy[38]=16'h7FFF; vp[38]=-18'sd98304; vx[39]=16'h8000; vy[39]=16'h8000; vp[39]=18'd98304;
    for (k = N_CORNER; k < N; k = k + 1) begin
      vp[k] = $urandom;
      case ($urandom % 3)
        0: begin vx[k] = 16'd19898; vy[k] = 0; end                    // cos / sin generation
        1: begin vx[k] = $urandom; vy[k] = $urandom; end               // arbitrary vectors (often saturate)
        default: begin vx[k] = $signed($urandom) >>> 2; vy[k] = $signed($urandom) >>> 2; end
      endcase
    end
  end

  // ---------------- original ----------------
  reg [15:0] ox, oy; reg [17:0] op; reg ox_v = 0, oy_v = 0, op_v = 0; wire ox_r, oy_r, op_r;
  wire [15:0] oxo, oyo; wire [17:0] opo; wire oxo_v, oyo_v, opo_v; reg oxo_r = 0, oyo_r = 0, opo_r = 0;
  cordic_top orig (.aclk(clk), .resetn(rstn),
    .s_axis_x_tdata(ox), .s_axis_x_tvalid(ox_v), .s_axis_x_tready(ox_r),
    .s_axis_y_tdata(oy), .s_axis_y_tvalid(oy_v), .s_axis_y_tready(oy_r),
    .s_axis_phase_tdata(op), .s_axis_phase_tvalid(op_v), .s_axis_phase_tready(op_r),
    .m_axis_x_tdata(oxo), .m_axis_x_tvalid(oxo_v), .m_axis_x_tready(oxo_r),
    .m_axis_y_tdata(oyo), .m_axis_y_tvalid(oyo_v), .m_axis_y_tready(oyo_r),
    .m_axis_phase_tdata(opo), .m_axis_phase_tvalid(opo_v), .m_axis_phase_tready(opo_r));
  // ---------------- port ----------------
  reg [15:0] px, py; reg [17:0] pp; reg px_v = 0, py_v = 0, pp_v = 0; wire px_r, py_r, pp_r;
  wire [15:0] pxo, pyo; wire [17:0] ppo; wire pxo_v, pyo_v, ppo_v; reg pxo_r = 0, pyo_r = 0, ppo_r = 0;
  CordicRotate port (.clock(clk), .reset_n(rstn),
    .x(px), .x_valid(px_v), .x_ready(px_r), .y(py), .y_valid(py_v), .y_ready(py_r),
    .phase(pp), .phase_valid(pp_v), .phase_ready(pp_r),
    .xr(pxo), .xr_valid(pxo_v), .xr_ready(pxo_r), .yr(pyo), .yr_valid(pyo_v), .yr_ready(pyo_r),
    .residual(ppo), .residual_valid(ppo_v), .residual_ready(ppo_r));

  reg [15:0] r_ox [0:N-1]; reg [15:0] r_oy [0:N-1]; reg [17:0] r_op [0:N-1];
  reg [15:0] r_px [0:N-1]; reg [15:0] r_py [0:N-1]; reg [17:0] r_pp [0:N-1];
  integer iox = 0, ioy = 0, iop = 0, ipx = 0, ipy = 0, ipp = 0;          // inputs taken
  integer nox = 0, noy = 0, nop = 0, npx = 0, npy = 0, npp = 0;          // outputs collected
  always @(posedge clk) if (rstn) begin
    if (ox_v && ox_r) begin iox <= iox + 1; ox_v <= 0; end
    if (oy_v && oy_r) begin ioy <= ioy + 1; oy_v <= 0; end
    if (op_v && op_r) begin iop <= iop + 1; op_v <= 0; end
    if (px_v && px_r) begin ipx <= ipx + 1; px_v <= 0; end
    if (py_v && py_r) begin ipy <= ipy + 1; py_v <= 0; end
    if (pp_v && pp_r) begin ipp <= ipp + 1; pp_v <= 0; end
    if (oxo_v && oxo_r) begin r_ox[nox] <= oxo; nox <= nox + 1; end
    if (oyo_v && oyo_r) begin r_oy[noy] <= oyo; noy <= noy + 1; end
    if (opo_v && opo_r) begin r_op[nop] <= opo; nop <= nop + 1; end
    if (pxo_v && pxo_r) begin r_px[npx] <= pxo; npx <= npx + 1; end
    if (pyo_v && pyo_r) begin r_py[npy] <= pyo; npy <= npy + 1; end
    if (ppo_v && ppo_r) begin r_pp[npp] <= ppo; npp <= npp + 1; end
  end
  always @(negedge clk) if (rstn) begin
    // the original's three inputs must be valid together to fire; offer them independently anyway
    if (!ox_v && iox < N && ($urandom % 4 != 0)) begin ox_v = 1; ox = vx[iox]; end
    if (!oy_v && ioy < N && ($urandom % 4 != 0)) begin oy_v = 1; oy = vy[ioy]; end
    if (!op_v && iop < N && ($urandom % 4 != 0)) begin op_v = 1; op = vp[iop]; end
    if (!px_v && ipx < N && ($urandom % 4 != 0)) begin px_v = 1; px = vx[ipx]; end
    if (!py_v && ipy < N && ($urandom % 4 != 0)) begin py_v = 1; py = vy[ipy]; end
    if (!pp_v && ipp < N && ($urandom % 4 != 0)) begin pp_v = 1; pp = vp[ipp]; end
    oxo_r = ($urandom % 3 != 0); oyo_r = ($urandom % 3 != 0); opo_r = ($urandom % 3 != 0);
    pxo_r = ($urandom % 3 != 0); pyo_r = ($urandom % 3 != 0); ppo_r = ($urandom % 3 != 0);
  end

  integer errors = 0, j;
  initial begin
    repeat (3) @(negedge clk); rstn = 1;
    wait (nox == N && noy == N && nop == N && npx == N && npy == N && npp == N);
    @(negedge clk);
    for (j = 0; j < N; j = j + 1)
      if (r_ox[j] !== r_px[j] || r_oy[j] !== r_py[j] || r_op[j] !== r_pp[j]) begin
        errors = errors + 1;
        if (errors < 10) $display("MISMATCH #%0d x=%h y=%h phase=%h: original %h %h %h | port %h %h %h", j, vx[j], vy[j], vp[j],
                                  r_ox[j], r_oy[j], r_op[j], r_px[j], r_py[j], r_pp[j]);
      end
    if (errors == 0) $display("PASS: %0d transactions bit-exact on all three outputs (%0d corner + %0d random)", N, N_CORNER, N_RAND);
    else $display("FAIL: %0d of %0d transactions differ", errors, N);
    $finish;
  end
  initial begin #200000000; $display("FAIL: timeout (%0d %0d %0d / %0d %0d %0d)", nox, noy, nop, npx, npy, npp); $finish; end
endmodule
