#!/usr/bin/env python3
"""Makes ONNX Runtime's Java JNI library (onnxruntime-android) load against sherpa-onnx's libonnxruntime.so.

The APK has one libonnxruntime.so, sherpa-onnx's. Its symbols carry sherpa's ORT version (OrtGetApiBase@@VERS_1.28.2),
while libonnxruntime4j_jni.so from onnxruntime-android asks for its own (OrtGetApiBase@VERS_1.28.0), so Android's
linker refuses it ("cannot locate symbol OrtGetApiBase"). This rewrites only the version name the JNI library needs
(.dynstr) and its hash (Vernaux.vna_hash) to sherpa's. That is safe only within one major.minor: the JNI asks for the
C API of that minor (ORT_API_VERSION), which every patch release of it serves. Anything else stops the build.

Usage: ort_vers_patch.py <libonnxruntime4j_jni.so in> <sherpa's libonnxruntime.so> <out>
ELF64 little-endian only (arm64-v8a, x86_64). Standard library only.
"""
import re
import struct
import sys

LIB = b"libonnxruntime.so"
SYMBOL = b"OrtGetApiBase"


def die(msg):
    print(f"ort_vers_patch: {msg}", file=sys.stderr)
    sys.exit(1)


def elf_hash(name: bytes) -> int:
    h = 0
    for c in name:
        h = ((h << 4) + c) & 0xFFFFFFFF
        g = h & 0xF0000000
        if g:
            h ^= g >> 24
        h &= ~g & 0xFFFFFFFF
    return h


class Elf:
    def __init__(self, data: bytes, path: str):
        if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
            die(f"{path}: not an ELF64 little-endian file")
        self.data = data
        shoff, = struct.unpack_from("<Q", data, 0x28)
        shentsize, shnum, shstrndx = struct.unpack_from("<HHH", data, 0x3A)
        self.sections = []
        for i in range(shnum):
            name, typ, _flags, _addr, off, size, link, _info, _align, entsize = struct.unpack_from(
                "<IIQQQQIIQQ", data, shoff + i * shentsize)
            self.sections.append(dict(name=name, type=typ, off=off, size=size, link=link, entsize=entsize))
        names = self.sections[shstrndx]
        for s in self.sections:
            s["sname"] = self.cstr(names["off"] + s["name"])

    def cstr(self, off: int) -> bytes:
        return self.data[off:self.data.index(b"\0", off)]

    def section(self, typ: int, path: str):
        found = [s for s in self.sections if s["type"] == typ]
        if len(found) != 1:
            die(f"{path}: expected one section of type {typ:#x}, found {len(found)}")
        return found[0]


SHT_DYNSYM, SHT_VERDEF, SHT_VERNEED, SHT_VERSYM = 0xB, 0x6FFFFFFD, 0x6FFFFFFE, 0x6FFFFFFF


def sherpa_version(path: str) -> bytes:
    """The version name sherpa's library defines OrtGetApiBase with (VERS_1.28.2)."""
    e = Elf(open(path, "rb").read(), path)
    dynsym, versym, verdef = (e.section(t, path) for t in (SHT_DYNSYM, SHT_VERSYM, SHT_VERDEF))
    strtab = e.sections[dynsym["link"]]["off"]
    index = None
    for i in range(dynsym["size"] // 24):
        st_name, = struct.unpack_from("<I", e.data, dynsym["off"] + i * 24)
        if e.cstr(strtab + st_name) == SYMBOL:
            index, = struct.unpack_from("<H", e.data, versym["off"] + i * 2)
            index &= 0x7FFF
            break
    if index is None:
        die(f"{path}: does not define {SYMBOL.decode()}")
    vstr = e.sections[verdef["link"]]["off"]
    off = verdef["off"]
    while True:
        _ver, _flags, ndx, _cnt, _hash, aux, nxt = struct.unpack_from("<HHHHIII", e.data, off)
        if ndx == index:
            vda_name, = struct.unpack_from("<I", e.data, off + aux)
            return e.cstr(vstr + vda_name)
        if not nxt:
            die(f"{path}: no version definition {index}")
        off += nxt


def patch(jni_path: str, sherpa_path: str, out_path: str):
    want = sherpa_version(sherpa_path)
    data = bytearray(open(jni_path, "rb").read())
    e = Elf(bytes(data), jni_path)
    verneed = e.section(SHT_VERNEED, jni_path)
    dynstr = e.sections[verneed["link"]]["off"]
    off = verneed["off"]
    hits = []
    while True:
        _ver, cnt, file_, aux, nxt = struct.unpack_from("<HHIII", data, off)
        if e.cstr(dynstr + file_) == LIB:
            a = off + aux
            for _ in range(cnt):
                vna_hash, _flags, _other, vna_name, vna_next = struct.unpack_from("<IHHII", data, a)
                hits.append((a, vna_name, e.cstr(dynstr + vna_name)))
                if not vna_next:
                    break
                a += vna_next
        if not nxt:
            break
        off += nxt
    if len(hits) != 1:
        die(f"{jni_path}: expected one version needed from {LIB.decode()}, found {[h[2] for h in hits]}")
    aux_off, name_off, have = hits[0]

    def minor(v: bytes):
        m = re.fullmatch(rb"VERS_(\d+)\.(\d+)\.(\d+)", v)
        return m and m.group(1, 2)

    if not minor(have) or minor(have) != minor(want) or len(have) != len(want):
        die(f"ORT Java API {have.decode()} не совпадает с ORT в sherpa {want.decode()}, "
            f"нужен onnxruntime-android той же версии")
    if have == want:
        print(f"ort_vers_patch: {have.decode()} already matches")
    else:
        # The name may be shared by other references (a tail of another string): rewrite only if it is used here alone.
        strings = e.sections[verneed["link"]]
        if bytes(data[strings["off"]:strings["off"] + strings["size"]]).count(have + b"\0") != 1:
            die(f"{jni_path}: {have.decode()} occurs more than once")
        data[dynstr + name_off:dynstr + name_off + len(want)] = want
        struct.pack_into("<I", data, aux_off, elf_hash(want))
        print(f"ort_vers_patch: {have.decode()} -> {want.decode()}")
    with open(out_path, "wb") as f:
        f.write(data)


if __name__ == "__main__":
    if len(sys.argv) != 4:
        die("usage: ort_vers_patch.py <libonnxruntime4j_jni.so in> <sherpa's libonnxruntime.so> <out>")
    patch(*sys.argv[1:])
