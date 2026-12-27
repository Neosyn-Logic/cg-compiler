/**
 * Title      : Generated from com.neosyn.test.golden.GCD by Neosyn IDE
 * File       : com.neosyn.test.golden.GCD.v
 * Source     : GoldenFSM.cg
 * Standard   : Verilog-2001
 */

/*
 * Copyright (c) 2024 Neosyn. All rights reserved.
 *
 * Golden file test - FSM (Finite State Machine) patterns for regression testing.
 * Tests: state labels, transitions, while loops.
 */

/**
 * GCD (Greatest Common Divisor) using subtraction algorithm.
 * Based on: Arithmetic/GCD.cg
 * Tests: while loop generating FSM, multiple state transitions.
 */
module GCD(
  input clock,
  input reset_n,
  input [7 : 0] a,
  input [7 : 0] b,
  output reg [7 : 0] result
);

  // State variables
  reg [7 : 0] FSM_GCD_a_x;
  reg [7 : 0] FSM_GCD_a_y;

  // FSM
  reg FSM;

  localparam FSM_GCD = 1'b0;
  localparam FSM_GCD_1 = 1'b1;

  // Synchronous process
  always @(negedge reset_n or posedge clock) begin // body of GCD
    if (~reset_n) begin
      FSM_GCD_a_x <= 8'b0;
      FSM_GCD_a_y <= 8'b0;
      result <= 8'b0;
      FSM <= FSM_GCD;
    end else begin

      case (FSM)
        FSM_GCD: begin // line 19
          FSM_GCD_a_x <= a;
          FSM_GCD_a_y <= b;
          FSM <= FSM_GCD_1;
        end

        FSM_GCD_1: begin // line 23
          if (FSM_GCD_a_x != FSM_GCD_a_y) begin
            // Subtraction-based GCD (no modulo operator needed)
            if (FSM_GCD_a_x > FSM_GCD_a_y) begin
              FSM_GCD_a_x <= FSM_GCD_a_x - FSM_GCD_a_y;
            end else begin
              FSM_GCD_a_y <= FSM_GCD_a_y - FSM_GCD_a_x;
            end
          end else begin
            // Subtraction-based GCD (no modulo operator needed)
            result <= FSM_GCD_a_x;
            FSM <= FSM_GCD;
          end
        end

        // synthesis translate_off
        default: $fatal(1);
        // synthesis translate_on
      endcase
    end
  end

endmodule //GCD
