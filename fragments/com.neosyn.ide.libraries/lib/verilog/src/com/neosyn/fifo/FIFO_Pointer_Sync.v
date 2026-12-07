/*
 * Copyright (c) 2012-2026 Neosyn (neosyn.io). All rights reserved.
 * Not licensed under the MPL-2.0.
 *
 * Free to use, including commercially, as part of hardware designs generated
 * by the C⏚ compiler, whether the open-source compiler or the commercial
 * distribution. You may not extract this file for use on its own,
 * reverse-engineer it, or redistribute it except as part of such a design or
 * of the C⏚ compiler.
 *
 * Provided "AS IS", without warranty of any kind.
 */
module FIFO_Pointer_Sync # ( parameter depth = 8 ) ( input reset_n , input clock , input [ depth : 0 ] din , output [ depth : 0 ] dout ) ;
(* ASYNC_REG = "TRUE" *) reg [ depth : 0 ] w1 ;
(* ASYNC_REG = "TRUE" *) reg [ depth : 0 ] w2 ;
always @ ( negedge reset_n or posedge clock ) if ( ~ reset_n ) begin
w1 <= { ( depth + 1 ) { 1'b0 } } ;
w2 <= { ( depth + 1 ) { 1'b0 } } ;
end
else begin
w1 <= din ;
w2 <= w1 ;
end
assign dout = w2 ;
endmodule
