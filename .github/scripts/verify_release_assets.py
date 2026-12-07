#!/usr/bin/env python3
"""Verify the exact, safe-to-publish Zotify Music release asset set."""
from __future__ import annotations

import argparse
import re
import sys
import zipfile
from pathlib import Path


ANDROID = {
    "Zotify.Music.apk": b"PK",
    "Zotify.Music_arm64-v8a.apk": b"PK",
    "Zotify.Music_armeabi-v7a.apk": b"PK",
    "Zotify.Music_x86_64.apk": b"PK",
    "ZotifyMusicTV.apk": b"PK",
    "ZotifyMusicTV_arm64-v8a.apk": b"PK",
    "ZotifyMusicTV_armeabi-v7a.apk": b"PK",
    "ZotifyMusicTV_x86_64.apk": b"PK",
}


def desktop_names(version: str) -> dict[str, bytes]:
    return {
        f"Zotify-Music-v{version}-windows-x64.exe": b"MZ",
        f"Zotify-Music-v{version}-windows-x64.msi": bytes.fromhex("d0cf11e0"),
        f"Zotify-Music-v{version}-windows-x64-portable.zip": b"PK",
        f"Zotify-Music-v{version}-linux-x86_64.AppImage": b"\x7fELF",
        f"Zotify-Music-v{version}-linux-x86_64.deb": b"!<arch>",
        f"Zotify-Music-v{version}-linux-x86_64.rpm": bytes.fromhex("edabeedb"),
        f"Zotify-Music-v{version}-macos-arm64.dmg": b"koly",
        f"Zotify-Music-v{version}-macos-arm64.pkg": b"xar!",
        f"Zotify-Music-v{version}-macos-x86_64.dmg": b"koly",
        f"Zotify-Music-v{version}-macos-x86_64.pkg": b"xar!",
    }


def check_zip(path: Path) -> None:
    if path.suffix.lower() not in {".apk", ".zip"}:
        return
    with zipfile.ZipFile(path) as archive:
        if archive.testzip() is not None:
            raise ValueError(f"corrupt ZIP member in {path.name}")


def check_signature(path: Path, magic: bytes) -> None:
    data = path.read_bytes()
    if magic == b"koly":
        # UDIF disk images store the koly trailer near the end, not at offset zero.
        valid = magic in data[-512:]
    else:
        valid = data.startswith(magic)
    if not valid:
        raise ValueError(f"invalid package signature: {path.name}")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--directory", required=True, type=Path)
    parser.add_argument("--version", required=True)
    args = parser.parse_args()

    expected = {**ANDROID, **desktop_names(args.version)}
    actual = {p.name for p in args.directory.iterdir() if p.is_file()}
    if actual != set(expected):
        missing = sorted(set(expected) - actual)
        unexpected = sorted(actual - set(expected))
        raise ValueError(f"asset set mismatch; missing={missing}, unexpected={unexpected}")

    for name, magic in expected.items():
        path = args.directory / name
        if path.stat().st_size == 0:
            raise ValueError(f"empty package: {name}")
        check_signature(path, magic)
        check_zip(path)

    if not re.fullmatch(r"\d+\.\d+(?:\.\d+)?", args.version):
        raise ValueError(f"invalid release version: {args.version}")
    print(f"Verified {len(expected)} release packages for Zotify Music {args.version}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, zipfile.BadZipFile) as exc:
        print(f"release asset verification failed: {exc}", file=sys.stderr)
        raise SystemExit(1)
