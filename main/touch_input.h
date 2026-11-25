#pragma once

#include <stdbool.h>

#include "esp_err.h"

esp_err_t mirror_input_init(void);

/*
 * Called after a completed display frame. It redraws the small mode hint only
 * when an interaction changed the input state.
 */
void mirror_input_render_overlay_if_needed(void);
