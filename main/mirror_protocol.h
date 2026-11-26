#pragma once

#include <stdint.h>

#define MIRROR_PROTOCOL_MAGIC_0 'M'
#define MIRROR_PROTOCOL_MAGIC_1 'I'
#define MIRROR_PROTOCOL_MAGIC_2 'R'
#define MIRROR_PROTOCOL_MAGIC_3 'R'
#define MIRROR_PROTOCOL_VERSION 2
#define MIRROR_UDP_PROTOCOL_VERSION 5
#define MIRROR_UDP_PROTOCOL_VERSION_LEGACY 4
#define MIRROR_HEADER_SIZE 20
#define MIRROR_UDP_HEADER_SIZE 32
#define MIRROR_PIXEL_FORMAT_RGB332 2
#define MIRROR_TILE_SIZE 20
#define MIRROR_TILE_RECORD_HEADER_SIZE 4
#define MIRROR_UDP_TILE_HEADER_SIZE 5
#define MIRROR_UDP_MAX_RECORDS_PER_DATAGRAM 16
#define MIRROR_UDP_TILE_ENCODING_RAW 0
#define MIRROR_UDP_TILE_ENCODING_SOLID 1
#define MIRROR_UDP_TILE_ENCODING_PALETTE_2 2
#define MIRROR_UDP_TILE_ENCODING_PALETTE_4 3
#define MIRROR_UDP_TILE_ENCODING_PALETTE_8 4
#define MIRROR_UDP_TILE_ENCODING_PALETTE_16 5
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
 *   4  uint16   protocol version = 5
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
 *  32  repeated variable-length tile records:
 *        uint8 x, uint8 y, uint8 width, uint8 height, uint8 encoding
 *        then encoding-specific data
 *
 * Multiple records share one datagram. Only datagram boundaries are transport
 * details; a display tile is not sent as an individual UDP packet.
 *
 * Version 5 tile encodings:
 *   0 RAW:      width * height RGB332 or RGB565 pixels
 *   1 SOLID:    one RGB332 color
 *   2..5 PAL:   2, 4, 8 or 16 RGB332 colors followed by packed indices
 *               (1, 2, 3 or 4 bits per pixel, least-significant bit first)
 *
 * Version 4 fixed-size RGB332/RGB565 records remain accepted so a newly
 * flashed device can still receive frames from the previous Android build.
 */
