# SPDX-License-Identifier: GPL-3.0-only
"""Where one file of a disc image lies inside the image, for a test of the installer's damaged-file check.

  py disc_byte.py <image> [--serial S] [--file WarGame/Localization/Coalesced.fra] [--list TEXT]

With --serial the image is on that Android device and is read through adb (dd); without it, it is a local file.
Only reads: a few sectors of folder tables and 16 bytes of the file. It prints the offset of one byte in the middle
of the file, what is there, and the commands that change it. --list prints the paths that contain TEXT instead.
The same reading as DiscImage.java (XDVDFS, 2048-byte sectors).
"""
import argparse
import os
import shlex
import struct
import subprocess
import sys

SECTOR = 2048
MAGIC = b"MICROSOFT*XBOX*MEDIA"
PARTITIONS = (0, 0xFD90000, 0x2080000, 0x18300000)
ADB = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "platform-tools", "adb.exe")


class Image:
    def __init__(self, path, serial):
        self.path, self.serial = path, serial

    def read(self, at, n):
        first = at // SECTOR
        count = (at + n + SECTOR - 1) // SECTOR - first
        if self.serial:
            command = "dd if=%s bs=%d skip=%d count=%d 2>/dev/null" % (shlex.quote(self.path), SECTOR, first, count)
            data = subprocess.run([ADB, "-s", self.serial, "exec-out", command], stdout=subprocess.PIPE, check=True).stdout
        else:
            with open(self.path, "rb") as f:
                f.seek(first * SECTOR)
                data = f.read(count * SECTOR)
        data = data[at - first * SECTOR:][:n]
        if len(data) != n:
            raise SystemExit("could not read %d bytes at %d: got %d" % (n, at, len(data)))
        return data


def files(image):
    for base in PARTITIONS:
        try:
            head = image.read(base + 32 * SECTOR, SECTOR)
        except SystemExit:
            continue
        if head[:20] == MAGIC and head[0x7EC:0x7EC + 20] == MAGIC:
            break
    else:
        raise SystemExit("not an Xbox disc image, or it could not be read")
    out = []
    todo = [(struct.unpack_from("<II", head, 20), "")]
    while todo:
        (sector, size), prefix = todo.pop()
        if not size:
            continue
        table = image.read(base + sector * SECTOR, size)
        nodes, seen = [0], set()
        while nodes:
            at = nodes.pop()
            if at in seen or at + 14 > size:
                continue
            seen.add(at)
            left, right, start, length, attributes, n = struct.unpack_from("<HHIIBB", table, at)
            if left == 0xFFFF and right == 0xFFFF:
                continue
            name = table[at + 14:at + 14 + n].decode("latin-1")
            nodes += [x * 4 for x in (left, right) if x]
            if attributes & 0x10:
                todo.append(((start, length), prefix + name + "/"))
            else:
                out.append((prefix + name, length, base + start * SECTOR))
    return out


def main():
    p = argparse.ArgumentParser()
    p.add_argument("image")
    p.add_argument("--serial")
    p.add_argument("--file", default="WarGame/Localization/Coalesced.fra")
    p.add_argument("--list")
    a = p.parse_args()
    image = Image(a.image, a.serial)
    found = files(image)
    if a.list is not None:
        for path, size, _ in sorted(found):
            if a.list.lower() in path.lower():
                print("%12d  %s" % (size, path))
        return
    hit = [f for f in found if f[0].lower() == a.file.lower()]
    if len(hit) != 1 or hit[0][1] < 64:
        raise SystemExit("%s: %d such files in the image; use --list to see the names" % (a.file, len(hit)))
    path, size, start = hit[0]
    inside = size // 2 & ~15
    offset = start + inside
    around = image.read(offset, 16)
    new = around[0] ^ 1
    print("file    %s, %d bytes, starts at %d" % (path, size, start))
    print("byte    offset %d (byte %d of the file): 0x%02X -> 0x%02X" % (offset, inside, around[0], new))
    print("there   %s" % around.hex(" "))
    name = "'<the copy>'"
    print("change  printf '\\%03o' | dd of=%s bs=1 seek=%d count=1 conv=notrunc" % (new, name, offset))
    print("check   dd if=%s bs=1 skip=%d count=16 2>/dev/null | xxd -p" % (name, offset))


if __name__ == "__main__":
    sys.exit(main())
