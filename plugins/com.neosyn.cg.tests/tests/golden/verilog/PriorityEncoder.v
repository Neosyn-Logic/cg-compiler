/**
 * Title      : Generated from com.neosyn.test.golden.PriorityEncoder by Neosyn IDE
 * File       : com.neosyn.test.golden.PriorityEncoder.v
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
 * Priority encoder - finds highest set bit.
 */
module PriorityEncoder(
  input [7 : 0] bits,
  output reg [2 : 0] index,
  output reg valid
);

  // State variables

  // Combinational process
  always @(bits) begin
    index = 3'b0;
    valid = 1'b0;
    begin : FSM_PriorityEncoder_a // line 89
      reg [7 : 0] b;

      b = bits;
      valid = 1'b1;
      if (b[7]) begin
        index = 3'h7;
      end else if (b[6]) begin
        index = 3'h6;
      end else if (b[5]) begin
        index = 3'h5;
      end else if (b[4]) begin
        index = 3'h4;
      end else if (b[3]) begin
        index = 3'h3;
      end else if (b[2]) begin
        index = 3'h2;
      end else if (b[1]) begin
        index = 3'h1;
      end else if (b[0]) begin
        index = 3'h0;
      end else begin
        index = 3'h0;
        valid = 1'b0;
      end
    end
  end

endmodule //PriorityEncoder
