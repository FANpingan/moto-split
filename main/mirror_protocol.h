#pragma once

#include <stdint.h>

#define MIRROR_PROTOCOL_MAGIC_0 'M'
#define MIRROR_PROTOCOL_MAGIC_1 'I'
#define MIRROR_PROTOCOL_MAGIC_2 'R'
#define MIRROR_PROTOCOL_MAGIC_3 'R'
#define MIRROR_PROTOCOL_VERSION 2
#define MIRROR_UDP_PROTOCOL_VERSION 4
#define MIRROR_HEADER_SIZE 20
#define MIRROR_UDP_HEADER_SIZE 32
#define MIRROR_PIXEL_FORMAT_RGB332 2
#define MIRROR_TILE_SIZE 20
#define MIRROR_TILE_RECORD_HEADER_SIZE 4
#define MIRROR_TILE_RECORD_DATA_SIZE \
    (MIRROR_TILE_SIZE * MIRROR_TILE_SIZE * sizeof(uint16_t))
#define MIRROR_TILE_RECORD_SIZE \
    (MIRROR_TILE_RECORD_HEADER_SIZE + MIRROR_TILE_RECORD_DATA_SIZE)

/*
 * Little-endian frame header:
 *   0  char[4]  "MIRR"
 *   4  uint16   protocol version
 *   6  uint16   width
 *   8  uint16   height
 *  10  uint16   pixel format
 *  12  uint32   sequence
 *  16  uint32   payload size
 *
 * Version 2 payload:
 *   uint32 record count
 *   repeated tile records:
 *     uint8 x, uint8 y, uint8 width, uint8 height
 *     width * height RGB565 pixels, high byte first
 *
 * UDP fast path (aggregated tile records):
 *   0  char[4]  "MIRU"
 *   4  uint16   protocol version = 4
 *   6  uint16   pixel format
 *   8  uint32   frame sequence
 *  12  uint8    datagram index
 *  13  uint8    datagram count
 *  14  uint16   record count in this datagram
 *  16  uint32   payload size
 *  20  uint32   viewport version
 *  24  uint32   session token
 *  28  uint16   Android reverse-control UDP port
 *  30  uint16   reserved
 *  32  repeated tile records:
 *        uint8 x, uint8 y, uint8 width, uint8 height
 *        width * height pixels
 *
 * Multiple records share one datagram. Only datagram boundaries are transport
 * details; a display tile is not sent as an individual UDP packet.
 */
