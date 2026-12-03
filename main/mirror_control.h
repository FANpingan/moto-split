#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef enum {
    MIRROR_CONTROL_PAN = 1,
    MIRROR_CONTROL_ZOOM = 2,
    MIRROR_CONTROL_RESET = 3,
    MIRROR_CONTROL_TAP = 4,
    MIRROR_CONTROL_SWIPE = 5,
    MIRROR_CONTROL_LONG_PRESS = 6,
    MIRROR_CONTROL_MODE_SWITCH = 7,
    MIRROR_CONTROL_REQUEST_KEYFRAME = 8,
    MIRROR_CONTROL_REQUEST_DATAGRAMS = 9,
    MIRROR_CONTROL_STREAM_TELEMETRY = 10,
} mirror_control_type_t;

#define MIRROR_CONTROL_MISSING_BITMAP_BYTES 28

void mirror_control_init(void);

/*
 * The peer is learned only from a valid video datagram. address_be uses the
 * network byte order returned by recvfrom(); phone_port uses host byte order.
 */
void mirror_control_set_peer(uint32_t address_be, uint16_t phone_port,
                             uint32_t session_token,
                             uint32_t viewport_version);

bool mirror_control_post(mirror_control_type_t type, float arg0, float arg1,
                         float arg2, float arg3, float arg4);

bool mirror_control_post_datagram_repair(
    uint32_t frame_sequence, uint16_t datagram_count, uint16_t missing_count,
    const uint8_t missing_bitmap[MIRROR_CONTROL_MISSING_BITMAP_BYTES]);

bool mirror_control_post_stream_telemetry(
    uint32_t frame_sequence, uint16_t datagram_count, uint16_t missing_count,
    uint32_t frame_us);
