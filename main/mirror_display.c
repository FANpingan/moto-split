#include "mirror_display.h"

#include <ctype.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>

#include "driver/gpio.h"
#include "driver/spi_master.h"
#include "esp_check.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "sdkconfig.h"

#define LCD_SCLK_GPIO GPIO_NUM_6
#define LCD_MOSI_GPIO GPIO_NUM_7
#define LCD_DC_GPIO GPIO_NUM_2
#define LCD_CS_GPIO GPIO_NUM_10
#define LCD_BACKLIGHT_GPIO GPIO_NUM_3

#define LCD_HOST SPI2_HOST
#define LCD_PIXEL_CLOCK_HZ (40 * 1000 * 1000)
#define MIRROR_BAND_ROWS 20
#define LCD_MAX_BAND_BYTES (MIRROR_WIDTH * MIRROR_BAND_ROWS * sizeof(uint16_t))

#define COLOR_BG 0x0861
#define COLOR_PANEL 0x10C6
#define COLOR_WHITE 0xEF7D
#define COLOR_MUTED 0x7C10
#define COLOR_ICE 0x76FD
#define COLOR_GREEN 0x5EE9
#define COLOR_RED 0xF9C7
#define COLOR_YELLOW 0xFF43

static const char *TAG = "mirror_display";

static spi_device_handle_t s_lcd;
static uint8_t *s_band_buffer;
static uint16_t s_rgb332_lut[256];
static SemaphoreHandle_t s_display_mutex;

static bool display_lock(void)
{
    return s_display_mutex != NULL &&
           xSemaphoreTakeRecursive(s_display_mutex, portMAX_DELAY) == pdTRUE;
}

static void display_unlock(void)
{
    xSemaphoreGiveRecursive(s_display_mutex);
}

static const uint8_t FONT_8X8[43][8] = {
    {0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00}, /* SPACE */
    {0x00, 0x04, 0x0A, 0x0A, 0x0E, 0x09, 0x00, 0x00}, /* A */
    {0x00, 0x1E, 0x12, 0x0E, 0x12, 0x1E, 0x00, 0x00}, /* B */
    {0x00, 0x06, 0x01, 0x01, 0x01, 0x06, 0x00, 0x00}, /* C */
    {0x00, 0x07, 0x09, 0x09, 0x09, 0x07, 0x00, 0x00}, /* D */
    {0x00, 0x0E, 0x02, 0x0E, 0x02, 0x0E, 0x00, 0x00}, /* E */
    {0x00, 0x0E, 0x02, 0x0E, 0x02, 0x02, 0x00, 0x00}, /* F */
    {0x00, 0x0E, 0x01, 0x0D, 0x09, 0x0E, 0x00, 0x00}, /* G */
    {0x00, 0x09, 0x09, 0x0F, 0x09, 0x09, 0x00, 0x00}, /* H */
    {0x00, 0x0E, 0x04, 0x04, 0x04, 0x0E, 0x00, 0x00}, /* I */
    {0x00, 0x0E, 0x08, 0x08, 0x08, 0x0E, 0x00, 0x00}, /* J */
    {0x00, 0x0A, 0x06, 0x06, 0x06, 0x0A, 0x00, 0x00}, /* K */
    {0x00, 0x02, 0x02, 0x02, 0x02, 0x0E, 0x00, 0x00}, /* L */
    {0x00, 0x06, 0x06, 0x0B, 0x09, 0x09, 0x00, 0x00}, /* M */
    {0x00, 0x09, 0x0B, 0x0B, 0x0D, 0x09, 0x00, 0x00}, /* N */
    {0x00, 0x06, 0x09, 0x09, 0x09, 0x06, 0x00, 0x00}, /* O */
    {0x00, 0x1E, 0x12, 0x0E, 0x02, 0x02, 0x00, 0x00}, /* P */
    {0x00, 0x06, 0x09, 0x09, 0x09, 0x06, 0x0C, 0x00}, /* Q */
    {0x00, 0x0E, 0x0A, 0x06, 0x0A, 0x0A, 0x00, 0x00}, /* R */
    {0x00, 0x1E, 0x02, 0x0C, 0x10, 0x1E, 0x00, 0x00}, /* S */
    {0x00, 0x1F, 0x04, 0x04, 0x04, 0x04, 0x00, 0x00}, /* T */
    {0x00, 0x09, 0x09, 0x09, 0x09, 0x07, 0x00, 0x00}, /* U */
    {0x00, 0x0A, 0x0A, 0x0A, 0x0A, 0x04, 0x00, 0x00}, /* V */
    {0x00, 0x09, 0x09, 0x0B, 0x0F, 0x09, 0x00, 0x00}, /* W */
    {0x00, 0x09, 0x06, 0x02, 0x06, 0x09, 0x00, 0x00}, /* X */
    {0x00, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x00, 0x00}, /* Y */
    {0x00, 0x07, 0x04, 0x02, 0x01, 0x0F, 0x00, 0x00}, /* Z */
    {0x00, 0x06, 0x0D, 0x0F, 0x0B, 0x06, 0x00, 0x00}, /* 0 */
    {0x00, 0x06, 0x04, 0x04, 0x04, 0x0E, 0x00, 0x00}, /* 1 */
    {0x00, 0x0E, 0x0A, 0x08, 0x04, 0x0E, 0x00, 0x00}, /* 2 */
    {0x00, 0x0E, 0x08, 0x0C, 0x08, 0x0E, 0x00, 0x00}, /* 3 */
    {0x00, 0x06, 0x06, 0x05, 0x0F, 0x04, 0x00, 0x00}, /* 4 */
    {0x00, 0x0E, 0x02, 0x0E, 0x08, 0x06, 0x00, 0x00}, /* 5 */
    {0x00, 0x0E, 0x01, 0x0F, 0x09, 0x06, 0x00, 0x00}, /* 6 */
    {0x00, 0x07, 0x04, 0x02, 0x02, 0x01, 0x00, 0x00}, /* 7 */
    {0x00, 0x0F, 0x09, 0x06, 0x09, 0x0F, 0x00, 0x00}, /* 8 */
    {0x00, 0x06, 0x09, 0x0F, 0x08, 0x07, 0x00, 0x00}, /* 9 */
    {0x00, 0x00, 0x00, 0x00, 0x00, 0x04, 0x00, 0x00}, /* . */
    {0x00, 0x00, 0x04, 0x00, 0x00, 0x04, 0x00, 0x00}, /* : */
    {0x00, 0x00, 0x00, 0x06, 0x00, 0x00, 0x00, 0x00}, /* - */
    {0x08, 0x04, 0x04, 0x02, 0x02, 0x01, 0x01, 0x00}, /* / */
    {0x0F, 0x0F, 0x04, 0x02, 0x1E, 0x1D, 0x00, 0x00}, /* % */
    {0x00, 0x04, 0x04, 0x1F, 0x04, 0x04, 0x00, 0x00}, /* + */
};

static esp_err_t lcd_send_bytes(const uint8_t *data, size_t size, bool data_mode)
{
    ESP_RETURN_ON_FALSE(s_lcd != NULL && data != NULL && size > 0 &&
                            size <= LCD_MAX_BAND_BYTES,
                        ESP_ERR_INVALID_ARG, TAG, "invalid LCD transfer");
    ESP_RETURN_ON_ERROR(gpio_set_level(LCD_DC_GPIO, data_mode), TAG,
                        "set LCD DC failed");
    spi_transaction_t transaction = {
        .length = size * 8,
        .tx_buffer = data,
    };
    return spi_device_polling_transmit(s_lcd, &transaction);
}

static esp_err_t lcd_cmd(uint8_t command)
{
    return lcd_send_bytes(&command, 1, false);
}

static esp_err_t lcd_cmd_data(uint8_t command, const uint8_t *data, size_t size)
{
    ESP_RETURN_ON_ERROR(lcd_cmd(command), TAG, "LCD command 0x%02X failed",
                        command);
    if (size > 0) {
        return lcd_send_bytes(data, size, true);
    }
    return ESP_OK;
}

static esp_err_t lcd_cmd_byte(uint8_t command, uint8_t value)
{
    return lcd_cmd_data(command, &value, 1);
}

static esp_err_t lcd_set_window(int x1, int y1, int x2, int y2)
{
    uint8_t columns[] = {
        (uint8_t)(x1 >> 8), (uint8_t)x1,
        (uint8_t)(x2 >> 8), (uint8_t)x2,
    };
    uint8_t rows[] = {
        (uint8_t)(y1 >> 8), (uint8_t)y1,
        (uint8_t)(y2 >> 8), (uint8_t)y2,
    };
    ESP_RETURN_ON_ERROR(lcd_cmd_data(0x2A, columns, sizeof(columns)), TAG,
                        "set LCD columns failed");
    return lcd_cmd_data(0x2B, rows, sizeof(rows));
}

static void put_color(uint8_t *buffer, size_t pixel, uint16_t color)
{
    buffer[pixel * 2] = (uint8_t)(color >> 8);
    buffer[pixel * 2 + 1] = (uint8_t)color;
}

static esp_err_t fill_rect(int x, int y, int width, int height, uint16_t color)
{
    for (int index = 0; index < width; ++index) {
        put_color(s_band_buffer, index, color);
    }
    ESP_RETURN_ON_ERROR(gpio_set_level(LCD_CS_GPIO, 0), TAG,
                        "LCD CS low failed");
    esp_err_t err = lcd_set_window(x, y, x + width - 1, y + height - 1);
    if (err == ESP_OK) {
        err = lcd_cmd(0x2C);
    }
    for (int row = 0; err == ESP_OK && row < height; ++row) {
        err = lcd_send_bytes(s_band_buffer, (size_t)width * 2, true);
    }
    esp_err_t cs_err = gpio_set_level(LCD_CS_GPIO, 1);
    return err != ESP_OK ? err : cs_err;
}

static uint8_t glyph_for(char character)
{
    character = (char)toupper((unsigned char)character);
    if (character == ' ') {
        return 0;
    }
    if (character >= 'A' && character <= 'Z') {
        return (uint8_t)(character - 'A' + 1);
    }
    if (character >= '0' && character <= '9') {
        return (uint8_t)(character - '0' + 27);
    }
    switch (character) {
    case '.': return 37;
    case ':': return 38;
    case '-': return 39;
    case '/': return 40;
    case '%': return 41;
    case '+': return 42;
    default: return 0;
    }
}

static esp_err_t draw_text(int x, int y, const char *text, int scale,
                           uint16_t foreground, uint16_t background)
{
    size_t length = strlen(text);
    int width = (int)length * 6 * scale;
    ESP_RETURN_ON_FALSE('\n' == text[0] || (width > 0 && width <= MIRROR_WIDTH),
                        ESP_ERR_INVALID_SIZE, TAG, "text does not fit");

    for (int glyph_row = 0; glyph_row < 8; ++glyph_row) {
        size_t pixels = (size_t)width * scale;
        for (size_t pixel = 0; pixel < pixels; ++pixel) {
            put_color(s_band_buffer, pixel, background);
        }
        for (size_t character = 0; character < length; ++character) {
            uint8_t bits = FONT_8X8[glyph_for(text[character])][glyph_row];
            for (int glyph_column = 0; glyph_column < 6; ++glyph_column) {
                uint16_t color =
                    (bits & BIT(glyph_column)) ? foreground : background;
                int base_x = ((int)character * 6 + glyph_column) * scale;
                for (int sy = 0; sy < scale; ++sy) {
                    for (int sx = 0; sx < scale; ++sx) {
                        size_t pixel =
                            (size_t)sy * width + base_x + sx;
                        put_color(s_band_buffer, pixel, color);
                    }
                }
            }
        }
        int band_y = y + glyph_row * scale;
        ESP_RETURN_ON_ERROR(gpio_set_level(LCD_CS_GPIO, 0), TAG,
                            "LCD CS low failed");
        esp_err_t err = lcd_set_window(x, band_y, x + width - 1,
                                       band_y + scale - 1);
        if (err == ESP_OK) {
            err = lcd_cmd(0x2C);
        }
        if (err == ESP_OK) {
            err = lcd_send_bytes(s_band_buffer, (size_t)width * scale * 2,
                                 true);
        }
        esp_err_t cs_err = gpio_set_level(LCD_CS_GPIO, 1);
        ESP_RETURN_ON_ERROR(cs_err, TAG, "LCD CS high failed");
        if (err != ESP_OK) {
            return err;
        }
    }
    return ESP_OK;
}

static esp_err_t draw_centered_text(int y, const char *text, int scale,
                                    uint16_t foreground, uint16_t background)
{
    int width = (int)strlen(text) * 6 * scale;
    return draw_text((MIRROR_WIDTH - width) / 2, y, text, scale, foreground,
                     background);
}

static esp_err_t gc9a01_init_sequence(void)
{
    ESP_RETURN_ON_ERROR(gpio_set_level(LCD_CS_GPIO, 0), TAG,
                        "LCD CS low failed");
    esp_err_t err = lcd_cmd(0x01);
    vTaskDelay(pdMS_TO_TICKS(120));
    if (err == ESP_OK) {
        err = lcd_cmd_byte(0x3A, 0x55);
    }
    if (err == ESP_OK) {
        err = lcd_cmd_byte(0x36, 0x08);
    }

    const struct {
        uint8_t command;
        uint8_t data[12];
        uint8_t size;
    } commands[] = {
        {0xEF, {0}, 0},
        {0xEB, {0x14}, 1},
        {0xFE, {0}, 0},
        {0xEF, {0}, 0},
        {0xEB, {0x14}, 1},
        {0x84, {0x40}, 1},
        {0x85, {0xFF}, 1},
        {0x86, {0xFF}, 1},
        {0x87, {0xFF}, 1},
        {0x88, {0x0A}, 1},
        {0x89, {0x21}, 1},
        {0x8A, {0x00}, 1},
        {0x8B, {0x80}, 1},
        {0x8C, {0x01}, 1},
        {0x8D, {0x01}, 1},
        {0x8E, {0xFF}, 1},
        {0x8F, {0xFF}, 1},
        {0xB6, {0x00, 0x20}, 2},
        {0x90, {0x08, 0x08, 0x08, 0x08}, 4},
        {0xBD, {0x06}, 1},
        {0xBC, {0x00}, 1},
        {0xFF, {0x60, 0x01, 0x04}, 3},
        {0xC3, {0x13}, 1},
        {0xC4, {0x13}, 1},
        {0xC9, {0x22}, 1},
        {0xBE, {0x11}, 1},
        {0xE1, {0x10, 0x0E}, 2},
        {0xDF, {0x21, 0x0C, 0x02}, 3},
        {0xF0, {0x45, 0x09, 0x08, 0x08, 0x26, 0x2A}, 6},
        {0xF1, {0x43, 0x70, 0x72, 0x36, 0x37, 0x6F}, 6},
        {0xF2, {0x45, 0x09, 0x08, 0x08, 0x26, 0x2A}, 6},
        {0xF3, {0x43, 0x70, 0x72, 0x36, 0x37, 0x6F}, 6},
        {0xED, {0x1B, 0x0B}, 2},
        {0xAE, {0x77}, 1},
        {0xCD, {0x63}, 1},
        {0x70, {0x07, 0x07, 0x04, 0x0E, 0x0F, 0x09, 0x07, 0x08, 0x03}, 9},
        {0xE8, {0x34}, 1},
        {0x62, {0x18, 0x0D, 0x71, 0xED, 0x70, 0x70, 0x18, 0x0F, 0x71, 0xEF, 0x70, 0x70}, 12},
        {0x63, {0x18, 0x11, 0x71, 0xF1, 0x70, 0x70, 0x18, 0x13, 0x71, 0xF3, 0x70, 0x70}, 12},
        {0x64, {0x28, 0x29, 0xF1, 0x01, 0xF1, 0x00, 0x07}, 7},
        {0x66, {0x3C, 0x00, 0xCD, 0x67, 0x45, 0x45, 0x10, 0x00, 0x00, 0x00}, 10},
        {0x67, {0x00, 0x3C, 0x00, 0x00, 0x00, 0x01, 0x54, 0x10, 0x32, 0x98}, 10},
        {0x74, {0x10, 0x85, 0x80, 0x00, 0x00, 0x4E, 0x00}, 7},
        {0x98, {0x3E, 0x07}, 2},
        {0x21, {0}, 0},
        {0x13, {0}, 0},
        {0x11, {0}, 0},
        {0x29, {0}, 0},
    };

    for (size_t index = 0;
         err == ESP_OK && index < sizeof(commands) / sizeof(commands[0]);
         ++index) {
        err = lcd_cmd_data(commands[index].command, commands[index].data,
                           commands[index].size);
    }
    esp_err_t cs_err = gpio_set_level(LCD_CS_GPIO, 1);
    ESP_RETURN_ON_ERROR(cs_err, TAG, "LCD CS high failed");
    if (err == ESP_OK) {
        vTaskDelay(pdMS_TO_TICKS(120));
    }
    return err;
}

esp_err_t mirror_display_init(void)
{
    s_display_mutex = xSemaphoreCreateRecursiveMutex();
    ESP_RETURN_ON_FALSE(s_display_mutex != NULL, ESP_ERR_NO_MEM, TAG,
                        "display mutex allocation failed");
    for (int value = 0; value < 256; ++value) {
        uint16_t red = (uint16_t)((value >> 5) & 0x07);
        uint16_t green = (uint16_t)((value >> 2) & 0x07);
        uint16_t blue = (uint16_t)(value & 0x03);
        s_rgb332_lut[value] =
            (uint16_t)(((red * 31 / 7) << 11) |
                       ((green * 63 / 7) << 5) | (blue * 31 / 3));
    }

    gpio_config_t backlight_config = {
        .pin_bit_mask = 1ULL << LCD_BACKLIGHT_GPIO,
        .mode = GPIO_MODE_OUTPUT,
    };
    ESP_RETURN_ON_ERROR(gpio_config(&backlight_config), TAG,
                        "backlight GPIO config failed");
    ESP_RETURN_ON_ERROR(gpio_set_level(LCD_BACKLIGHT_GPIO, 0), TAG,
                        "backlight off failed");

    gpio_config_t control_config = {
        .pin_bit_mask = (1ULL << LCD_DC_GPIO) | (1ULL << LCD_CS_GPIO),
        .mode = GPIO_MODE_OUTPUT,
    };
    ESP_RETURN_ON_ERROR(gpio_config(&control_config), TAG,
                        "LCD control GPIO config failed");
    ESP_RETURN_ON_ERROR(gpio_set_level(LCD_CS_GPIO, 1), TAG,
                        "LCD CS init failed");

    spi_bus_config_t bus_config = {
        .mosi_io_num = LCD_MOSI_GPIO,
        .miso_io_num = -1,
        .sclk_io_num = LCD_SCLK_GPIO,
        .quadwp_io_num = -1,
        .quadhd_io_num = -1,
        .max_transfer_sz = LCD_MAX_BAND_BYTES,
    };
    ESP_RETURN_ON_ERROR(spi_bus_initialize(LCD_HOST, &bus_config,
                                           SPI_DMA_CH_AUTO),
                        TAG, "LCD SPI bus init failed");
    spi_device_interface_config_t device_config = {
        .clock_speed_hz = LCD_PIXEL_CLOCK_HZ,
        .mode = 0,
        .spics_io_num = -1,
        .queue_size = 3,
    };
    ESP_RETURN_ON_ERROR(spi_bus_add_device(LCD_HOST, &device_config, &s_lcd),
                        TAG, "LCD SPI device add failed");
    ESP_RETURN_ON_ERROR(spi_device_acquire_bus(s_lcd, portMAX_DELAY), TAG,
                        "LCD SPI bus acquire failed");

    s_band_buffer =
        heap_caps_malloc(LCD_MAX_BAND_BYTES, MALLOC_CAP_DMA | MALLOC_CAP_8BIT);
    ESP_RETURN_ON_FALSE(s_band_buffer != NULL, ESP_ERR_NO_MEM, TAG,
                        "LCD buffer allocation failed");
    ESP_RETURN_ON_ERROR(gc9a01_init_sequence(), TAG,
                        "GC9A01 init failed");
    ESP_RETURN_ON_ERROR(fill_rect(0, 0, MIRROR_WIDTH, MIRROR_HEIGHT, COLOR_BG),
                        TAG, "LCD clear failed");
    ESP_RETURN_ON_ERROR(gpio_set_level(LCD_BACKLIGHT_GPIO, 1), TAG,
                        "backlight on failed");
    ESP_LOGI(TAG, "GC9A01 ready: SPI2 clk=6 mosi=7 dc=2 cs=10 bl=3");
    return ESP_OK;
}

void mirror_display_status(const char *headline, const char *detail,
                           uint16_t accent)
{
    if (s_lcd == NULL || s_band_buffer == NULL || !display_lock()) {
        return;
    }
    fill_rect(0, 0, MIRROR_WIDTH, MIRROR_HEIGHT, COLOR_BG);
    fill_rect(18, 25, 204, 1, COLOR_PANEL);
    fill_rect(55, 28, 130, 1, accent);
    draw_centered_text(42, "ESP32", 5, COLOR_WHITE, COLOR_BG);
    draw_centered_text(91, "SCREEN MIRROR", 3, COLOR_ICE, COLOR_BG);
    fill_rect(28, 132, 184, 1, COLOR_PANEL);
    draw_centered_text(139, headline != NULL ? headline : "", 2, accent,
                       COLOR_BG);
    if (detail != NULL && detail[0] != '\0') {
        int detail_scale = strlen(detail) > 20 ? 1 : 2;
        draw_centered_text(171, detail, detail_scale, COLOR_MUTED, COLOR_BG);
    }
    char hotspot[40];
    char password[40];
    snprintf(hotspot, sizeof(hotspot), "AP %s", CONFIG_APP_MIRROR_AP_SSID);
    if (CONFIG_APP_MIRROR_AP_PASSWORD[0] == '\0') {
        snprintf(password, sizeof(password), "OPEN");
    } else {
        snprintf(password, sizeof(password), "PASS %s",
                 CONFIG_APP_MIRROR_AP_PASSWORD);
    }
    draw_centered_text(190, hotspot, 1, COLOR_MUTED, COLOR_BG);
    draw_centered_text(207, password, 1, COLOR_MUTED, COLOR_BG);
    display_unlock();
}

esp_err_t mirror_display_draw_control_overlay(bool control_mode,
                                              bool zoom_adjust)
{
    if (s_lcd == NULL || s_band_buffer == NULL || !display_lock()) {
        return ESP_ERR_INVALID_STATE;
    }
    const char *mode_text = control_mode ? "CTRL" : "VIEW";
    uint16_t mode_color = control_mode ? COLOR_GREEN : COLOR_ICE;
    esp_err_t err =
        fill_rect(44, 54, 56, 13, COLOR_BG);
    if (err == ESP_OK) {
        err = draw_text(47, 57, mode_text, 1, mode_color, COLOR_BG);
    }
    if (err == ESP_OK) {
        err = fill_rect(140, 54, 56, 13, COLOR_BG);
    }
    if (err == ESP_OK) {
        err = draw_text(143, 57, zoom_adjust ? "ZOOM+" : "ZOOM",
                        1, zoom_adjust ? COLOR_GREEN : COLOR_MUTED,
                        COLOR_BG);
    }
    display_unlock();
    return err;
}

esp_err_t mirror_display_navigation(navigation_direction_t direction,
                                    uint32_t distance_m,
                                    uint16_t eta_minutes, bool arrived,
                                    navigation_light_state_t light_state,
                                    uint8_t light_seconds,
                                    const char *road)
{
    if (s_lcd == NULL || s_band_buffer == NULL || !display_lock()) {
        return ESP_ERR_INVALID_STATE;
    }

    const char *direction_text = "NAVIGATE";
    switch (direction) {
    case NAVIGATION_DIRECTION_STRAIGHT:
        direction_text = "STRAIGHT";
        break;
    case NAVIGATION_DIRECTION_LEFT:
        direction_text = "TURN LEFT";
        break;
    case NAVIGATION_DIRECTION_RIGHT:
        direction_text = "TURN RIGHT";
        break;
    case NAVIGATION_DIRECTION_SLIGHT_LEFT:
        direction_text = "SLIGHT L";
        break;
    case NAVIGATION_DIRECTION_SLIGHT_RIGHT:
        direction_text = "SLIGHT R";
        break;
    case NAVIGATION_DIRECTION_UTURN:
        direction_text = "U-TURN";
        break;
    case NAVIGATION_DIRECTION_ARRIVE:
        direction_text = "ARRIVE";
        break;
    default:
        break;
    }
    if (arrived) {
        direction_text = "ARRIVED";
    }

    char distance[20];
    if (distance_m >= 1000) {
        snprintf(distance, sizeof(distance), "%lu.%lu KM",
                 (unsigned long)(distance_m / 1000),
                 (unsigned long)((distance_m % 1000) / 100));
    } else if (distance_m > 0) {
        snprintf(distance, sizeof(distance), "%lu M",
                 (unsigned long)distance_m);
    } else {
        snprintf(distance, sizeof(distance), "--");
    }

    char eta[24];
    if (eta_minutes > 0) {
        snprintf(eta, sizeof(eta), "ETA %u MIN",
                 (unsigned)eta_minutes);
    } else {
        snprintf(eta, sizeof(eta), "AMAP NAV");
    }

    char safe_road[29];
    size_t road_length = road != NULL ? strlen(road) : 0;
    if (road_length > sizeof(safe_road) - 1) {
        road_length = sizeof(safe_road) - 1;
    }
    if (road_length > 0) {
        memcpy(safe_road, road, road_length);
    }
    safe_road[road_length] = '\0';

    esp_err_t err =
        fill_rect(0, 0, MIRROR_WIDTH, MIRROR_HEIGHT, COLOR_BG);
    if (err == ESP_OK) {
        err = fill_rect(28, 39, 184, 1, COLOR_ICE);
    }
    if (err == ESP_OK) {
        err = fill_rect(76, 42, 88, 2, COLOR_GREEN);
    }
    if (err == ESP_OK) {
        err = draw_centered_text(15, "AMAP NAV", 2, COLOR_ICE, COLOR_BG);
    }
    if (err == ESP_OK && light_seconds > 0 &&
        light_state != NAVIGATION_LIGHT_NONE) {
        uint16_t light_color = COLOR_RED;
        const char *light_label = "SIGNAL";
        if (light_state == NAVIGATION_LIGHT_GREEN) {
            light_color = COLOR_GREEN;
            light_label = "GREEN";
        } else if (light_state == NAVIGATION_LIGHT_YELLOW) {
            light_color = COLOR_YELLOW;
            light_label = "YELLOW";
        } else {
            light_label = "RED";
        }
        char light_text[20];
        snprintf(light_text, sizeof(light_text), "%s %us",
                 light_label, (unsigned)light_seconds);
        err = fill_rect(153, 34, 75, 15, COLOR_PANEL);
        if (err == ESP_OK) {
            err = draw_text(158, 38, light_text, 1, light_color, COLOR_PANEL);
        }
    }
    if (err == ESP_OK) {
        err = draw_centered_text(62, direction_text, 4, COLOR_WHITE,
                                 COLOR_BG);
    }
    if (err == ESP_OK) {
        err = draw_centered_text(125, distance, 4, COLOR_GREEN, COLOR_BG);
    }
    if (err == ESP_OK) {
        err = draw_centered_text(178, eta, 2, COLOR_MUTED, COLOR_BG);
    }
    if (err == ESP_OK && safe_road[0] != '\0') {
        err = draw_centered_text(210, safe_road, 1, COLOR_MUTED, COLOR_BG);
    }
    display_unlock();
    return err;
}

size_t mirror_display_chunk_capacity(void)
{
    return LCD_MAX_BAND_BYTES;
}

esp_err_t mirror_display_draw_tile(int x, int y, int width, int height,
                                   const uint8_t *data, size_t size)
{
    bool valid =
        x >= 0 && y >= 0 && width > 0 && height > 0 &&
            x + width <= MIRROR_WIDTH && y + height <= MIRROR_HEIGHT &&
            data != NULL &&
            size == (size_t)width * height * sizeof(uint16_t);
    if (!valid || !display_lock()) {
        return ESP_ERR_INVALID_ARG;
    }
    esp_err_t err = gpio_set_level(LCD_CS_GPIO, 0);
    if (err == ESP_OK) {
        err = lcd_set_window(x, y, x + width - 1, y + height - 1);
    }
    if (err == ESP_OK) {
        err = lcd_cmd(0x2C);
    }
    if (err == ESP_OK) {
        err = lcd_send_bytes(data, size, true);
    }
    esp_err_t cs_err = gpio_set_level(LCD_CS_GPIO, 1);
    display_unlock();
    return err != ESP_OK ? err : cs_err;
}

esp_err_t mirror_display_draw_tile_rgb332(int x, int y, int width, int height,
                                          const uint8_t *data, size_t size)
{
    size_t pixel_count = (size_t)width * height;
    if (data == NULL || size != pixel_count ||
        pixel_count * 2 > LCD_MAX_BAND_BYTES || !display_lock()) {
        return ESP_ERR_INVALID_ARG;
    }

    for (size_t index = 0; index < pixel_count; ++index) {
        put_color(s_band_buffer, index, s_rgb332_lut[data[index]]);
    }
    esp_err_t err =
        mirror_display_draw_tile(x, y, width, height, s_band_buffer,
                                 pixel_count * 2);
    display_unlock();
    return err;
}

static esp_err_t draw_tile_group(const mirror_display_tile_t *tiles,
                                 size_t count, bool rgb332)
{
    if (tiles == NULL || count == 0 || count > 16 ||
        s_lcd == NULL || s_band_buffer == NULL) {
        return ESP_ERR_INVALID_ARG;
    }

    int start_x = tiles[0].x;
    int y = tiles[0].y;
    int height = tiles[0].height;
    int total_width = 0;
    int expected_x = start_x;
    for (size_t index = 0; index < count; ++index) {
        const mirror_display_tile_t *tile = &tiles[index];
        if (tile->data == NULL || tile->x != expected_x ||
            tile->y != y || tile->width <= 0 || tile->height != height ||
            height <= 0 || tile->x + tile->width > MIRROR_WIDTH ||
            y + height > MIRROR_HEIGHT) {
            return ESP_ERR_INVALID_ARG;
        }
        expected_x += tile->width;
        total_width += tile->width;
    }
    if (total_width <= 0 ||
        (size_t)total_width * (size_t)height * sizeof(uint16_t) >
            LCD_MAX_BAND_BYTES) {
        return ESP_ERR_INVALID_SIZE;
    }
    if (!display_lock()) {
        return ESP_ERR_INVALID_STATE;
    }

    int destination_x = 0;
    for (size_t index = 0; index < count; ++index) {
        const mirror_display_tile_t *tile = &tiles[index];
        if (rgb332) {
            for (int row = 0; row < height; ++row) {
                const uint8_t *source =
                    tile->data + (size_t)row * tile->width;
                for (int column = 0; column < tile->width; ++column) {
                    size_t destination =
                        (size_t)row * total_width + destination_x + column;
                    put_color(s_band_buffer, destination,
                              s_rgb332_lut[source[column]]);
                }
            }
        } else {
            for (int row = 0; row < height; ++row) {
                const uint8_t *source =
                    tile->data + (size_t)row * tile->width * 2;
                uint8_t *destination =
                    s_band_buffer +
                    ((size_t)row * total_width + destination_x) * 2;
                memcpy(destination, source, (size_t)tile->width * 2);
            }
        }
        destination_x += tile->width;
    }
    esp_err_t err = mirror_display_draw_tile(
        start_x, y, total_width, height, s_band_buffer,
        (size_t)total_width * height * sizeof(uint16_t));
    display_unlock();
    return err;
}

esp_err_t mirror_display_draw_tile_group_rgb332(
    const mirror_display_tile_t *tiles, size_t count)
{
    return draw_tile_group(tiles, count, true);
}

esp_err_t mirror_display_draw_tile_group_rgb565(
    const mirror_display_tile_t *tiles, size_t count)
{
    return draw_tile_group(tiles, count, false);
}
