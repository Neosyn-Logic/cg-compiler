/**
 * Title      : Generated from com.neosyn.test.golden.NestedIfCombinational by Neosyn IDE
 * File       : com.neosyn.test.golden.NestedIfCombinational.v
 * Source     : GoldenCombinational.cg
 * Standard   : Verilog-2001
 */

/*
 * Copyright (c) 2024 Neosyn. All rights reserved.
 *
 * Golden file test - Combinational logic for regression testing.
 * Tests: properties { type: "combinational" }, pure logic without state.
 */

/**
 * NestedIfCombinational - Tests nested if-else in combinational logic.
 *
 * Additional regression test for combinational scheduler to ensure
 * deeply nested conditionals don't get split into multiple actions.
 */
module NestedIfCombinational(
  input [3 : 0] sel,
  input [7 : 0] a,
  input [7 : 0] b,
  input [7 : 0] c,
  input [7 : 0] d,
  output reg [7 : 0] result,
  output reg valid
);

  // State variables

  // Combinational process
  always @(sel or a or b or c or d) begin
    result = 8'b0;
    valid = 1'b0;
    begin : FSM_NestedIfCombinational_a // line 236
      reg [3 : 0] s;
      reg [7 : 0] va;
      reg [7 : 0] vb;
      reg [7 : 0] vc;
      reg [7 : 0] vd;
      reg v;
      reg [7 : 0] r;
      r = 0;

      // Read port values first (required in C⏚)
      s = sel;
      va = a;
      vb = b;
      vc = c;
      vd = d;
      v = 1'b1;
      // Nested structure - outer if based on high bits, inner on low bits
      if (s[3]) begin
        if (s[0]) begin
          r = va + vb;
        end else begin
          r = va - vb;
        end
      end else if (s[2]) begin
        if (s[1]) begin
          r = vc & vd;
        end else begin
          r = vc | vd;
        end
      end else if (s[1]) begin
        r = va ^ vc;
      end else if (s[0]) begin
        r = vb ^ vd;
      end else begin
        r = 8'h0;
        v = 1'b0;
      end
      result = r;
      valid = v;
    end
  end

endmodule //NestedIfCombinational
