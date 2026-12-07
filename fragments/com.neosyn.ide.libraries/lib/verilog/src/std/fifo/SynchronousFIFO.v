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
module SynchronousFIFO # ( parameter size = 1 , width = 1 , depth = 1 ) ( input clock , input reset_n , input [ width - 1 : 0 ] din , input din_valid , output din_ready , output reg [ width - 1 : 0 ] dout , output reg dout_valid , input dout_ready , output almost_full ) ;
reg [ depth - 1 : 0 ] w1 , w2 ;
reg [ depth : 0 ] w3 ;
reg w4 ;
reg [ depth : 0 ] w5 ;
reg w6 , w7 , w8 ;
wire [ width - 1 : 0 ] w9 ;
wire w10 = dout_valid && dout_ready ;
wire w11 = ! dout_valid || w10 ;
wire w12 = w11 && w4 ;
wire w13 = din_valid && din_ready ;
wire w14 = w11 && w13 && w8 ;
wire w15 = w13 && ! w14 ;
assign din_ready = w6 ;
assign almost_full = w7 ;
wire w16 = w13 && ! w10 ;
wire w17 = w10 && ! w13 ;
wire [ depth - 1 : 0 ] w18 = ( w1 == size - 1 ) ? { depth { 1'b0 } } : w1 + 1'b1 ;
wire [ depth - 1 : 0 ] w19 = ( w2 == size - 1 ) ? { depth { 1'b0 } } : w2 + 1'b1 ;
PseudoDualPortRAM # ( . size ( size ) , . width ( width ) , . depth ( depth ) ) w20 ( . rd_clock ( clock ) , . wr_clock ( clock ) , . rd_address ( w12 ? w18 : w1 ) , . wr_address ( w2 ) , . data ( din ) , . data_valid ( w15 ) , . q ( w9 ) ) ;
always @ ( negedge reset_n or posedge clock ) begin
if ( ~ reset_n ) begin
w1 <= { depth { 1'b0 } } ;
w2 <= { depth { 1'b0 } } ;
w3 <= { ( depth + 1 ) { 1'b0 } } ;
w4 <= 1'b0 ;
w5 <= { ( depth + 1 ) { 1'b0 } } ;
w6 <= size > 0 ;
w7 <= 3 > size ;
w8 <= 1'b1 ;
dout <= { width { 1'b0 } } ;
dout_valid <= 1'b0 ;
end
else begin
if ( w12 ) begin
dout <= w9 ;
dout_valid <= 1'b1 ;
w1 <= w18 ;
end
else if ( w14 ) begin
dout <= din ;
dout_valid <= 1'b1 ;
end
else if ( w10 ) begin
dout_valid <= 1'b0 ;
end
if ( w15 ) begin
w2 <= w19 ;
end
w3 <= w3 + w15 - w12 ;
w4 <= w12 ? w3 != 1 : ! w8 ;
if ( w16 ) begin
w5 <= w5 + 1'b1 ;
w6 <= ( w5 + 2 <= size ) ;
w7 <= w5 + 4 > size ;
end
else if ( w17 ) begin
w5 <= w5 - 1'b1 ;
w6 <= 1'b1 ;
w7 <= w5 + 2 > size ;
end
if ( w15 && ! w12 ) w8 <= 1'b0 ;
else if ( w12 && ! w15 ) w8 <= w3 == 1 ;
end
end
endmodule
