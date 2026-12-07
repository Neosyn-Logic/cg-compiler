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
module FIFO_Read_Controller # ( parameter depth = 8 ) ( input reset_n , input rd_clock , input enable , input [ depth : 0 ] wr_gray_sync , output [ depth - 1 : 0 ] rd_address , output reg [ depth : 0 ] rd_gray , output reg empty ) ;
reg [ depth : 0 ] w1 ;
wire [ depth : 0 ] w2 = w1 + { { depth { 1'b0 } } , enable } ;
wire [ depth : 0 ] w3 = ( w2 >> 1 ) ^ w2 ;
assign rd_address = w1 [ depth - 1 : 0 ] ;
always @ ( negedge reset_n or posedge rd_clock ) if ( ~ reset_n ) begin
w1 <= { ( depth + 1 ) { 1'b0 } } ;
rd_gray <= { ( depth + 1 ) { 1'b0 } } ;
empty <= 1'b1 ;
end
else begin
w1 <= w2 ;
rd_gray <= w3 ;
empty <= ( w3 == wr_gray_sync ) ;
end
endmodule
