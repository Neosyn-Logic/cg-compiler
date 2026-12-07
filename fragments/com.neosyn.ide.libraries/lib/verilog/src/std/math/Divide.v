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
module Divide # ( parameter width = 32 , parameter use_hard = 0 ) ( input clock , input reset_n , input [ width - 1 : 0 ] a , input a_valid , output a_ready , input [ width - 1 : 0 ] b , input b_valid , output b_ready , output reg [ width - 1 : 0 ] q , output reg q_valid , input q_ready ) ;
localparam w1 = 3'd0 , w2 = 3'd1 , w3 = 3'd2 , w4 = 3'd3 , w5 = 3'd4 ;
reg [ 2 : 0 ] w6 ;
reg [ width - 1 : 0 ] w7 , w8 ;
reg w9 , w10 ;
assign a_ready = ( w6 == w1 ) & ~ w9 ;
assign b_ready = ( w6 == w1 ) & ~ w10 ;
generate if ( use_hard != 0 ) begin
: w11 wire signed [ width - 1 : 0 ] w12 = $signed ( w7 ) / $signed ( w8 ) ;
always @ ( negedge reset_n or posedge clock ) begin
if ( ~ reset_n ) begin
q <= { width { 1'b0 } } ;
q_valid <= 1'b0 ;
w9 <= 1'b0 ;
w10 <= 1'b0 ;
w6 <= w1 ;
end
else begin
case ( w6 ) w1 : begin
if ( a_valid & a_ready ) begin
w7 <= a ;
w9 <= 1'b1 ;
end
if ( b_valid & b_ready ) begin
w8 <= b ;
w10 <= 1'b1 ;
end
if ( w9 & w10 ) begin
w9 <= 1'b0 ;
w10 <= 1'b0 ;
q <= ( w8 == { width { 1'b0 } } ) ? { width { 1'b0 } } : w12 ;
q_valid <= 1'b1 ;
w6 <= w3 ;
end
end
w3 : if ( q_ready ) begin
q_valid <= 1'b0 ;
w6 <= w1 ;
end
default : w6 <= w1 ;
endcase
end
end
end
else begin
: w13 localparam w14 = width + 1 ;
localparam w15 = $clog2 ( width + 2 ) ;
reg [ width : 0 ] w16 ;
reg [ width : 0 ] w17 ;
reg [ width + 1 : 0 ] w18 ;
reg [ width : 0 ] w19 ;
reg w20 ;
reg [ w15 - 1 : 0 ] w21 ;
wire [ width : 0 ] w22 = w7 [ width - 1 ] ? ( ~ { w7 [ width - 1 ] , w7 } + 1'b1 ) : { 1'b0 , w7 } ;
wire [ width : 0 ] w23 = w8 [ width - 1 ] ? ( ~ { w8 [ width - 1 ] , w8 } + 1'b1 ) : { 1'b0 , w8 } ;
wire w24 = w7 [ width - 1 ] ^ w8 [ width - 1 ] ;
reg w25 ;
wire w26 = ( ( w17 & ( w17 - 1'b1 ) ) == { ( width + 1 ) { 1'b0 } } ) ;
integer w27 ;
reg [ w15 - 1 : 0 ] w28 ;
always @ ( * ) begin
w28 = { w15 { 1'b0 } } ;
for ( w27 = 0 ;
w27 <= width ;
w27 = w27 + 1 ) if ( w17 [ w27 ] ) w28 = w27 [ w15 - 1 : 0 ] ;
end
wire [ width + 1 : 0 ] w29 = { w18 [ width : 0 ] , w16 [ width ] } ;
wire [ width + 1 : 0 ] w30 = w29 - { 1'b0 , w17 } ;
wire w31 = ( w29 >= { 1'b0 , w17 } ) ;
wire [ width : 0 ] w32 = { w19 [ width - 1 : 0 ] , w31 } ;
always @ ( negedge reset_n or posedge clock ) begin
if ( ~ reset_n ) begin
q <= { width { 1'b0 } } ;
q_valid <= 1'b0 ;
w9 <= 1'b0 ;
w10 <= 1'b0 ;
w6 <= w1 ;
end
else begin
case ( w6 ) w1 : begin
if ( a_valid & a_ready ) begin
w7 <= a ;
w9 <= 1'b1 ;
end
if ( b_valid & b_ready ) begin
w8 <= b ;
w10 <= 1'b1 ;
end
if ( w9 & w10 ) begin
w9 <= 1'b0 ;
w10 <= 1'b0 ;
w20 <= w24 ;
w25 <= ( w8 == { width { 1'b0 } } ) ;
w16 <= w22 ;
w17 <= w23 ;
w6 <= w4 ;
end
end
w4 : begin
if ( w25 ) begin
q <= { width { 1'b0 } } ;
q_valid <= 1'b1 ;
w6 <= w3 ;
end
else if ( w26 ) begin
w19 <= w16 >> w28 ;
w6 <= w5 ;
end
else begin
w18 <= { ( width + 2 ) { 1'b0 } } ;
w19 <= { ( width + 1 ) { 1'b0 } } ;
w21 <= w14 [ w15 - 1 : 0 ] ;
w6 <= w2 ;
end
end
w2 : begin
w18 <= w31 ? w30 : w29 ;
w16 <= w16 << 1 ;
w19 <= w32 ;
w21 <= w21 - 1'b1 ;
if ( w21 == { { ( w15 - 1 ) { 1'b0 } } , 1'b1 } ) begin
w6 <= w5 ;
end
end
w5 : begin
q <= w20 ? ( ~ w19 [ width - 1 : 0 ] + 1'b1 ) : w19 [ width - 1 : 0 ] ;
q_valid <= 1'b1 ;
w6 <= w3 ;
end
w3 : if ( q_ready ) begin
q_valid <= 1'b0 ;
w6 <= w1 ;
end
default : w6 <= w1 ;
endcase
end
end
end
endgenerate
endmodule
