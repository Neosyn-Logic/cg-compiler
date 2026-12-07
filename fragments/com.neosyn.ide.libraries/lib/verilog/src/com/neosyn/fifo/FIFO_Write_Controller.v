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
module FIFO_Write_Controller # ( parameter depth = 8 ) ( input reset_n , input wr_clock , input enable , input [ depth : 0 ] rd_gray_sync , output [ depth - 1 : 0 ] wr_address , output reg [ depth : 0 ] wr_gray , output reg full ) ;
reg [ depth : 0 ] w1 ;
wire [ depth : 0 ] w2 = w1 + { { depth { 1'b0 } } , enable } ;
wire [ depth : 0 ] w3 = ( w2 >> 1 ) ^ w2 ;
localparam [ depth : 0 ] w4 = 3 << ( depth - 1 ) ;
assign wr_address = w1 [ depth - 1 : 0 ] ;
always @ ( negedge reset_n or posedge wr_clock ) if ( ~ reset_n ) begin
w1 <= { ( depth + 1 ) { 1'b0 } } ;
wr_gray <= { ( depth + 1 ) { 1'b0 } } ;
full <= 1'b0 ;
end
else begin
w1 <= w2 ;
wr_gray <= w3 ;
full <= ( w3 == ( rd_gray_sync ^ w4 ) ) ;
end
endmodule
