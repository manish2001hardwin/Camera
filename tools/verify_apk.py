#!/usr/bin/env python3
"""Release gates for a built APK: permissions and 16 KB page alignment.

    python3 tools/verify_apk.py app.apk --aapt2 /path/to/aapt2
"""
import argparse
import re
import struct
import subprocess
import sys
import zipfile

FORBIDDEN = {"android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"}
PAGE = 16384
PT_LOAD = 1


def load_alignments(elf):
    """Return (is_64_bit, [p_align of every PT_LOAD segment])."""
    if elf[:4] != b"\x7fELF" or elf[5] != 1:
        raise ValueError("not a little-endian ELF file")
    wide = elf[4] == 2
    if wide:
        phoff, = struct.unpack_from("<Q", elf, 32)
        size, count = struct.unpack_from("<HH", elf, 54)
        align_at, fmt = 48, "<Q"
    else:
        phoff, = struct.unpack_from("<I", elf, 28)
        size, count = struct.unpack_from("<HH", elf, 42)
        align_at, fmt = 28, "<I"
    result = []
    for i in range(count):
        start = phoff + i * size
        if struct.unpack_from("<I", elf, start)[0] == PT_LOAD:
            result.append(struct.unpack_from(fmt, elf, start + align_at)[0])
    return wide, result


def check_libraries(apk):
    errors, seen = [], 0
    with zipfile.ZipFile(apk) as archive, open(apk, "rb") as raw:
        for info in archive.infolist():
            if not (info.filename.startswith("lib/") and info.filename.endswith(".so")):
                continue
            seen += 1
            wide, aligns = load_alignments(archive.read(info))
            if not wide:
                continue  # 16 KB pages only exist on 64-bit devices
            if not aligns or min(aligns) < PAGE:
                errors.append(f"{info.filename}: ELF segment alignment {aligns}")
            if info.compress_type == zipfile.ZIP_STORED:
                raw.seek(info.header_offset + 26)
                name_len, extra_len = struct.unpack("<HH", raw.read(4))
                offset = info.header_offset + 30 + name_len + extra_len
                if offset % PAGE:
                    errors.append(f"{info.filename}: stored at unaligned zip offset {offset}")
        names = archive.namelist()
    if "assets/models/pose_landmarker_lite.task" not in names:
        errors.append("pose model is missing from the APK")
    for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
        if f"lib/{abi}/libaether_jni.so" not in names:
            errors.append(f"missing Rust engine for {abi}")
    if not seen:
        errors.append("APK contains no native libraries")
    return errors


def check_permissions(apk, aapt2):
    dump = subprocess.run([aapt2, "dump", "permissions", apk],
                          check=True, capture_output=True, text=True).stdout
    declared = set(re.findall(r"uses-permission[^:]*: name='([^']+)'", dump))
    if "android.permission.CAMERA" not in declared:
        return ["could not confirm CAMERA permission; permission dump looks wrong"]
    return [f"forbidden permission: {p}" for p in sorted(declared & FORBIDDEN)]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    parser.add_argument("--aapt2", required=True)
    args = parser.parse_args()
    errors = check_libraries(args.apk) + check_permissions(args.apk, args.aapt2)
    if errors:
        sys.exit("APK verification failed:\n  " + "\n  ".join(errors))
    print("APK verification passed: no network permission, 64-bit libraries 16 KB aligned")


if __name__ == "__main__":
    main()
