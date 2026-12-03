#include "mirror_control.h"

#include <errno.h>
#include <stddef.h>
#include <string.h>

#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"
#include "lwip/inet.h"
#include "lwip/sockets.h"

#define CONTROL_MAGIC_0 'M'
#define CONTROL_MAGIC_1 'I'
#define CONTROL_MAGIC_2 'R'
#define CONTROL_MAGIC_3 'C'
#define CONTROL_PROTOCOL_VERSION 1
#define CONTROL_PACKET_SIZE 64
#define CONTROL_QUEUE_LENGTH 16
#define CONTROL_SOCKET_PORT 82
#define CONTROL_PEER_TIMEOUT_US (10LL * 1000 * 1000)

typedef struct {
    uint8_t type;
    float args[5];
    uint32_t frame_sequence;
    uint16_t datagram_count;
    uint16_t missing_count;
    uint32_t frame_us;
    uint8_t missing_bitmap[MIRROR_CONTROL_MISSING_BITMAP_BYTES];
} control_event_t;

typedef struct {
    bool ready;
    uint32_t address_be;
    uint16_t phone_port;
    uint32_t session_token;
    uint32_t viewport_version;
    int64_t last_seen_us;
} control_peer_t;

static const char *TAG = "mirror_control";
static QueueHandle_t s_queue;
static portMUX_TYPE s_peer_lock = portMUX_INITIALIZER_UNLOCKED;
static control_peer_t s_peer;

static void write_le16(uint8_t *target, uint16_t value)
{
    target[0] = (uint8_t)value;
    target[1] = (uint8_t)(value >> 8);
}

static void write_le32(uint8_t *target, uint32_t value)
{
    target[0] = (uint8_t)value;
    target[1] = (uint8_t)(value >> 8);
    target[2] = (uint8_t)(value >> 16);
    target[3] = (uint8_t)(value >> 24);
}

static void write_le_float(uint8_t *target, float value)
{
    uint32_t bits;
    memcpy(&bits, &value, sizeof(bits));
    write_le32(target, bits);
}

static control_peer_t copy_peer(void)
{
    control_peer_t peer;
    portENTER_CRITICAL(&s_peer_lock);
    peer = s_peer;
    portEXIT_CRITICAL(&s_peer_lock);
    return peer;
}

static void control_task(void *argument)
{
    (void)argument;
    int socket_fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_IP);
    if (socket_fd < 0) {
        ESP_LOGE(TAG, "control socket create failed: errno=%d", errno);
        vTaskDelete(NULL);
        return;
    }
    struct sockaddr_in local = {
        .sin_family = AF_INET,
        .sin_port = htons(CONTROL_SOCKET_PORT),
        .sin_addr.s_addr = htonl(INADDR_ANY),
    };
    if (bind(socket_fd, (struct sockaddr *)&local, sizeof(local)) != 0) {
        ESP_LOGE(TAG, "control socket bind failed: errno=%d", errno);
        close(socket_fd);
        vTaskDelete(NULL);
        return;
    }
    ESP_LOGI(TAG, "control channel ready on UDP port %d",
             CONTROL_SOCKET_PORT);

    uint32_t sequence = 0;
    uint32_t dropped_without_peer = 0;
    int64_t last_drop_log_us = 0;
    for (;;) {
        control_event_t event;
        if (xQueueReceive(s_queue, &event, pdMS_TO_TICKS(250)) != pdTRUE) {
            continue;
        }
        control_peer_t peer = copy_peer();
        int64_t now_us = esp_timer_get_time();
        if (!peer.ready || peer.phone_port == 0 ||
            now_us - peer.last_seen_us > CONTROL_PEER_TIMEOUT_US) {
            ++dropped_without_peer;
            if (last_drop_log_us == 0 ||
                now_us - last_drop_log_us > 5LL * 1000 * 1000) {
                ESP_LOGW(TAG,
                         "drop control events: no active video peer"
                         " (suppressed=%lu)",
                         (unsigned long)dropped_without_peer);
                dropped_without_peer = 0;
                last_drop_log_us = now_us;
            }
            continue;
        }
        dropped_without_peer = 0;
        last_drop_log_us = 0;

        uint8_t packet[CONTROL_PACKET_SIZE] = {0};
        packet[0] = CONTROL_MAGIC_0;
        packet[1] = CONTROL_MAGIC_1;
        packet[2] = CONTROL_MAGIC_2;
        packet[3] = CONTROL_MAGIC_3;
        write_le16(packet + 4, CONTROL_PROTOCOL_VERSION);
        write_le16(packet + 6, event.type);
        write_le32(packet + 8, sequence++);
        write_le32(packet + 12, peer.viewport_version);
        write_le32(packet + 16, peer.session_token);
        if (event.type == MIRROR_CONTROL_REQUEST_DATAGRAMS ||
            event.type == MIRROR_CONTROL_STREAM_TELEMETRY) {
            write_le32(packet + 20, event.frame_sequence);
            write_le16(packet + 24, event.datagram_count);
            write_le16(packet + 26, event.missing_count);
            write_le32(packet + 28, event.frame_us);
            if (event.type == MIRROR_CONTROL_REQUEST_DATAGRAMS) {
                memcpy(packet + 36, event.missing_bitmap,
                       sizeof(event.missing_bitmap));
            }
        } else {
            for (size_t index = 0; index < 5; ++index) {
                write_le_float(packet + 20 + index * sizeof(float),
                               event.args[index]);
            }
        }

        struct sockaddr_in destination = {
            .sin_family = AF_INET,
            .sin_port = htons(peer.phone_port),
            .sin_addr.s_addr = peer.address_be,
        };
        int sent = sendto(socket_fd, packet, sizeof(packet), 0,
                          (struct sockaddr *)&destination,
                          sizeof(destination));
        if (sent != (int)sizeof(packet)) {
            ESP_LOGW(TAG, "control send type=%u failed: sent=%d errno=%d",
                     event.type, sent, errno);
        }
    }
}

void mirror_control_init(void)
{
    s_queue = xQueueCreate(CONTROL_QUEUE_LENGTH, sizeof(control_event_t));
    if (s_queue == NULL) {
        ESP_LOGE(TAG, "control queue allocation failed");
        return;
    }
    BaseType_t created =
        xTaskCreate(control_task, "mirror_control", 4096, NULL, 6, NULL);
    if (created != pdPASS) {
        ESP_LOGE(TAG, "control task creation failed");
    }
}

void mirror_control_set_peer(uint32_t address_be, uint16_t phone_port,
                             uint32_t session_token,
                             uint32_t viewport_version)
{
    if (session_token == 0 || phone_port == 0) {
        return;
    }
    portENTER_CRITICAL(&s_peer_lock);
    bool changed = !s_peer.ready ||
                   s_peer.address_be != address_be ||
                   s_peer.phone_port != phone_port ||
                   s_peer.session_token != session_token;
    s_peer.ready = true;
    s_peer.address_be = address_be;
    s_peer.phone_port = phone_port;
    s_peer.session_token = session_token;
    s_peer.viewport_version = viewport_version;
    s_peer.last_seen_us = esp_timer_get_time();
    portEXIT_CRITICAL(&s_peer_lock);

    if (changed) {
        ESP_LOGI(TAG,
                 "video peer ready control_port=%u viewport=%lu token=%08lx",
                 phone_port, (unsigned long)viewport_version,
                 (unsigned long)session_token);
    }
}

bool mirror_control_post(mirror_control_type_t type, float arg0, float arg1,
                         float arg2, float arg3, float arg4)
{
    if (s_queue == NULL) {
        return false;
    }
    control_event_t event = {
        .type = (uint8_t)type,
        .args = {arg0, arg1, arg2, arg3, arg4},
    };
    return xQueueSend(s_queue, &event, 0) == pdTRUE;
}

bool mirror_control_post_datagram_repair(
    uint32_t frame_sequence, uint16_t datagram_count, uint16_t missing_count,
    const uint8_t missing_bitmap[MIRROR_CONTROL_MISSING_BITMAP_BYTES])
{
    if (s_queue == NULL || missing_bitmap == NULL || datagram_count == 0 ||
        missing_count == 0 || datagram_count > 224) {
        return false;
    }
    control_event_t event = {
        .type = MIRROR_CONTROL_REQUEST_DATAGRAMS,
        .frame_sequence = frame_sequence,
        .datagram_count = datagram_count,
        .missing_count = missing_count,
    };
    memcpy(event.missing_bitmap, missing_bitmap,
           sizeof(event.missing_bitmap));
    return xQueueSend(s_queue, &event, 0) == pdTRUE;
}

bool mirror_control_post_stream_telemetry(
    uint32_t frame_sequence, uint16_t datagram_count, uint16_t missing_count,
    uint32_t frame_us)
{
    if (s_queue == NULL || datagram_count == 0) {
        return false;
    }
    control_event_t event = {
        .type = MIRROR_CONTROL_STREAM_TELEMETRY,
        .frame_sequence = frame_sequence,
        .datagram_count = datagram_count,
        .missing_count = missing_count,
        .frame_us = frame_us,
    };
    return xQueueSend(s_queue, &event, 0) == pdTRUE;
}
