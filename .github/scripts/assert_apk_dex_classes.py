#!/usr/bin/env python3
"""Assert that requested Java classes are defined in an APK's DEX files."""

from __future__ import annotations

import argparse
import re
import struct
import sys
import zipfile
from pathlib import Path


def read_uleb128(data: bytes, offset: int) -> tuple[int, int]:
    value = 0
    shift = 0
    while True:
        if offset >= len(data) or shift > 35:
            raise ValueError("invalid DEX ULEB128 value")
        byte = data[offset]
        offset += 1
        value |= (byte & 0x7F) << shift
        if byte < 0x80:
            return value, offset
        shift += 7


def dex_defines(dex: bytes, expected_descriptors: set[bytes]) -> set[bytes]:
    if len(dex) < 112 or not dex.startswith(b"dex\n"):
        raise ValueError("invalid or truncated DEX file")

    string_count, string_ids_off = struct.unpack_from("<II", dex, 56)
    type_count, type_ids_off = struct.unpack_from("<II", dex, 64)
    class_count, class_defs_off = struct.unpack_from("<II", dex, 96)
    if string_ids_off + string_count * 4 > len(dex):
        raise ValueError("DEX string ID table is outside the file")
    if type_ids_off + type_count * 4 > len(dex):
        raise ValueError("DEX type ID table is outside the file")
    if class_defs_off + class_count * 32 > len(dex):
        raise ValueError("DEX class definition table is outside the file")

    found: set[bytes] = set()
    for class_number in range(class_count):
        class_item = class_defs_off + class_number * 32
        (type_index,) = struct.unpack_from("<I", dex, class_item)
        if type_index >= type_count:
            raise ValueError("DEX class definition has an invalid type index")
        (descriptor_index,) = struct.unpack_from("<I", dex, type_ids_off + type_index * 4)
        if descriptor_index >= string_count:
            raise ValueError("DEX type ID has an invalid descriptor index")
        (string_data_off,) = struct.unpack_from("<I", dex, string_ids_off + descriptor_index * 4)
        if string_data_off >= len(dex):
            raise ValueError("DEX string data offset is outside the file")
        _utf16_length, data_start = read_uleb128(dex, string_data_off)
        data_end = dex.find(b"\0", data_start)
        if data_end < 0:
            raise ValueError("DEX class descriptor is not terminated")
        descriptor = dex[data_start:data_end]
        if descriptor in expected_descriptors:
            found.add(descriptor)
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path, help="APK whose DEX class definitions are checked")
    parser.add_argument("classes", nargs="+", help="fully qualified class names")
    args = parser.parse_args()
    expected = {f"L{name.replace('.', '/')};".encode("ascii") for name in args.classes}

    try:
        with zipfile.ZipFile(args.apk) as apk:
            dex_names = sorted(
                (name for name in apk.namelist() if re.fullmatch(r"classes(?:[2-9][0-9]*)?\.dex", name)),
                key=lambda name: 1 if name == "classes.dex" else int(name[7:-4]),
            )
            if not dex_names:
                raise ValueError("APK contains no classes.dex files")
            found: set[bytes] = set()
            for dex_name in dex_names:
                found.update(dex_defines(apk.read(dex_name), expected))
    except (OSError, zipfile.BadZipFile, KeyError, ValueError, struct.error) as error:
        print(f"DEX class verification failed: {error}", file=sys.stderr)
        return 2

    missing = expected - found
    for descriptor in sorted(found):
        print(f"PASS: DEX defines {descriptor.decode('ascii')[1:-1].replace('/', '.')}")
    if missing:
        for descriptor in sorted(missing):
            print(f"FAIL: DEX does not define {descriptor.decode('ascii')[1:-1].replace('/', '.')}", file=sys.stderr)
        return 1
    print(f"Verified {len(expected)} required class definition(s) in {len(dex_names)} DEX file(s).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
