#!/usr/bin/env python3
"""يستخرج ملفات من libpython.xz.so (الصيغة التي يكتبها fetch_runtime.py) ليرتبط بها البناء."""
import lzma
import struct
import sys
from pathlib import Path


def entries(data):
    i = 0
    while chr(data[i]) != "E":
        kind = chr(data[i])
        n = struct.unpack_from(">H", data, i + 1)[0]
        name = data[i + 3:i + 3 + n].decode()
        i += 3 + n
        if kind == "L":
            i += 2 + struct.unpack_from(">H", data, i)[0]
            continue
        size = struct.unpack_from(">i", data, i)[0]
        yield name, data[i + 4:i + 4 + size]
        i += 4 + size


if __name__ == "__main__":
    source, out, wanted = sys.argv[1], Path(sys.argv[2]), set(sys.argv[3:])
    for name, body in entries(lzma.open(source).read()):
        leaf = name.rsplit("/", 1)[-1]
        if leaf in wanted:
            (out / leaf).write_bytes(body)
            wanted.discard(leaf)
    if wanted:
        sys.exit("missing: " + ", ".join(sorted(wanted)))
