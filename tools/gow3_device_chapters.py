"""Every Gears of War 3 campaign chapter selectable on a device with the RELEASE launcher, on top of
what that install already has (owner-run, private).

The launcher edits the installed config bundles once, at install (host Gow3Config: shadows at half
resolution, multiplayer unlocks) and writes en_hashes.txt ("name disc_sha1 edited_sha1"). The
tools/gow3_config.py `apply-thor` would replace those bundles with edits of the disc's, losing the
launcher's settings, and its `restore-thor` would put the disc's files back. This tool instead:

  apply <keep-dir>    pulls the device's GearGame/CookedXbox360/Coalesced_*.bin, GearGame/Xbox360TOC*.txt
                      and en_hashes.txt into <keep-dir> (refused if <keep-dir> exists), checks that each
                      bundle's SHA-1 is the one its hash line names, sets IsAlwaysUnlocked=true in every
                      [ChapterN GearCampaignChapterData] of Xbox360-GearGame.ini in every bundle, updates the
                      tables of contents (size, MD5) and the hash lines (disc SHA-1 -> new SHA-1), and pushes
                      the changed files (each to a temporary name, then renamed; size and SHA-1 checked).
  restore <keep-dir>  pushes the kept files back byte for byte and checks them the same way.

Refuses while Gears 3 runs (never ends a game). The device is EN_ADB_SERIAL; the adb server must
already run. Saves, profile, checkpoints and settings are not touched. The kept files are game data:
private, never committed.
"""
import hashlib
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import adb_client as adb  # noqa: E402
import gow3_config as cfg  # noqa: E402

PKG = "org.emergencenative.frontend"
ROOT = f"/sdcard/Android/data/{PKG}/files/gow3"
GEAR = f"{ROOT}/game/GearGame"


def sh(serial, command):
    return adb.stream(serial, "shell:" + command).decode("utf-8", "replace").strip()


def pull(serial, path):
    return adb.stream(serial, f"exec:cat '{path}'", timeout=120)


def put(serial, local_bytes, path, scratch):
    tmp = scratch / Path(path).name
    tmp.write_bytes(local_bytes)
    # Through a shell, as gow3_config.py does: the sync service may not write into Android/data.
    adb.exec_in(serial, f"cat > '{path}.en-new'", tmp)
    sh(serial, f"mv -f '{path}.en-new' '{path}'")
    size = sh(serial, f"stat -c %s '{path}'")
    sha = sh(serial, f"sha1sum '{path}'").split()[0]
    if size != str(len(local_bytes)) or sha != hashlib.sha1(local_bytes).hexdigest():
        raise SystemExit(f"{path}: device has {size} bytes sha1 {sha}, expected {len(local_bytes)} "
                         f"{hashlib.sha1(local_bytes).hexdigest()}")
    tmp.unlink()


def device_files(serial):
    names = [n for n in sh(serial, f"ls '{GEAR}/CookedXbox360'").split()
             if n.lower().startswith("coalesced_") and n.lower().endswith(".bin")]
    tocs = [n for n in sh(serial, f"ls '{GEAR}'").split()
            if n.lower().startswith("xbox360toc") and n.lower().endswith(".txt")]
    return sorted(names), sorted(tocs)


def guard(serial):
    if sh(serial, f"pidof {PKG}:game"):
        raise SystemExit("Gears 3 (the game process) is running: nothing was changed")


def cmd_apply(serial, keep):
    if keep.exists():
        raise SystemExit(f"{keep} exists: choose a new folder (it must hold only this device's originals)")
    guard(serial)
    bundles, tocs = device_files(serial)
    if not bundles or not tocs:
        raise SystemExit("no config bundles found on the device")
    (keep / "CookedXbox360").mkdir(parents=True)
    original = {}
    for n in bundles:
        original["CookedXbox360/" + n] = pull(serial, f"{GEAR}/CookedXbox360/{n}")
    for n in tocs:
        original[n] = pull(serial, f"{GEAR}/{n}")
    hashes_text = pull(serial, f"{ROOT}/en_hashes.txt").decode("ascii")
    for rel, data in original.items():
        size = sh(serial, f"stat -c %s '{GEAR}/{rel}'")
        if size != str(len(data)):
            raise SystemExit(f"{rel}: pulled {len(data)} bytes, device has {size}")
        (keep / rel).write_bytes(data)
    (keep / "en_hashes.txt").write_text(hashes_text, encoding="ascii", newline="")
    print(f"kept {len(original) + 1} files in {keep}")

    lines = [l.split() for l in hashes_text.splitlines() if l.strip()]
    by_name = {l[0].lower(): l for l in lines}
    changed = {}
    for n in bundles:
        data = original["CookedXbox360/" + n]
        line = by_name.get(n.lower())
        if not line or line[2] != hashlib.sha1(data).hexdigest():
            raise SystemExit(f"{n}: its en_hashes.txt line does not name the bundle on the device; nothing pushed")
        files = cfg.parse(data)
        if cfg.write(files) != data:
            raise SystemExit(f"{n}: round trip differs; nothing pushed")
        hits = 0
        for ending, pattern, key, value in cfg.SECTION_PRESETS["unlock-chapters"]:
            for fname, sections in files:
                if not cfg.text_of(fname).lower().endswith(ending):
                    continue
                for sname, keys in sections:
                    if re.fullmatch(pattern, cfg.text_of(sname)):
                        for k in keys:
                            if cfg.text_of(k[0]).lower() == key.lower():
                                cfg.set_text(k[1], value)
                                hits += 1
        edited = cfg.write(files)
        changed["CookedXbox360/" + n] = edited
        line[2] = hashlib.sha1(edited).hexdigest()
        print(f"{n}: {hits} chapter(s) set, {len(data)} -> {len(edited)} bytes")
    for t in tocs:
        text = original[t].decode("latin-1")
        out = []
        for line in text.split("\n"):
            parts = line.rstrip("\r").split(" ")
            if len(parts) == 4:
                for n in bundles:
                    if parts[2].lower().endswith("\\" + n.lower()):
                        eol = "\r" if line.endswith("\r") else ""
                        data = changed["CookedXbox360/" + n]
                        line = f"{len(data)} {parts[1]} {parts[2]} {hashlib.md5(data).hexdigest()}{eol}"
            out.append(line)
        new = "\n".join(out).encode("latin-1")
        if new != original[t]:
            changed[t] = new
    new_hashes = "".join(" ".join(l) + "\n" for l in lines).encode("ascii")

    scratch = keep.parent / (keep.name + ".push")
    scratch.mkdir()
    guard(serial)
    for rel, data in changed.items():
        put(serial, data, f"{GEAR}/{rel}", scratch)
    put(serial, new_hashes, f"{ROOT}/en_hashes.txt", scratch)
    scratch.rmdir()
    print(f"pushed {len(changed) + 1} files; undo: gow3_device_chapters.py restore \"{keep}\"")


def cmd_restore(serial, keep):
    guard(serial)
    scratch = keep.parent / (keep.name + ".push")
    scratch.mkdir(exist_ok=True)
    for p in sorted((keep / "CookedXbox360").glob("*")):
        put(serial, p.read_bytes(), f"{GEAR}/CookedXbox360/{p.name}", scratch)
    for p in sorted(keep.glob("Xbox360TOC*.txt")):
        put(serial, p.read_bytes(), f"{GEAR}/{p.name}", scratch)
    put(serial, (keep / "en_hashes.txt").read_bytes(), f"{ROOT}/en_hashes.txt", scratch)
    scratch.rmdir()
    print("restored the kept files")


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ("apply", "restore"):
        raise SystemExit(__doc__)
    serial = adb.pick_device()
    keep = Path(sys.argv[2])
    (cmd_apply if sys.argv[1] == "apply" else cmd_restore)(serial, keep)


if __name__ == "__main__":
    main()
