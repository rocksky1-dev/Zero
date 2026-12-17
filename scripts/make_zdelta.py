#!/usr/bin/env python3
"""Generate a ZDELTA1 binary delta patch from old_apk -> new_apk.

Format:
  MAGIC: 8 bytes b"ZDELTA1\n"
  base_size: uint32_be
  target_size: uint32_be
  payload: zlib-compressed stream of ops:
    0x00 (COPY): uint32_be base_offset, uint32_be length
    0x01 (ADD):  uint32_be length, raw bytes[length]
"""
import struct
import sys
import zlib
from pathlib import Path

MAGIC = b"ZDELTA1\n"
BLOCK = 4096


def build_index(base: bytes) -> dict[bytes, list[int]]:
    idx: dict[bytes, list[int]] = {}
    limit = len(base) - BLOCK
    for pos in range(0, limit + 1, BLOCK):
        key = base[pos:pos + BLOCK]
        bucket = idx.get(key)
        if bucket is None:
            idx[key] = [pos]
        elif len(bucket) < 4:
            bucket.append(pos)
    return idx


def make_delta(old_path: Path, new_path: Path, out_path: Path) -> None:
    base = old_path.read_bytes()
    target = new_path.read_bytes()
    idx = build_index(base)

    ops = bytearray()
    lit = bytearray()

    def flush_lit() -> None:
        if lit:
            ops.append(1)
            ops.extend(struct.pack(">I", len(lit)))
            ops.extend(lit)
            lit.clear()

    i = 0
    n = len(target)
    base_len = len(base)
    while i < n:
        if i + BLOCK <= n:
            chunk = target[i:i + BLOCK]
            candidates = idx.get(chunk)
            if candidates:
                best_off = candidates[0]
                best_len = BLOCK
                for off in candidates:
                    # Extend match forward
                    j = BLOCK
                    max_j = min(n - i, base_len - off)
                    # Fast 4KB block jumps first
                    while j + BLOCK <= max_j and target[i + j:i + j + BLOCK] == base[off + j:off + j + BLOCK]:
                        j += BLOCK
                    while j < max_j and target[i + j] == base[off + j]:
                        j += 1
                    if j > best_len:
                        best_len = j
                        best_off = off
                flush_lit()
                ops.append(0)
                ops.extend(struct.pack(">II", best_off, best_len))
                i += best_len
                continue
        # Advance in small step when unmatched
        step = min(16, n - i)
        lit.extend(target[i:i + step])
        i += step

    flush_lit()
    compressed = zlib.compress(bytes(ops), level=9)
    with out_path.open("wb") as f:
        f.write(MAGIC)
        f.write(struct.pack(">II", base_len, n))
        f.write(compressed)

    ratio = (out_path.stat().st_size / max(1, n)) * 100
    print(f"Created {out_path.name}: {out_path.stat().st_size:,} bytes ({ratio:.1f}% of full APK)")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        print("Usage: make_zdelta.py <old.apk> <new.apk> <out.zdelta>")
        sys.exit(1)
    make_delta(Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]))
