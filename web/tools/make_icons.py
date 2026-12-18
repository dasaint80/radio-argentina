"""Draws the app icons (light-blue / white / light-blue bands, a sun, radio waves) as PNGs.

Pure Python, no imaging library needed. Usage: python make_icons.py <output folder>
"""
import math
import struct
import sys
import zlib
from pathlib import Path

CELESTE = (0x74, 0xAC, 0xDF)
WHITE = (0xFF, 0xFF, 0xFF)
SUN = (0xF6, 0xB4, 0x0E)
INK = (0x0E, 0x16, 0x21)


def pixel(x: float, y: float) -> tuple:
    """Colour at a point of a 1x1 design (0..1 in both axes)."""
    dx, dy = x - 0.5, y - 0.5
    r = math.hypot(dx, dy)
    # Radio waves left and right of the sun.
    if abs(dy) < 0.75 * abs(dx):
        for radius in (0.215, 0.33):
            if abs(r - radius) < 0.022:
                return INK
    if r < 0.105:
        return SUN
    if 0.37 < y < 0.63:
        return WHITE
    return CELESTE


def png(size: int, samples: int = 3) -> bytes:
    rows = bytearray()
    for py in range(size):
        rows.append(0)  # filter: none
        for px in range(size):
            acc = [0, 0, 0]
            for sy in range(samples):  # simple supersampling for smooth edges
                for sx in range(samples):
                    c = pixel((px + (sx + 0.5) / samples) / size, (py + (sy + 0.5) / samples) / size)
                    for i in range(3):
                        acc[i] += c[i]
            n = samples * samples
            rows.extend(round(v / n) for v in acc)

    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    header = struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)  # 8-bit RGB
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(bytes(rows), 9)) + chunk(b"IEND", b"")


if __name__ == "__main__":
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    for size in (192, 512):
        (out / f"icon-{size}.png").write_bytes(png(size))
    (out / "apple-touch-icon.png").write_bytes(png(180))
    print("wrote", sorted(p.name for p in out.glob("*.png")))
