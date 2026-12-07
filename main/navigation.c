#include "navigation.h"

#include <errno.h>
#include <stddef.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>

#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "lwip/inet.h"
#include "lwip/sockets.h"
#include "mirror_display.h"

#define NAVIGATION_UDP_PORT 83
#define NAVIGATION_PACKET_SIZE 80
#define NAVIGATION_PROTOCOL_VERSION 2
#define NAVIGATION_PROTOCOL_VERSION_LEGACY 1
#define NAVIGATION_FLAG_ACTIVE 0x01
#define NAVIGATION_FLAG_ARRIVED 0x02
#define NAVIGATION_ACTIVE_TIMEOUT_MS 12000

static const char *TAG = "navigation";
static volatile bool s_active;
static volatile TickType_t s_last_packet_ticks;
static uint32_t s_last_sequence;
static bool s_have_sequence;
typedef struct {
    navigation_direction_t direction;
    uint32_t distance_m;
    uint16_t eta_minutes;
    bool arrived;
    char road[45];
    navigation_light_state_t light_state;
    uint8_t light_seconds;
    int64_t light_updated_us;
} navigation_view_state_t;
static navigation_view_state_t s_view;

static uint16_t read_le16(const uint8_t *data)
{
    return (uint16_t)data[0] | ((uint16_t)data[1] << 8);
}

static uint32_t read_le32(const uint8_t *data)
{
    return (uint32_t)data[0] | ((uint32_t)data[1] << 8) |
           ((uint32_t)data[2] << 16) | ((uint32_t)data[3] << 24);
}

static void render_navigation_view(void)
{
    if (!s_active) {
        return;
    }
    mirror_display_navigation(
        s_view.direction, s_view.distance_m, s_view.eta_minutes,
        s_view.arrived, s_view.light_state, s_view.light_seconds,
        s_view.road);
}

static void navigation_task(void *argument)
{
    (void)argument;
    int socket_fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_IP);
    if (socket_fd < 0) {
        ESP_LOGE(TAG, "navigation socket create failed: errno=%d", errno);
        vTaskDelete(NULL);
        return;
    }

    struct timeval timeout = {
        .tv_sec = 0,
        .tv_usec = 500 * 1000,
    };
    setsockopt(socket_fd, SOL_SOCKET, SO_RCVTIMEO, &timeout,
               sizeof(timeout));
    struct sockaddr_in local = {
        .sin_family = AF_INET,
        .sin_port = htons(NAVIGATION_UDP_PORT),
        .sin_addr.s_addr = htonl(INADDR_ANY),
    };
    if (bind(socket_fd, (struct sockaddr *)&local, sizeof(local)) != 0) {
        ESP_LOGE(TAG, "navigation bind failed: errno=%d", errno);
        close(socket_fd);
        vTaskDelete(NULL);
        return;
    }
    ESP_LOGI(TAG, "navigation channel listening on UDP port %d",
             NAVIGATION_UDP_PORT);

    uint8_t packet[NAVIGATION_PACKET_SIZE];
    for (;;) {
        int received = recvfrom(socket_fd, packet, sizeof(packet), 0,
                                NULL, NULL);
        if (received != NAVIGATION_PACKET_SIZE) {
            if (s_active &&
                (TickType_t)(xTaskGetTickCount() - s_last_packet_ticks) >
                    pdMS_TO_TICKS(NAVIGATION_ACTIVE_TIMEOUT_MS)) {
                s_active = false;
                s_view.light_seconds = 0;
                s_view.light_state = NAVIGATION_LIGHT_NONE;
                ESP_LOGI(TAG,
                         "navigation input timed out; video rendering resumed");
            }
            if (s_active && s_view.light_seconds > 0) {
                int64_t now_us = esp_timer_get_time();
                int64_t elapsed_seconds =
                    (now_us - s_view.light_updated_us) / 1000000;
                if (elapsed_seconds > 0) {
                    if (elapsed_seconds >= s_view.light_seconds) {
                        s_view.light_seconds = 0;
                        s_view.light_state = NAVIGATION_LIGHT_NONE;
                    } else {
                        s_view.light_seconds = (uint8_t)
                            (s_view.light_seconds - elapsed_seconds);
                    }
                    s_view.light_updated_us = now_us;
                    render_navigation_view();
                }
            }
            continue;
        }
        if (packet[0] != 'M' || packet[1] != 'I' ||
            packet[2] != 'R' || packet[3] != 'N' ||
            (read_le16(packet + 4) != NAVIGATION_PROTOCOL_VERSION &&
             read_le16(packet + 4) != NAVIGATION_PROTOCOL_VERSION_LEGACY)) {
            continue;
        }

        uint16_t protocol_version = read_le16(packet + 4);
        uint8_t direction = packet[6];
        uint8_t flags = packet[7];
        uint32_t distance_m = read_le32(packet + 8);
        uint32_t sequence = read_le32(packet + 12);
        uint16_t eta_minutes = read_le16(packet + 16);
        if (s_have_sequence && sequence < s_last_sequence) {
            continue;
        }
        s_last_sequence = sequence;
        s_have_sequence = true;
        s_last_packet_ticks = xTaskGetTickCount();

        bool active = (flags & NAVIGATION_FLAG_ACTIVE) != 0;
        s_active = active;
        if (!active) {
            s_view.light_seconds = 0;
            s_view.light_state = NAVIGATION_LIGHT_NONE;
            continue;
        }

        s_view.direction = (navigation_direction_t)direction;
        s_view.distance_m = distance_m;
        s_view.eta_minutes = eta_minutes;
        s_view.arrived = (flags & NAVIGATION_FLAG_ARRIVED) != 0;
        memcpy(s_view.road, packet + 20, 44);
        s_view.road[44] = '\0';
        navigation_light_state_t light_state = NAVIGATION_LIGHT_NONE;
        uint8_t light_seconds = 0;
        if (protocol_version >= NAVIGATION_PROTOCOL_VERSION) {
            light_state = (navigation_light_state_t)packet[18];
            light_seconds = packet[19];
            if (light_state > NAVIGATION_LIGHT_YELLOW) {
                light_state = NAVIGATION_LIGHT_NONE;
                light_seconds = 0;
            }
        }
        s_view.light_state = light_state;
        s_view.light_seconds = light_seconds;
        s_view.light_updated_us = esp_timer_get_time();
        render_navigation_view();
    }
}

void navigation_init(void)
{
    BaseType_t created =
        xTaskCreate(navigation_task, "navigation", 4096, NULL, 5, NULL);
    if (created != pdPASS) {
        ESP_LOGE(TAG, "navigation task creation failed");
    }
}

bool navigation_is_active(void)
{
    if (!s_active) {
        return false;
    }
    return (TickType_t)(xTaskGetTickCount() - s_last_packet_ticks) <=
           pdMS_TO_TICKS(NAVIGATION_ACTIVE_TIMEOUT_MS);
}
