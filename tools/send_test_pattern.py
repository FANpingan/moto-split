#!/usr/bin/env python3
"""Send a moving 240x240 RGB565 test pattern to the ESP32 mirror."""

import argparse
import socket
import struct
import time

WIDTH = 240
HEIGHT = 240
FRAME_BYTES = WIDTH * HEIGHT * 2
HEADER = struct.Struct("<4sHHHHII")


def rgb565(red: int, green: int, blue: int) -> int:
    return ((red >> 3) << 11) | ((green >> 2) << 5) | (blue >> 3)


def write_pixel(frame: bytearray, x: int, y: int, color: int) -> None:
    offset = (y * WIDTH + x) * 2
    frame[offset] = color >> 8
    frame[offset + 1] = color & 0xFF


def fill_rect(
    frame: bytearray, x: int, y: int, width: int, height: int, color: int
) -> None:
    for row in range(y, min(y + height, HEIGHT)):
        for column in range(x, min(x + width, WIDTH)):
            write_pixel(frame, column, row, color)


def make_base_frame() -> bytearray:
    frame = bytearray(FRAME_BYTES)
    background = rgb565(4, 10, 28)
    for offset in range(0, FRAME_BYTES, 2):
        frame[offset] = background >> 8
        frame[offset + 1] = background & 0xFF

    fill_rect(frame, 20, 20, 70, 50, rgb565(255, 32, 32))
    fill_rect(frame, 150, 20, 70, 50, rgb565(32, 255, 32))
    fill_rect(frame, 20, 170, 70, 50, rgb565(32, 64, 255))
    fill_rect(frame, 150, 170, 70, 50, rgb565(240, 240, 240))

    ice = rgb565(32, 220, 255)
    fill_rect(frame, 0, 116, WIDTH, 3, ice)
    fill_rect(frame, 116, 0, 3, HEIGHT, ice)
    return frame


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="192.168.4.1")
    parser.add_argument("--port", type=int, default=81)
    parser.add_argument("--fps", type=float, default=6.0)
    parser.add_argument(
        "--frames", type=int, default=0, help="stop after N frames; 0 means forever"
    )
    args = parser.parse_args()

    base = make_base_frame()
    interval = 1.0 / max(args.fps, 0.1)

    with socket.create_connection((args.host, args.port), timeout=3) as sock:
        sock.settimeout(1)
        try:
            print(sock.recv(64).decode(errors="replace").strip())
        except TimeoutError:
            pass
        sock.settimeout(10)
        print(f"streaming test frames to {args.host}:{args.port}, Ctrl+C to stop")

        sequence = 0
        x = 0
        while args.frames <= 0 or sequence < args.frames:
            frame = bytearray(base)
            fill_rect(frame, x, 70, 10, 100, rgb565(255, 230, 32))
            header = HEADER.pack(
                b"MIRR", 1, WIDTH, HEIGHT, 1, sequence, len(frame)
            )
            sock.sendall(header)
            sock.sendall(frame)
            print(f"\rframe {sequence}", end="", flush=True)
            sequence += 1
            x = (x + 6) % WIDTH
            time.sleep(interval)
        print("\ntest pattern complete")


if __name__ == "__main__":
    try:
        main()
    except (KeyboardInterrupt, ConnectionError, OSError) as error:
        print(f"\nstopped: {error}")
