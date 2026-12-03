#pragma once

#include <stddef.h>
#include <stdint.h>

#include "esp_err.h"
#include "navigation.h"

#define MIRROR_WIDTH 240
#define MIRROR_HEIGHT 240
#define MIRROR_PIXEL_FORMAT_RGB565_BE 1

typedef struct {
    int x;
    int y;
    int width;
    int height;
    const uint8_t *data;
} mirror_display_tile_t;

esp_err_t mirror_display_init(void);
void mirror_display_status(const char *headline, const char *detail,
                           uint16_t accent);
esp_err_t mirror_display_draw_control_overlay(bool control_mode,
                                              bool zoom_adjust);
esp_err_t mirror_display_navigation(navigation_direction_t direction,
                                    uint32_t distance_m,
                                    uint16_t eta_minutes, bool arrived,
                                    navigation_light_state_t light_state,
                                    uint8_t light_seconds,
                                    const char *road);

size_t mirror_display_chunk_capacity(void);
esp_err_t mirror_display_draw_tile(int x, int y, int width, int height,
                                   const uint8_t *data, size_t size);
esp_err_t mirror_display_draw_tile_rgb332(int x, int y, int width, int height,
                                          const uint8_t *data, size_t size);
esp_err_t mirror_display_draw_tile_group_rgb332(
    const mirror_display_tile_t *tiles, size_t count);
esp_err_t mirror_display_draw_tile_group_rgb565(
    const mirror_display_tile_t *tiles, size_t count);
