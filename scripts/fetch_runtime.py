#!/usr/bin/env python3
"""يجهّز بايثون وQuickJS المبنيين لأندرويد من مكتبة youtubedl-android (GPL-3.0) بلا ما لا يستعمله دلو.

يضع في app/src/main/jniLibs/<abi>/ الملفات libpython.so وlibqjs.so وlibpython.xz.so.
الاستعمال: python3 scripts/fetch_runtime.py [مسار ملف aar منزّل مسبقًا]
"""
import hashlib
import io
import lzma
import pathlib
import re
import stat
import struct
import sys
import urllib.request
import zipfile

URL = "https://repo1.maven.org/maven2/io/github/junkfood02/youtubedl-android/library/0.18.1/library-0.18.1.aar"
SHA256 = "579b5fb480892b1abc2b218c2089699d52759cc8d7ba256bf876453f0365faef"
ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")
ROOT = pathlib.Path(__file__).resolve().parent.parent

# لا يستعملها yt-dlp ولا gallery-dl: طرفيات، قواعد gdbm، اختبارات بايثون، أدوات تطوير، ومنحنيات التشفير الإهليلجية.
DROP = re.compile(
    r"^usr/(include|share)/"
    r"|^usr/lib/(pkgconfig|quickjs)/|\.a$|\.orig$"
    r"|^usr/lib/lib(n?curses|termcap|tic|tinfo|form|panel|menu|readline|history|gdbm)"
    r"|^usr/lib/python3\.12/(lib2to3|pydoc_data|tkinter|idlelib|ensurepip|distutils|venv|turtledemo|test|curses|dbm)/"
    r"|^usr/lib/python3\.12/turtle\.py$"
    r"|^usr/lib/python3\.12/lib-dynload/(_test|_xxtestfuzz|xxlimited|xxsubtype|_ctypes_test|_curses|readline|_gdbm|_dbm)"
    r"|/Cryptodome/SelfTest/"
    r"|/Cryptodome/PublicKey/(ECC|_nist_ecc|_curve|_edwards|_montgomery|_point)\.pyi?$"
    r"|/Cryptodome/PublicKey/(_ec_ws|_ed25519|_ed448|_curve25519|_curve448)\."
    r"|\.pyi$"
)


def aar() -> bytes:
    if len(sys.argv) > 1:
        data = pathlib.Path(sys.argv[1]).read_bytes()
    else:
        with urllib.request.urlopen(URL, timeout=300) as r:
            data = r.read()
    if hashlib.sha256(data).hexdigest() != SHA256:
        sys.exit("بصمة ملف المكتبة لا تطابق المتوقعة")
    return data


def pack(source: bytes) -> bytes:
    """صيغة بسيطة يقرؤها Engine.kt: نوع، اسم، ثم محتوى الملف أو هدف الرابط. ثم تُضغط كلها xz."""
    out = io.BytesIO()

    def text(value: str):
        raw = value.encode()
        out.write(struct.pack(">H", len(raw)) + raw)

    with zipfile.ZipFile(io.BytesIO(source)) as z:
        files, links = [], {}
        for info in z.infolist():
            if info.is_dir() or DROP.search(info.filename):
                continue
            if stat.S_ISLNK(info.external_attr >> 16):
                links[info.filename] = z.read(info).decode()
            else:
                files.append(info.filename)
        for name in files:
            data = z.read(name)
            out.write(b"F")
            text(name)
            out.write(struct.pack(">I", len(data)) + data)

        def resolves(name: str, seen=()) -> bool:
            if name in files:
                return True
            if name not in links or name in seen:
                return False
            parent = pathlib.PurePosixPath(name).parent
            return resolves(str(parent / links[name]), (*seen, name))

        for name, target in links.items():
            if resolves(name):
                out.write(b"L")
                text(name)
                text(target)
    out.write(b"E")
    # قاموس 8 م.ب: ذاكرة الفك على الهاتف تساويه تقريبًا.
    return lzma.compress(out.getvalue(), check=lzma.CHECK_CRC32, filters=[{"id": lzma.FILTER_LZMA2, "preset": 9 | lzma.PRESET_EXTREME, "dict_size": 1 << 23}])


def main():
    with zipfile.ZipFile(io.BytesIO(aar())) as z:
        for abi in ABIS:
            out = ROOT / "app/src/main/jniLibs" / abi
            out.mkdir(parents=True, exist_ok=True)
            for name in ("libpython.so", "libqjs.so"):
                (out / name).write_bytes(z.read(f"jni/{abi}/{name}"))
            packed = pack(z.read(f"jni/{abi}/libpython.zip.so"))
            (out / "libpython.xz.so").write_bytes(packed)
            print(abi, f"{len(packed) / 1e6:.2f} MB")


if __name__ == "__main__":
    main()
