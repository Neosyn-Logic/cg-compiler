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
module AsynchronousFIFO # ( parameter size = 1 , width = 1 , depth = 1 ) ( input din_clock , input dout_clock , input reset_n , input [ width - 1 : 0 ] din , input din_valid , output din_ready , output reg [ width - 1 : 0 ] dout , output reg dout_valid , input dout_ready ) ;
wire [ depth - 1 : 0 ] w1 ;
wire [ depth - 1 : 0 ] w2 ;
wire [ depth : 0 ] w3 , w4 , w5 , w6 ;
wire w7 , w8 ;
assign din_ready = ~ w7 ;
wire w9 = din_valid & ~ w7 ;
reg w10 ;
reg [ width - 1 : 0 ] w11 ;
reg w12 ;
wire [ width - 1 : 0 ] w13 ;
wire w14 = dout_valid & ~ dout_ready ;
wire w15 = ~ w8 & ~ ( ( w14 & w12 ) | ( w14 & w10 ) | ( w12 & w10 ) ) ;
PseudoDualPortRAM # ( . size ( 1 << depth ) , . width ( width ) , . depth ( depth ) ) w16 ( . wr_clock ( din_clock ) , . rd_clock ( dout_clock ) , . wr_address ( w2 ) , . data ( din ) , . data_valid ( w9 ) , . rd_address ( w1 ) , . q ( w13 ) ) ;
FIFO_Write_Controller # ( . depth ( depth ) ) w17 ( . reset_n ( reset_n ) , . wr_clock ( din_clock ) , . enable ( w9 ) , . rd_gray_sync ( w6 ) , . wr_address ( w2 ) , . wr_gray ( w3 ) , . full ( w7 ) ) ;
FIFO_Pointer_Sync # ( . depth ( depth ) ) w18 ( . reset_n ( reset_n ) , . clock ( din_clock ) , . din ( w4 ) , . dout ( w6 ) ) ;
FIFO_Read_Controller # ( . depth ( depth ) ) w19 ( . reset_n ( reset_n ) , . rd_clock ( dout_clock ) , . enable ( w15 ) , . wr_gray_sync ( w5 ) , . rd_address ( w1 ) , . rd_gray ( w4 ) , . empty ( w8 ) ) ;
FIFO_Pointer_Sync # ( . depth ( depth ) ) w20 ( . reset_n ( reset_n ) , . clock ( dout_clock ) , . din ( w3 ) , . dout ( w5 ) ) ;
always @ ( negedge reset_n or posedge dout_clock ) if ( ~ reset_n ) begin
dout <= { width { 1'b0 } } ;
dout_valid <= 1'b0 ;
w11 <= { width { 1'b0 } } ;
w12 <= 1'b0 ;
w10 <= 1'b0 ;
end
else begin
w10 <= w15 ;
if ( dout_valid && ! dout_ready ) begin
if ( w10 ) begin
w11 <= w13 ;
w12 <= 1'b1 ;
end
end
else if ( w12 ) begin
dout <= w11 ;
dout_valid <= 1'b1 ;
if ( w10 ) begin
w11 <= w13 ;
end
else begin
w12 <= 1'b0 ;
end
end
else if ( w10 ) begin
dout <= w13 ;
dout_valid <= 1'b1 ;
end
else begin
dout_valid <= 1'b0 ;
end
end
endmodule
