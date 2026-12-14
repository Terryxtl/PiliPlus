"""Verify APK native library layout and little-endian ELF class / e_machine."""
from pathlib import Path
import sys
import zipfile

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
        header = apk.read(name)[:20]
        if folder != "lib" or abi not in expected or header[:4] != b"\x7fELF" or header[5] != 1:
            raise SystemExit(f"Unexpected binary: {name}")
        actual = (header[4], int.from_bytes(header[18:20], "little"))
        if actual != expected[abi]:
            raise SystemExit(f"Wrong ELF class or architecture: {name} {actual}")
        seen.setdefault(abi, set()).add(lib)
        print(name, actual)
if seen.keys() != expected.keys() or seen["arm64-v8a"] != seen["armeabi-v7a"]:
    raise SystemExit(f"ABI coverage differs: {seen}")
print("ARM ABI checks passed")
