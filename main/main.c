#include <errno.h>
#include <inttypes.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>

#include "esp_check.h"
#include "esp_event.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_netif.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "esp_wifi.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "lwip/inet.h"
#include "lwip/sockets.h"
#include "mirror_control.h"
#include "mirror_display.h"
#include "mirror_protocol.h"
#include "navigation.h"
#include "touch_input.h"
#include "nvs_flash.h"
#include "sdkconfig.h"

#define MIRROR_COLOR_GREEN 0x5EE9
#define MIRROR_COLOR_ICE 0x76FD
#define MIRROR_COLOR_AMBER 0xFD20
#define FRAME_REPAIR_TIMEOUT_US (90LL * 1000)
#define FRAME_REPAIR_INTERVAL_US (120LL * 1000)
#define MAX_SELECTIVE_MISSING_DATAGRAMS 16

static const char *TAG = "screen_mirror";
static esp_netif_t *s_ap_netif;
static uint8_t
    s_decoded_tiles[MIRROR_UDP_MAX_RECORDS_PER_DATAGRAM]
                   [MIRROR_TILE_SIZE * MIRROR_TILE_SIZE];
static int64_t s_last_repair_log_us;
static uint32_t s_repair_log_suppressed;

static uint16_t read_le16(const uint8_t *data)
{
    return (uint16_t)data[0] | ((uint16_t)data[1] << 8);
}

static uint32_t read_le32(const uint8_t *data)
{
    return (uint32_t)data[0] | ((uint32_t)data[1] << 8) |
           ((uint32_t)data[2] << 16) | ((uint32_t)data[3] << 24);
}

typedef struct {
    bool valid;
    uint32_t frame_sequence;
    uint16_t missing_count;
    int64_t requested_us;
    uint8_t missing_bitmap[MIRROR_CONTROL_MISSING_BITMAP_BYTES];
} repair_tracker_t;

static size_t udp_tile_data_size(uint8_t encoding, size_t pixel_count)
{
    switch (encoding) {
    case MIRROR_UDP_TILE_ENCODING_RAW:
        return pixel_count;
    case MIRROR_UDP_TILE_ENCODING_SOLID:
        return 1;
    case MIRROR_UDP_TILE_ENCODING_PALETTE_2:
    case MIRROR_UDP_TILE_ENCODING_PALETTE_4:
    case MIRROR_UDP_TILE_ENCODING_PALETTE_8:
    case MIRROR_UDP_TILE_ENCODING_PALETTE_16: {
        size_t bits_per_pixel = encoding - 1;
        size_t palette_size = (size_t)1 << bits_per_pixel;
        return palette_size + (pixel_count * bits_per_pixel + 7) / 8;
    }
    default:
        return 0;
    }
}

static bool decode_rgb332_tile(uint8_t encoding, const uint8_t *data,
                               size_t data_size, size_t pixel_count,
                               uint8_t *output)
{
    if (udp_tile_data_size(encoding, pixel_count) != data_size) {
        return false;
    }
    if (encoding == MIRROR_UDP_TILE_ENCODING_RAW) {
        memcpy(output, data, pixel_count);
        return true;
    }
    if (encoding == MIRROR_UDP_TILE_ENCODING_SOLID) {
        memset(output, data[0], pixel_count);
        return true;
    }
    if (encoding < MIRROR_UDP_TILE_ENCODING_PALETTE_2 ||
        encoding > MIRROR_UDP_TILE_ENCODING_PALETTE_16) {
        return false;
    }

    size_t bits_per_pixel = encoding - 1;
    size_t palette_size = (size_t)1 << bits_per_pixel;
    const uint8_t *packed = data + palette_size;
    size_t packed_size = data_size - palette_size;
    size_t bit_index = 0;
    uint16_t mask = (uint16_t)((1u << bits_per_pixel) - 1u);
    for (size_t pixel = 0; pixel < pixel_count; ++pixel) {
        size_t byte_index = bit_index >> 3;
        unsigned bit_offset = (unsigned)(bit_index & 7);
        if (byte_index >= packed_size) {
            return false;
        }
        uint16_t word = packed[byte_index];
        if (bit_offset + bits_per_pixel > 8) {
            if (byte_index + 1 >= packed_size) {
                return false;
            }
            word |= (uint16_t)packed[byte_index + 1] << 8;
        }
        size_t palette_index = (word >> bit_offset) & mask;
        if (palette_index >= palette_size) {
            return false;
        }
        output[pixel] = data[palette_index];
        bit_index += bits_per_pixel;
    }
    return true;
}

static bool datagram_set_complete(const uint8_t *seen, uint8_t count)
{
    for (uint8_t index = 0; index < count; ++index) {
        uint8_t mask = (uint8_t)(1u << (index & 0x07));
        if ((seen[index >> 3] & mask) == 0) {
            return false;
        }
    }
    return true;
}

static uint16_t datagram_missing_count(const uint8_t *seen, uint8_t count)
{
    uint16_t missing = 0;
    for (uint8_t index = 0; index < count; ++index) {
        uint8_t mask = (uint8_t)(1u << (index & 0x07));
        if ((seen[index >> 3] & mask) == 0) {
            ++missing;
        }
    }
    return missing;
}

static void build_missing_bitmap(const uint8_t *seen, uint8_t count,
                                 uint8_t *missing)
{
    memset(missing, 0, MIRROR_CONTROL_MISSING_BITMAP_BYTES);
    for (uint8_t index = 0; index < count; ++index) {
        uint8_t mask = (uint8_t)(1u << (index & 0x07));
        if ((seen[index >> 3] & mask) == 0) {
            missing[index >> 3] |= mask;
        }
    }
}

static void request_frame_repair(repair_tracker_t *tracker,
                                 uint32_t frame_sequence,
                                 const uint8_t *seen, uint8_t datagram_count,
                                 int64_t now_us)
{
    if (datagram_count == 0) {
        return;
    }
    uint16_t missing_count =
        datagram_missing_count(seen, datagram_count);
    if (missing_count == 0) {
        return;
    }

    uint8_t missing[MIRROR_CONTROL_MISSING_BITMAP_BYTES] = {0};
    bool selective =
        datagram_count <= 224 &&
        missing_count <= MAX_SELECTIVE_MISSING_DATAGRAMS;
    if (selective) {
        build_missing_bitmap(seen, datagram_count, missing);
    }
    bool same_frame =
        tracker->valid && tracker->frame_sequence == frame_sequence;
    bool same_request =
        selective && same_frame &&
        tracker->missing_count == missing_count &&
        memcmp(tracker->missing_bitmap, missing, sizeof(missing)) == 0;
    if ((same_request || (!selective && same_frame)) &&
        now_us - tracker->requested_us < FRAME_REPAIR_INTERVAL_US) {
        return;
    }

    bool queued =
        selective
        ? mirror_control_post_datagram_repair(
              frame_sequence, datagram_count, missing_count, missing)
        : mirror_control_post(MIRROR_CONTROL_REQUEST_KEYFRAME,
                              0.0f, 0.0f, 0.0f, 0.0f, 0.0f);
    if (!queued) {
        return;
    }

    tracker->valid = true;
    tracker->frame_sequence = frame_sequence;
    tracker->missing_count = missing_count;
    tracker->requested_us = now_us;
    memcpy(tracker->missing_bitmap, missing, sizeof(missing));
    if (s_last_repair_log_us == 0 ||
        now_us - s_last_repair_log_us >= 1000LL * 1000) {
        ESP_LOGW(TAG,
                 "repair requested seq=%" PRIu32
                 " missing=%u/%u type=%s suppressed=%" PRIu32,
                 frame_sequence, missing_count, datagram_count,
                 selective ? "selective" : "keyframe",
                 s_repair_log_suppressed);
        s_last_repair_log_us = now_us;
        s_repair_log_suppressed = 0;
    } else {
        ++s_repair_log_suppressed;
    }
}

static bool receive_exact(int socket_fd, uint8_t *buffer, size_t size)
{
    size_t received = 0;
    while (received < size) {
        int result = recv(socket_fd, buffer + received, size - received, 0);
        if (result == 0) {
            return false;
        }
        if (result < 0) {
            if (errno == EINTR) {
                continue;
            }
            return false;
        }
        received += (size_t)result;
    }
    return true;
}

static void nvs_init_or_recover(void)
{
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES ||
        err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_LOGW(TAG, "NVS needs recovery: %s", esp_err_to_name(err));
        ESP_ERROR_CHECK(nvs_flash_erase());
        err = nvs_flash_init();
    }
    ESP_ERROR_CHECK(err);
}

static void wifi_init_ap(void)
{
    nvs_init_or_recover();
    ESP_ERROR_CHECK(esp_netif_init());
    ESP_ERROR_CHECK(esp_event_loop_create_default());
    s_ap_netif = esp_netif_create_default_wifi_ap();
    ESP_ERROR_CHECK(s_ap_netif != NULL ? ESP_OK : ESP_FAIL);

    wifi_init_config_t init_config = WIFI_INIT_CONFIG_DEFAULT();
    ESP_ERROR_CHECK(esp_wifi_init(&init_config));
    ESP_ERROR_CHECK(esp_wifi_set_storage(WIFI_STORAGE_RAM));

    wifi_config_t wifi_config = {0};
    snprintf((char *)wifi_config.ap.ssid, sizeof(wifi_config.ap.ssid), "%s",
             CONFIG_APP_MIRROR_AP_SSID);
    wifi_config.ap.ssid_len = (uint8_t)strlen((char *)wifi_config.ap.ssid);
    const size_t password_length = strlen(CONFIG_APP_MIRROR_AP_PASSWORD);
    if (password_length > 0) {
        snprintf((char *)wifi_config.ap.password,
                 sizeof(wifi_config.ap.password), "%s",
                 CONFIG_APP_MIRROR_AP_PASSWORD);
    }
    wifi_config.ap.channel = 6;
    wifi_config.ap.max_connection = 1;
    wifi_config.ap.authmode =
        password_length == 0 ? WIFI_AUTH_OPEN : WIFI_AUTH_WPA2_PSK;
    wifi_config.ap.pmf_cfg.required = false;

    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_AP));
    ESP_ERROR_CHECK(esp_wifi_set_config(WIFI_IF_AP, &wifi_config));
    ESP_ERROR_CHECK(esp_wifi_set_ps(WIFI_PS_NONE));
    ESP_ERROR_CHECK(esp_wifi_start());

    esp_netif_ip_info_t ip_info;
    char address[16] = "192.168.4.1";
    if (esp_netif_get_ip_info(s_ap_netif, &ip_info) == ESP_OK) {
        snprintf(address, sizeof(address), IPSTR, IP2STR(&ip_info.ip));
    }
    char detail[24];
    snprintf(detail, sizeof(detail), "%s:%d", address,
             CONFIG_APP_MIRROR_TCP_PORT);
    mirror_display_status("WAITING FOR PHONE", detail, MIRROR_COLOR_ICE);
    ESP_LOGI(TAG,
             "AP SSID=%s address=%s tcp_port=%d free_heap=%" PRIu32
             " largest_block=%" PRIu32,
             CONFIG_APP_MIRROR_AP_SSID, address,
             CONFIG_APP_MIRROR_TCP_PORT,
             (uint32_t)heap_caps_get_free_size(MALLOC_CAP_8BIT),
             (uint32_t)heap_caps_get_largest_free_block(MALLOC_CAP_8BIT));
}

static int create_server_socket(void)
{
    int server = socket(AF_INET, SOCK_STREAM, IPPROTO_IP);
    ESP_RETURN_ON_FALSE(server >= 0, -1, TAG, "socket create failed: errno=%d",
                        errno);
    int reuse = 1;
    setsockopt(server, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));

    struct sockaddr_in address = {
        .sin_family = AF_INET,
        .sin_port = htons(CONFIG_APP_MIRROR_TCP_PORT),
        .sin_addr.s_addr = htonl(INADDR_ANY),
    };
    if (bind(server, (struct sockaddr *)&address, sizeof(address)) != 0) {
        ESP_LOGE(TAG, "bind failed: errno=%d", errno);
        close(server);
        return -1;
    }
    if (listen(server, 1) != 0) {
        ESP_LOGE(TAG, "listen failed: errno=%d", errno);
        close(server);
        return -1;
    }
    return server;
}

static void udp_stream_task(void *arg)
{
    (void)arg;
    uint8_t *packet = heap_caps_malloc(mirror_display_chunk_capacity(),
                                       MALLOC_CAP_DMA | MALLOC_CAP_8BIT);
    if (packet == NULL) {
        ESP_LOGE(TAG, "UDP packet buffer allocation failed");
        vTaskDelete(NULL);
        return;
    }

    int socket_fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_IP);
    if (socket_fd < 0) {
        ESP_LOGE(TAG, "UDP socket create failed: errno=%d", errno);
        heap_caps_free(packet);
        vTaskDelete(NULL);
        return;
    }

    int receive_buffer_size = 65535;
    setsockopt(socket_fd, SOL_SOCKET, SO_RCVBUF, &receive_buffer_size,
               sizeof(receive_buffer_size));
    struct timeval receive_timeout = {
        .tv_sec = 0,
        .tv_usec = 100 * 1000,
    };
    setsockopt(socket_fd, SOL_SOCKET, SO_RCVTIMEO, &receive_timeout,
               sizeof(receive_timeout));
    struct sockaddr_in address = {
        .sin_family = AF_INET,
        .sin_port = htons(CONFIG_APP_MIRROR_TCP_PORT),
        .sin_addr.s_addr = htonl(INADDR_ANY),
    };
    if (bind(socket_fd, (struct sockaddr *)&address, sizeof(address)) != 0) {
        ESP_LOGE(TAG, "UDP bind failed: errno=%d", errno);
        close(socket_fd);
        heap_caps_free(packet);
        vTaskDelete(NULL);
        return;
    }
    ESP_LOGI(TAG, "UDP fast path listening on port %d",
             CONFIG_APP_MIRROR_TCP_PORT);

    bool have_sequence = false;
    bool have_session = false;
    uint32_t last_sequence = 0;
    uint32_t last_session_token = 0;
    uint32_t packet_count = 0;
    uint32_t frame_count = 0;
    uint32_t drawn_record_count = 0;
    uint32_t draw_group_count = 0;
    uint64_t udp_payload_bytes = 0;
    uint64_t raw_equivalent_bytes = 0;
    uint8_t seen_datagrams[32] = {0};
    uint8_t last_datagram_count = 0;
    int64_t frame_started_us = 0;
    repair_tracker_t repair_tracker = {0};
    uint32_t telemetry_reported_sequence = 0;
    bool have_telemetry_sequence = false;
    uint32_t telemetry_frame_count = 0;
    uint64_t telemetry_total_us = 0;
    uint32_t telemetry_total_missing = 0;

    for (;;) {
        struct sockaddr_in source;
        socklen_t source_length = sizeof(source);
        int received = recvfrom(socket_fd, packet,
                                mirror_display_chunk_capacity(), 0,
                                (struct sockaddr *)&source, &source_length);
        int64_t now_us = esp_timer_get_time();
        if (received < 0) {
            if (have_sequence &&
                !datagram_set_complete(seen_datagrams,
                                       last_datagram_count) &&
                now_us - frame_started_us > FRAME_REPAIR_TIMEOUT_US) {
                request_frame_repair(&repair_tracker, last_sequence,
                                     seen_datagrams, last_datagram_count,
                                     now_us);
            }
            continue;
        }
        if (received < MIRROR_UDP_HEADER_SIZE) {
            continue;
        }
        if (navigation_is_active()) {
            continue;
        }
        uint16_t protocol_version = read_le16(packet + 4);
        if (packet[0] != 'M' || packet[1] != 'I' ||
            packet[2] != 'R' || packet[3] != 'U' ||
            (protocol_version != MIRROR_UDP_PROTOCOL_VERSION &&
             protocol_version != MIRROR_UDP_PROTOCOL_VERSION_LEGACY)) {
            continue;
        }

        bool legacy_protocol =
            protocol_version == MIRROR_UDP_PROTOCOL_VERSION_LEGACY;
        uint16_t pixel_format = read_le16(packet + 6);
        size_t tile_pixel_bytes =
            pixel_format == MIRROR_PIXEL_FORMAT_RGB332 ? 1 :
            pixel_format == MIRROR_PIXEL_FORMAT_RGB565_BE ? 2 : 0;
        uint32_t sequence = read_le32(packet + 8);
        uint8_t datagram_index = packet[12];
        uint8_t datagram_count = packet[13];
        uint16_t record_count = read_le16(packet + 14);
        uint32_t payload_size = read_le32(packet + 16);
        uint32_t viewport_version = read_le32(packet + 20);
        uint32_t session_token = read_le32(packet + 24);
        uint16_t control_port = read_le16(packet + 28);
        size_t legacy_record_size =
            MIRROR_TILE_RECORD_HEADER_SIZE +
            (size_t)MIRROR_TILE_SIZE * MIRROR_TILE_SIZE * tile_pixel_bytes;
        if (tile_pixel_bytes == 0 ||
            datagram_count == 0 || datagram_index >= datagram_count ||
            record_count > MIRROR_UDP_MAX_RECORDS_PER_DATAGRAM ||
            control_port == 0 || session_token == 0 ||
            received != MIRROR_UDP_HEADER_SIZE + (int)payload_size ||
            (legacy_protocol &&
             payload_size !=
                 (uint32_t)record_count * legacy_record_size)) {
            continue;
        }
        mirror_control_set_peer(source.sin_addr.s_addr, control_port,
                                session_token, viewport_version);
        if (!have_session || session_token != last_session_token) {
            have_session = true;
            last_session_token = session_token;
            have_sequence = false;
            memset(seen_datagrams, 0, sizeof(seen_datagrams));
            memset(&repair_tracker, 0, sizeof(repair_tracker));
            have_telemetry_sequence = false;
            ESP_LOGI(TAG, "new video session token=%08lx",
                     (unsigned long)session_token);
        }
        if (have_sequence && sequence < last_sequence) {
            continue;
        }
        if (!have_sequence || sequence != last_sequence) {
            if (have_sequence &&
                !datagram_set_complete(seen_datagrams,
                                       last_datagram_count)) {
                request_frame_repair(&repair_tracker, last_sequence,
                                     seen_datagrams, last_datagram_count,
                                     now_us);
            }
            last_sequence = sequence;
            have_sequence = true;
            last_datagram_count = datagram_count;
            frame_started_us = now_us;
            memset(seen_datagrams, 0, sizeof(seen_datagrams));
            ++frame_count;
        } else if (datagram_count != last_datagram_count) {
            continue;
        }
        uint8_t seen_mask = (uint8_t)(1u << (datagram_index & 0x07));
        uint8_t *seen_byte =
            &seen_datagrams[(datagram_index >> 3) &
                            (sizeof(seen_datagrams) - 1)];
        if ((*seen_byte & seen_mask) != 0) {
            continue;
        }
        *seen_byte |= seen_mask;

        mirror_display_tile_t
            records[MIRROR_UDP_MAX_RECORDS_PER_DATAGRAM];
        size_t offset = MIRROR_UDP_HEADER_SIZE;
        size_t payload_end = MIRROR_UDP_HEADER_SIZE + payload_size;
        bool records_ok = true;
        for (uint16_t record = 0; record < record_count; ++record) {
            size_t record_header_size =
                legacy_protocol ? MIRROR_TILE_RECORD_HEADER_SIZE
                                : MIRROR_UDP_TILE_HEADER_SIZE;
            if (offset + record_header_size > payload_end) {
                records_ok = false;
                break;
            }
            int x = packet[offset];
            int y = packet[offset + 1];
            int width = packet[offset + 2];
            int height = packet[offset + 3];
            uint8_t encoding =
                legacy_protocol ? MIRROR_UDP_TILE_ENCODING_RAW
                                : packet[offset + 4];
            if (width <= 0 || height <= 0 ||
                width > MIRROR_TILE_SIZE || height > MIRROR_TILE_SIZE ||
                x + width > MIRROR_WIDTH || y + height > MIRROR_HEIGHT) {
                records_ok = false;
                break;
            }
            size_t pixel_count = (size_t)width * height;
            size_t data_size = 0;
            const uint8_t *encoded =
                packet + offset + record_header_size;
            if (pixel_format == MIRROR_PIXEL_FORMAT_RGB332) {
                data_size =
                    legacy_protocol
                    ? pixel_count
                    : udp_tile_data_size(encoding, pixel_count);
            } else if (encoding == MIRROR_UDP_TILE_ENCODING_RAW) {
                data_size = pixel_count * sizeof(uint16_t);
            }
            if (data_size == 0 ||
                offset + record_header_size + data_size > payload_end) {
                records_ok = false;
                break;
            }

            const uint8_t *tile_data = encoded;
            if (pixel_format == MIRROR_PIXEL_FORMAT_RGB332 &&
                !legacy_protocol &&
                encoding != MIRROR_UDP_TILE_ENCODING_RAW) {
                if (!decode_rgb332_tile(encoding, encoded, data_size,
                                        pixel_count,
                                        s_decoded_tiles[record])) {
                    records_ok = false;
                    break;
                }
                tile_data = s_decoded_tiles[record];
            }
            records[record] = (mirror_display_tile_t){
                .x = x,
                .y = y,
                .width = width,
                .height = height,
                .data = tile_data,
            };
            offset += record_header_size + data_size;
        }
        if (!records_ok || offset != payload_end) {
            continue;
        }

        for (uint16_t first = 0; first < record_count;) {
            uint16_t end = (uint16_t)(first + 1);
            int expected_x = records[first].x + records[first].width;
            while (end < record_count &&
                   records[end].y == records[first].y &&
                   records[end].height == records[first].height &&
                   records[end].x == expected_x) {
                expected_x += records[end].width;
                ++end;
            }
            size_t group_count = (size_t)end - first;
            esp_err_t err =
                pixel_format == MIRROR_PIXEL_FORMAT_RGB332
                ? mirror_display_draw_tile_group_rgb332(
                      &records[first], group_count)
                : mirror_display_draw_tile_group_rgb565(
                      &records[first], group_count);
            if (err != ESP_OK) {
                ESP_LOGW(TAG, "draw group failed: %s",
                         esp_err_to_name(err));
                records_ok = false;
                break;
            }
            drawn_record_count += group_count;
            ++draw_group_count;
            first = end;
        }
        if (!records_ok) {
            continue;
        }
        udp_payload_bytes += payload_size;
        raw_equivalent_bytes +=
            (uint64_t)record_count * MIRROR_TILE_SIZE * MIRROR_TILE_SIZE *
            tile_pixel_bytes;
        bool frame_complete =
            datagram_set_complete(seen_datagrams, datagram_count);
        if (frame_complete || datagram_index + 1 == datagram_count) {
            uint16_t missing_count =
                datagram_missing_count(seen_datagrams, datagram_count);
            if (missing_count > 0) {
                request_frame_repair(&repair_tracker, sequence,
                                     seen_datagrams, datagram_count,
                                     now_us);
            }
            if (!have_telemetry_sequence ||
                telemetry_reported_sequence != sequence) {
                uint32_t frame_us =
                    (uint32_t)(now_us - frame_started_us);
                if (mirror_control_post_stream_telemetry(
                        sequence, datagram_count, missing_count,
                        frame_us)) {
                    telemetry_reported_sequence = sequence;
                    have_telemetry_sequence = true;
                    ++telemetry_frame_count;
                    telemetry_total_us += frame_us;
                    telemetry_total_missing += missing_count;
                    if (telemetry_frame_count % 60 == 0) {
                        ESP_LOGI(TAG,
                                 "telemetry frames=%" PRIu32
                                 " avg_frame=%" PRIu32
                                 " ms avg_missing=%" PRIu32,
                                 telemetry_frame_count,
                                 (uint32_t)(telemetry_total_us /
                                            telemetry_frame_count / 1000),
                                 (uint32_t)(telemetry_total_missing /
                                            telemetry_frame_count));
                    }
                }
            }
        }
        if (datagram_index + 1 == datagram_count) {
            mirror_input_render_overlay_if_needed();
        }
        ++packet_count;
        if (packet_count % 500 == 0) {
            ESP_LOGI(TAG,
                     "UDP packets=%" PRIu32 " frames=%" PRIu32
                     " records=%" PRIu32 " draw_groups=%" PRIu32
                     " wire=%llu raw=%llu",
                     packet_count, frame_count, drawn_record_count,
                     draw_group_count,
                     (unsigned long long)udp_payload_bytes,
                     (unsigned long long)raw_equivalent_bytes);
        }
    }
}

static void mirror_server_task(void *arg)
{
    (void)arg;
    uint8_t *receive_buffer =
        heap_caps_malloc(mirror_display_chunk_capacity(),
                         MALLOC_CAP_DMA | MALLOC_CAP_8BIT);
    if (receive_buffer == NULL) {
        ESP_LOGE(TAG, "mirror receive buffer allocation failed");
        mirror_display_status("OUT OF MEMORY", "RESTART DEVICE",
                              MIRROR_COLOR_AMBER);
        vTaskDelete(NULL);
        return;
    }
    int server = create_server_socket();
    if (server < 0) {
        mirror_display_status("NETWORK ERROR", "RESTART DEVICE",
                              MIRROR_COLOR_AMBER);
        vTaskDelete(NULL);
        return;
    }

    uint32_t frame_count = 0;
    for (;;) {
        struct sockaddr_storage client_address;
        socklen_t client_length = sizeof(client_address);
        int client =
            accept(server, (struct sockaddr *)&client_address, &client_length);
        if (client < 0) {
            ESP_LOGW(TAG, "accept failed: errno=%d", errno);
            vTaskDelay(pdMS_TO_TICKS(500));
            continue;
        }

        int no_delay = 1;
        setsockopt(client, IPPROTO_TCP, TCP_NODELAY, &no_delay,
                   sizeof(no_delay));
        int keep_alive = 1;
        setsockopt(client, SOL_SOCKET, SO_KEEPALIVE, &keep_alive,
                   sizeof(keep_alive));
        int receive_buffer_size = 65535;
        if (setsockopt(client, SOL_SOCKET, SO_RCVBUF, &receive_buffer_size,
                       sizeof(receive_buffer_size)) != 0) {
            ESP_LOGW(TAG, "SO_RCVBUF failed: errno=%d", errno);
        }
        struct timeval timeout = {
            .tv_sec = 120,
            .tv_usec = 0,
        };
        setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, &timeout,
                   sizeof(timeout));
        ESP_LOGI(TAG, "phone connected");
        mirror_display_status("PHONE CONNECTED", "WAITING FOR FRAME",
                              MIRROR_COLOR_GREEN);
        const char ready[] = "MOTO-SPLIT READY\n";
        send(client, ready, sizeof(ready) - 1, 0);

        bool streaming = false;
        uint32_t stats_frames = 0;
        int64_t stats_start_us = esp_timer_get_time();
        uint8_t header[MIRROR_HEADER_SIZE];
        while (receive_exact(client, header, sizeof(header))) {
            bool valid =
                header[0] == MIRROR_PROTOCOL_MAGIC_0 &&
                header[1] == MIRROR_PROTOCOL_MAGIC_1 &&
                header[2] == MIRROR_PROTOCOL_MAGIC_2 &&
                header[3] == MIRROR_PROTOCOL_MAGIC_3 &&
                read_le16(header + 4) == MIRROR_PROTOCOL_VERSION &&
                read_le16(header + 6) == MIRROR_WIDTH &&
                read_le16(header + 8) == MIRROR_HEIGHT &&
                (read_le16(header + 10) == MIRROR_PIXEL_FORMAT_RGB565_BE ||
                 read_le16(header + 10) == MIRROR_PIXEL_FORMAT_RGB332);
            uint32_t sequence = read_le32(header + 12);
            uint32_t payload_size = read_le32(header + 16);
            uint16_t pixel_format = read_le16(header + 10);
            size_t tile_pixel_bytes =
                pixel_format == MIRROR_PIXEL_FORMAT_RGB332 ? 1 : 2;
            uint32_t tile_record_size =
                MIRROR_TILE_RECORD_HEADER_SIZE +
                MIRROR_TILE_SIZE * MIRROR_TILE_SIZE * tile_pixel_bytes;
            const uint32_t max_record_count =
                (MIRROR_WIDTH / MIRROR_TILE_SIZE) *
                (MIRROR_HEIGHT / MIRROR_TILE_SIZE);
            const uint32_t max_payload_size =
                sizeof(uint32_t) + max_record_count * tile_record_size;
            if (!valid || payload_size < sizeof(uint32_t) ||
                payload_size > max_payload_size ||
                (payload_size - sizeof(uint32_t)) % tile_record_size !=
                    0) {
                ESP_LOGW(TAG,
                         "invalid header magic=%c%c%c%c version=%u"
                         " size=%ux%u format=%u seq=%" PRIu32
                         " payload=%" PRIu32,
                         header[0], header[1], header[2], header[3],
                         read_le16(header + 4), read_le16(header + 6),
                         read_le16(header + 8), pixel_format, sequence,
                         payload_size);
                break;
            }

            if (!streaming) {
                streaming = true;
                ESP_LOGI(TAG, "first mirror frame seq=%" PRIu32, sequence);
            }
            uint8_t count_buffer[sizeof(uint32_t)];
            if (!receive_exact(client, count_buffer, sizeof(count_buffer))) {
                break;
            }
            uint32_t record_count = read_le32(count_buffer);
            if (record_count > max_record_count ||
                payload_size !=
                    sizeof(uint32_t) + record_count * tile_record_size) {
                ESP_LOGW(TAG, "invalid tile count=%" PRIu32, record_count);
                break;
            }

            bool frame_ok = true;
            for (uint32_t record = 0; record < record_count; ++record) {
                uint8_t tile_header[MIRROR_TILE_RECORD_HEADER_SIZE];
                if (!receive_exact(client, tile_header,
                                   sizeof(tile_header))) {
                    frame_ok = false;
                    break;
                }
                int x = tile_header[0];
                int y = tile_header[1];
                int width = tile_header[2];
                int height = tile_header[3];
                size_t tile_bytes =
                    (size_t)width * height * tile_pixel_bytes;
                if (tile_bytes == 0 ||
                    tile_bytes > mirror_display_chunk_capacity() ||
                    !receive_exact(client, receive_buffer, tile_bytes)) {
                    frame_ok = false;
                    break;
                }
                esp_err_t err =
                    pixel_format == MIRROR_PIXEL_FORMAT_RGB332
                    ? mirror_display_draw_tile_rgb332(
                          x, y, width, height, receive_buffer, tile_bytes)
                    : mirror_display_draw_tile(
                          x, y, width, height, receive_buffer, tile_bytes);
                if (err != ESP_OK) {
                    ESP_LOGE(TAG, "tile draw failed: %s",
                             esp_err_to_name(err));
                    frame_ok = false;
                    break;
                }
            }
            if (!frame_ok) {
                break;
            }

            ++frame_count;
            ++stats_frames;
            if (frame_count % 100 == 0) {
                ESP_LOGI(TAG, "frames=%" PRIu32 " latest_seq=%" PRIu32,
                         frame_count, sequence);
            }
            int64_t now_us = esp_timer_get_time();
            uint32_t elapsed_ms =
                (uint32_t)((now_us - stats_start_us) / 1000);
            if (stats_frames >= 50 && elapsed_ms > 0) {
                uint32_t bytes = stats_frames * payload_size;
                ESP_LOGI(TAG,
                         "stats: %" PRIu32 " frames in %" PRIu32
                         " ms, %" PRIu32 " kbit/s",
                         stats_frames, elapsed_ms,
                         (uint32_t)(((uint64_t)bytes * 8) / elapsed_ms));
                stats_frames = 0;
                stats_start_us = now_us;
            }
        }

        close(client);
        ESP_LOGW(TAG, "phone disconnected after %" PRIu32 " frames",
                 frame_count);
        mirror_display_status("DISCONNECTED", "WAITING FOR PHONE",
                              MIRROR_COLOR_AMBER);
    }
}

void app_main(void)
{
    ESP_ERROR_CHECK(mirror_display_init());
    mirror_display_status("STARTING WIFI", CONFIG_APP_MIRROR_AP_SSID,
                          MIRROR_COLOR_ICE);
    wifi_init_ap();
    mirror_control_init();
    navigation_init();
    esp_err_t touch_err = mirror_input_init();
    if (touch_err != ESP_OK) {
        ESP_LOGW(TAG, "touch unavailable, mirror-only mode: %s",
                 esp_err_to_name(touch_err));
    }

    BaseType_t created =
        xTaskCreate(mirror_server_task, "mirror_server", 8192, NULL, 5, NULL);
    ESP_ERROR_CHECK(created == pdPASS ? ESP_OK : ESP_ERR_NO_MEM);
    created =
        xTaskCreate(udp_stream_task, "mirror_udp", 4096, NULL, 5, NULL);
    ESP_ERROR_CHECK(created == pdPASS ? ESP_OK : ESP_ERR_NO_MEM);
    ESP_LOGI(TAG,
             "mirror ready: join %s and stream UDP v5 to port %d",
             CONFIG_APP_MIRROR_AP_SSID, CONFIG_APP_MIRROR_TCP_PORT);
}
