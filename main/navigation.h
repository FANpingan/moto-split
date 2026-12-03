#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef enum {
    NAVIGATION_DIRECTION_UNKNOWN = 0,
    NAVIGATION_DIRECTION_STRAIGHT = 1,
    NAVIGATION_DIRECTION_LEFT = 2,
    NAVIGATION_DIRECTION_RIGHT = 3,
    NAVIGATION_DIRECTION_SLIGHT_LEFT = 4,
    NAVIGATION_DIRECTION_SLIGHT_RIGHT = 5,
    NAVIGATION_DIRECTION_UTURN = 6,
    NAVIGATION_DIRECTION_ARRIVE = 7,
} navigation_direction_t;

typedef enum {
    NAVIGATION_LIGHT_NONE = 0,
    NAVIGATION_LIGHT_RED = 1,
    NAVIGATION_LIGHT_GREEN = 2,
    NAVIGATION_LIGHT_YELLOW = 3,
} navigation_light_state_t;

void navigation_init(void);
bool navigation_is_active(void);
