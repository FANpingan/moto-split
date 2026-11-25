#include "touch_input.h"

#include <math.h>
#include <stdint.h>
#include <stdlib.h>

#include "driver/gpio.h"
#include "driver/i2c_master.h"
#include "esp_check.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "mirror_control.h"
#include "mirror_display.h"

#define TOUCH_I2C_PORT I2C_NUM_0
#define TOUCH_SDA_GPIO GPIO_NUM_4
#define TOUCH_SCL_GPIO GPIO_NUM_5
#define TOUCH_RST_GPIO GPIO_NUM_1
#define TOUCH_INT_GPIO GPIO_NUM_0
#define TOUCH_I2C_ADDRESS 0x15
#define TOUCH_I2C_TIMEOUT_MS 30
#define TOUCH_SCREEN_MAX_COORDINATE 239

#define TOUCH_SAMPLE_INTERVAL_MS 15
#define PAN_SEND_INTERVAL_US (25LL * 1000)
#define ZOOM_SEND_INTERVAL_US (25LL * 1000)
#define MOVE_THRESHOLD_PX 8
#define SWIPE_THRESHOLD_PX 30
#define TAP_MAX_MOVEMENT_PX 14
#define TAP_MAX_DURATION_MS 700
#define DOUBLE_TAP_WINDOW_MS 300
#define PENDING_TAP_DELAY_MS 340
#define VIEW_TO_CONTROL_LONG_PRESS_MS 5000
#define CONTROL_LONG_PRESS_MS 750
#define ZONE_TAP_RADIUS_PX 28
#define ZOOM_ZONE_X 168
#define ZOOM_ZONE_Y 70
#define CIRCLE_CENTER_X 120
#define CIRCLE_CENTER_Y 120
#define CIRCLE_RADIUS_SQUARED (118 * 118)
#define OVERLAY_VISIBLE_MS 1800

typedef enum {
    TOUCH_ZONE_NONE = 0,
    TOUCH_ZONE_ZOOM,
} touch_zone_t;

static const char *TAG = "mirror_input";
static i2c_master_bus_handle_t s_i2c_bus;
static i2c_master_dev_handle_t s_touch;

static bool s_pressed;
static bool s_moved;
static bool s_control_mode = true;
static bool s_zoom_adjust;
static touch_zone_t s_start_zone;
static uint16_t s_start_x;
static uint16_t s_start_y;
static uint16_t s_current_x;
static uint16_t s_current_y;
static uint16_t s_last_pan_x;
static uint16_t s_last_pan_y;
static int64_t s_press_started_us;
static int64_t s_last_touch_activity_us;
static int64_t s_last_pan_us;
static int64_t s_last_zoom_us;
static int64_t s_last_tap_us;
static int64_t s_pending_tap_due_us;
static bool s_has_last_tap;
static bool s_tap_pending;
static bool s_tap_sequence_candidate;
static uint8_t s_tap_sequence_count;
static uint16_t s_pending_tap_x;
static uint16_t s_pending_tap_y;
static volatile bool s_overlay_dirty = true;
static volatile int64_t s_overlay_until_us;
static int64_t s_last_overlay_draw_us;

static esp_err_t touch_read_registers(uint8_t reg, uint8_t *data,
                                      size_t length)
{
    ESP_RETURN_ON_FALSE(s_touch != NULL && data != NULL && length > 0,
                        ESP_ERR_INVALID_STATE, TAG,
                        "touch device is not ready");
    return i2c_master_transmit_receive(s_touch, &reg, sizeof(reg), data,
                                       length, TOUCH_I2C_TIMEOUT_MS);
}

static bool in_circle(int x, int y)
{
    int dx = x - CIRCLE_CENTER_X;
    int dy = y - CIRCLE_CENTER_Y;
    return dx * dx + dy * dy <= CIRCLE_RADIUS_SQUARED;
}

static touch_zone_t zone_for(int x, int y)
{
    int zoom_dx = x - ZOOM_ZONE_X;
    int zoom_dy = y - ZOOM_ZONE_Y;
    if (zoom_dx * zoom_dx + zoom_dy * zoom_dy <=
        ZONE_TAP_RADIUS_PX * ZONE_TAP_RADIUS_PX) {
        return TOUCH_ZONE_ZOOM;
    }
    return TOUCH_ZONE_NONE;
}

static void mark_overlay_visible(void)
{
    s_overlay_dirty = true;
    s_overlay_until_us =
        esp_timer_get_time() + OVERLAY_VISIBLE_MS * 1000LL;
}

static void set_mode(bool control_mode)
{
    if (s_control_mode == control_mode) {
        return;
    }
    s_control_mode = control_mode;
    s_zoom_adjust = false;
    s_tap_pending = false;
    s_has_last_tap = false;
    s_tap_sequence_count = 0;
    mark_overlay_visible();
    mirror_control_post(MIRROR_CONTROL_MODE_SWITCH,
                        control_mode ? 1.0f : 0.0f, 0.0f, 0.0f, 0.0f,
                        0.0f);
    ESP_LOGI(TAG, "mode=%s", control_mode ? "CONTROL" : "VIEW");
}

static void toggle_zoom_adjust(void)
{
    s_zoom_adjust = !s_zoom_adjust;
    s_tap_pending = false;
    s_has_last_tap = false;
    mark_overlay_visible();
    ESP_LOGI(TAG, "zoom adjustment=%s",
             s_zoom_adjust ? "enabled" : "disabled");
}

static void post_remote_tap(uint16_t x, uint16_t y)
{
    mirror_control_post(MIRROR_CONTROL_TAP, x, y, 0.0f, 0.0f, 0.0f);
}

static void process_pending_tap(int64_t now_us)
{
    if (!s_tap_pending || now_us < s_pending_tap_due_us) {
        return;
    }
    s_tap_pending = false;
    s_has_last_tap = false;
    s_tap_sequence_count = 0;
    post_remote_tap(s_pending_tap_x, s_pending_tap_y);
}

static void begin_gesture(uint16_t x, uint16_t y, int64_t now_us)
{
    s_pressed = true;
    s_moved = false;
    s_start_x = x;
    s_start_y = y;
    s_current_x = x;
    s_current_y = y;
    s_last_pan_x = x;
    s_last_pan_y = y;
    s_press_started_us = now_us;
    s_last_touch_activity_us = now_us;
    s_last_pan_us = now_us;
    s_last_zoom_us = now_us;
    s_start_zone = in_circle(x, y) ? zone_for(x, y) : TOUCH_ZONE_NONE;
    s_tap_sequence_candidate =
        !s_control_mode && !s_zoom_adjust &&
        s_has_last_tap &&
        now_us - s_last_tap_us <= DOUBLE_TAP_WINDOW_MS * 1000LL;
    if (s_tap_sequence_candidate) {
        s_tap_pending = false;
    }
}

static void handle_move(uint16_t x, uint16_t y, int64_t now_us)
{
    s_current_x = x;
    s_current_y = y;
    int total_dx = (int)x - (int)s_start_x;
    int total_dy = (int)y - (int)s_start_y;
    if (abs(total_dx) >= MOVE_THRESHOLD_PX ||
        abs(total_dy) >= MOVE_THRESHOLD_PX) {
        s_moved = true;
    }

    if (s_start_zone != TOUCH_ZONE_NONE) {
        return;
    }

    if (s_zoom_adjust) {
        int delta_y = (int)s_last_pan_y - (int)y;
        if (abs(delta_y) >= 3 &&
            now_us - s_last_zoom_us >= ZOOM_SEND_INTERVAL_US) {
            float ratio = powf(2.0f, (float)delta_y / 90.0f);
            mirror_control_post(
                MIRROR_CONTROL_ZOOM, ratio, (float)s_start_x,
                (float)s_start_y, 0.0f, 0.0f);
            s_last_zoom_us = now_us;
            s_last_pan_y = y;
            mark_overlay_visible();
        }
        return;
    }

    if (!s_control_mode && s_moved &&
        now_us - s_last_pan_us >= PAN_SEND_INTERVAL_US) {
        int dx = (int)x - (int)s_last_pan_x;
        int dy = (int)y - (int)s_last_pan_y;
        if (dx != 0 || dy != 0) {
            mirror_control_post(MIRROR_CONTROL_PAN, (float)dx, (float)dy,
                                0.0f, 0.0f, 0.0f);
        }
        s_last_pan_x = x;
        s_last_pan_y = y;
        s_last_pan_us = now_us;
    }
}

static void finish_gesture(int64_t now_us)
{
    int dx = (int)s_current_x - (int)s_start_x;
    int dy = (int)s_current_y - (int)s_start_y;
    int64_t duration_ms = (now_us - s_press_started_us) / 1000;
    bool small_motion = abs(dx) <= TAP_MAX_MOVEMENT_PX &&
                        abs(dy) <= TAP_MAX_MOVEMENT_PX;
    bool swipe = abs(dx) >= SWIPE_THRESHOLD_PX ||
                 abs(dy) >= SWIPE_THRESHOLD_PX;

    if (s_start_zone == TOUCH_ZONE_ZOOM && small_motion) {
        toggle_zoom_adjust();
        return;
    }
    if (s_control_mode) {
        if (s_zoom_adjust) {
            return;
        }
        if (small_motion &&
            duration_ms >= VIEW_TO_CONTROL_LONG_PRESS_MS) {
            set_mode(false);
            return;
        }
        if (swipe) {
            mirror_control_post(MIRROR_CONTROL_SWIPE, s_start_x, s_start_y,
                                s_current_x, s_current_y,
                                (float)(duration_ms > 2000 ? 2000 :
                                        duration_ms));
        } else if (small_motion &&
                   duration_ms >= CONTROL_LONG_PRESS_MS) {
            mirror_control_post(MIRROR_CONTROL_LONG_PRESS,
                                s_current_x, s_current_y, 900.0f, 0.0f,
                                0.0f);
        } else if (small_motion &&
                   duration_ms <= TAP_MAX_DURATION_MS) {
            post_remote_tap(s_current_x, s_current_y);
        }
        return;
    }

    if (s_zoom_adjust) {
        s_zoom_adjust = false;
        mark_overlay_visible();
        return;
    }
    if (swipe) {
        return;
    }
    if (!small_motion) {
        return;
    }
    if (duration_ms > TAP_MAX_DURATION_MS) {
        return;
    }

    if (s_tap_sequence_candidate) {
        s_tap_pending = false;
        s_zoom_adjust = false;
        ++s_tap_sequence_count;
        if (s_tap_sequence_count >= 3) {
            set_mode(true);
            ESP_LOGI(TAG, "view mode exited by triple tap");
            return;
        }
        s_last_tap_us = now_us;
        s_has_last_tap = true;
        mirror_control_post(MIRROR_CONTROL_RESET, 0.0f, 0.0f, 0.0f,
                            0.0f, 0.0f);
        mark_overlay_visible();
        ESP_LOGI(TAG, "viewport reset by double tap");
        return;
    }

    s_tap_sequence_count = 1;
    s_last_tap_us = now_us;
    s_has_last_tap = true;
    s_tap_pending = true;
    s_pending_tap_x = s_current_x;
    s_pending_tap_y = s_current_y;
    s_pending_tap_due_us =
        now_us + PENDING_TAP_DELAY_MS * 1000LL;
}

static void touch_task(void *argument)
{
    (void)argument;
    TickType_t last_wake = xTaskGetTickCount();
    bool logged_read_error = false;
    for (;;) {
        int64_t now_us = esp_timer_get_time();
        process_pending_tap(now_us);

        uint8_t data[6];
        esp_err_t err = touch_read_registers(0x01, data, sizeof(data));
        if (err == ESP_OK) {
            if (logged_read_error) {
                ESP_LOGI(TAG, "touch reads recovered");
                logged_read_error = false;
            }
            bool pressed = data[1] > 0;
            uint16_t x = (uint16_t)(((data[2] & 0x0F) << 8) | data[3]);
            uint16_t y = (uint16_t)(((data[4] & 0x0F) << 8) | data[5]);
            bool coordinates_valid =
                x <= TOUCH_SCREEN_MAX_COORDINATE &&
                y <= TOUCH_SCREEN_MAX_COORDINATE;
            if (pressed) {
                if (coordinates_valid) {
                    s_last_touch_activity_us = now_us;
                    if (!s_pressed) {
                        begin_gesture(x, y, now_us);
                    } else {
                        handle_move(x, y, now_us);
                    }
                }
            } else if (s_pressed) {
                /*
                 * The controller can report stale/out-of-range coordinates on
                 * the release sample. Always terminate the gesture so a bad
                 * final sample cannot leave the touch state machine stuck.
                 */
                finish_gesture(now_us);
                s_pressed = false;
            }
        } else if (!logged_read_error) {
            ESP_LOGW(TAG, "touch read failed: %s", esp_err_to_name(err));
            logged_read_error = true;
        }
        if (s_pressed &&
            now_us - s_last_touch_activity_us > 1200LL * 1000) {
            ESP_LOGW(TAG,
                     "touch state reset after %.1f s without valid samples",
                     (now_us - s_last_touch_activity_us) / 1000000.0);
            s_pressed = false;
            s_moved = false;
            s_tap_sequence_candidate = false;
        }
        process_pending_tap(esp_timer_get_time());
        vTaskDelayUntil(&last_wake, pdMS_TO_TICKS(TOUCH_SAMPLE_INTERVAL_MS));
    }
}

esp_err_t mirror_input_init(void)
{
    gpio_config_t reset_config = {
        .pin_bit_mask = 1ULL << TOUCH_RST_GPIO,
        .mode = GPIO_MODE_OUTPUT,
        .pull_up_en = GPIO_PULLUP_DISABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    ESP_RETURN_ON_ERROR(gpio_config(&reset_config), TAG,
                        "touch reset GPIO config failed");
    ESP_RETURN_ON_ERROR(gpio_set_level(TOUCH_RST_GPIO, 0), TAG,
                        "touch reset low failed");
    vTaskDelay(pdMS_TO_TICKS(12));
    ESP_RETURN_ON_ERROR(gpio_set_level(TOUCH_RST_GPIO, 1), TAG,
                        "touch reset high failed");
    vTaskDelay(pdMS_TO_TICKS(300));

    gpio_config_t int_config = {
        .pin_bit_mask = 1ULL << TOUCH_INT_GPIO,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    ESP_RETURN_ON_ERROR(gpio_config(&int_config), TAG,
                        "touch interrupt GPIO config failed");

    i2c_master_bus_config_t bus_config = {
        .i2c_port = TOUCH_I2C_PORT,
        .sda_io_num = TOUCH_SDA_GPIO,
        .scl_io_num = TOUCH_SCL_GPIO,
        .clk_source = I2C_CLK_SRC_DEFAULT,
        .glitch_ignore_cnt = 7,
        .flags.enable_internal_pullup = true,
    };
    ESP_RETURN_ON_ERROR(i2c_new_master_bus(&bus_config, &s_i2c_bus), TAG,
                        "touch I2C bus init failed");
    ESP_RETURN_ON_ERROR(i2c_master_probe(s_i2c_bus, TOUCH_I2C_ADDRESS, 50),
                        TAG, "CST816D probe failed");

    i2c_device_config_t device_config = {
        .dev_addr_length = I2C_ADDR_BIT_LEN_7,
        .device_address = TOUCH_I2C_ADDRESS,
        .scl_speed_hz = 400000,
    };
    ESP_RETURN_ON_ERROR(i2c_master_bus_add_device(s_i2c_bus, &device_config,
                                                  &s_touch),
                        TAG, "touch I2C device add failed");

    uint8_t keep_awake[] = {0xFE, 0xFF};
    esp_err_t err =
        i2c_master_transmit(s_touch, keep_awake, sizeof(keep_awake),
                            TOUCH_I2C_TIMEOUT_MS);
    if (err != ESP_OK) {
        ESP_LOGW(TAG, "disable touch low-power mode failed: %s",
                 esp_err_to_name(err));
    }

    BaseType_t created =
        xTaskCreate(touch_task, "mirror_touch", 4096, NULL, 7, NULL);
    ESP_RETURN_ON_FALSE(created == pdPASS, ESP_ERR_NO_MEM, TAG,
                        "touch task creation failed");
    s_overlay_until_us = esp_timer_get_time() + OVERLAY_VISIBLE_MS * 1000LL;
    ESP_LOGI(TAG,
             "CST816D ready: single touch, SDA=4 SCL=5 RST=1 INT=0");
    return ESP_OK;
}

void mirror_input_render_overlay_if_needed(void)
{
    int64_t now_us = esp_timer_get_time();
    if (!s_overlay_dirty || now_us > s_overlay_until_us ||
        now_us - s_last_overlay_draw_us < 100LL * 1000) {
        return;
    }
    s_last_overlay_draw_us = now_us;
    if (mirror_display_draw_control_overlay(s_control_mode,
                                            s_zoom_adjust) ==
        ESP_OK) {
        s_overlay_dirty = false;
    }
}
