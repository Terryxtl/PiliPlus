"""Verify ABI coverage and ELF PT_LOAD alignment. Run zipalign separately."""
from pathlib import Path
import struct
import sys
import zipfile


def load_alignments(image, name):
    """Read the ELF32/ELF64 program headers, independent of the ZIP offsets."""
    wide = image[4] == 2
    offset = struct.unpack_from("<Q" if wide else "<I", image, 32 if wide else 28)[0]
    size, count = struct.unpack_from("<HH", image, 54 if wide else 42)
    if size < (56 if wide else 32) or offset + size * count > len(image):
        raise SystemExit(f"Invalid ELF program header table: {name}")
    alignments = []
    for i in range(count):
        pos = offset + i * size
        if struct.unpack_from("<I", image, pos)[0] != 1:  # PT_LOAD
            continue
        if wide:
            file_offset, address = struct.unpack_from("<QQ", image, pos + 8)
            alignment = struct.unpack_from("<Q", image, pos + 48)[0]
        else:
            file_offset, address = struct.unpack_from("<II", image, pos + 4)
            alignment = struct.unpack_from("<I", image, pos + 28)[0]
        if (alignment < 16384 or alignment & (alignment - 1)
                or (address - file_offset) % alignment != 0):
            raise SystemExit(f"Invalid 16 KiB PT_LOAD alignment: {name} segment {i}")
        alignments.append(hex(alignment))
    if not alignments:
        raise SystemExit(f"No PT_LOAD segments: {name}")
    return alignments


expected = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40)}
seen = {}
with zipfile.ZipFile(Path(sys.argv[1])) as apk:
    if apk.testzip() is not None:
        raise SystemExit("CRC failure")
    for name in apk.namelist():
        if "flutter" in name.lower() or name.endswith(".dart"):
            raise SystemExit(f"Unexpected Flutter asset: {name}")
        if not name.endswith(".so"):
            continue
        folder, abi, lib = name.split("/")
        header = apk.read(name)
        if folder != "lib" or abi not in expected or header[:4] != b"\x7fELF" or header[5] != 1:
            raise SystemExit(f"Unexpected binary: {name}")
        actual = (header[4], int.from_bytes(header[18:20], "little"))
        if actual != expected[abi]:
            raise SystemExit(f"Wrong ELF class or architecture: {name} {actual}")
        seen.setdefault(abi, set()).add(lib)
        print(name, actual, "PT_LOAD", load_alignments(header, name))
if seen.keys() != expected.keys() or seen["arm64-v8a"] != seen["armeabi-v7a"]:
    raise SystemExit(f"ABI coverage differs: {seen}")
print("ARM ABI checks passed")
