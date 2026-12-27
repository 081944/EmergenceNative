"""Gears of War at 30, 40 and 60 fps on a handheld: one small step per call (docs/GOW1_NOTES.md, "Device test plan").

  rates_device.py look              device, battery, heat, pad, screen rate, what runs (changes nothing)
  rates_device.py save              the checkpoint slot: must hold exactly one file; its name, size and hash (changes nothing)
  rates_device.py chapter <NN>      put the disc's chapterNN.sav over that one file; no game may run
  rates_device.py shot <name>       picture of the screen, half size
  rates_device.py pad <press> ...   A B X Y ST UP DN LT RT L1 R1 L3 RT:<s> RUN:<s> LS:<x>:<y>:<s> RS:<x>:<y>:<s> w<s>  (x, y in percent)
  rates_device.py film <name> <s> [<press> ...]   record picture and sound for <s> seconds, with these presses inside
  rates_device.py film1080 ...      the same at 1920 wide and 40 Mbit, for footage; compare the frame rate with film's
  rates_device.py log <name>        copy the game log here; prints the cap, the corrections and any fault
  rates_device.py frames <name> <from> <to>       frame rate between two HH:MM:SS of the device, from the copied log
  rates_device.py turns <name> [<from> <to>]      seconds for one full circle in a film

Start and end go through tools/gow1_thor.py (takeover, start, end), whose guards every changing step here uses too: it
stops for good when a game or log is there that these tools did not start. EN_ADB_SERIAL must name the device: nothing is
guessed. Only with a window from the session that holds the device; copying the saves first and putting them back is that
session's job. No options file, no redirect. Results go to the folder in EN_RATES_OUT, else private/work/gow1-rates-device.
"""
import hashlib
import os
import re
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import adb_client as adb  # noqa: E402
import env  # noqa: E402
import gow1_thor as dev  # noqa: E402

OUT = Path(os.environ.get("EN_RATES_OUT") or env.ROOT / "private/work/gow1-rates-device")
SLOT = f"{dev.ROOT}/user/B13EBABEBABEBABE/4D5307D5/00000001/default_checkpoint.sav"
CHAPTERS = f"{dev.ROOT}/game/WarGame/Checkpoints"
KEYS = {"A": 304, "B": 305, "X": 307, "Y": 308, "L1": 310, "R1": 311, "ST": 315, "L3": 317}
HATS = {"LT": (16, -1), "RT": (16, 1), "UP": (17, -1), "DN": (17, 1)}
FFMPEG = env.ROOT / "toolchain/ffmpeg/ffmpeg-9.1-essentials_build/bin/ffmpeg.exe"


def pad_node(devices):
    """The pad's event node from /proc/bus/input/devices: the one device named a controller or gamepad."""
    found = []
    for name, handlers in re.findall(r'^N: Name="([^"\n]*)"\n(?:[^NH\n].*\n)*H: Handlers=(.*)$', devices.replace("\r", ""), re.M):
        node = re.search(r"\bevent\d+", handlers)
        if node and re.search(r"controller|gamepad", name, re.I):
            found.append(node[0])
    if len(found) != 1:
        raise dev.Stop(f"expected one gamepad, found {found}")
    return "/dev/input/" + found[0]


def presses(steps, node):
    """One shell line for all presses. Every stick, trigger and button goes back to rest within it."""
    out = [f"e(){{ sendevent {node} $1 $2 $3; }}", "s(){ e 0 0 0; }"]
    for step in steps:
        name, *arg = step.split(":")
        if re.fullmatch(r"w\d+(\.\d+)?", step):
            out.append(f"sleep {step[1:]}")
        elif name == "RT" and arg:   # the trigger, held
            out.append(f"e 3 9 32767; s; sleep {float(arg[0])}; e 3 9 0; s; sleep 0.2")
        elif name == "RUN" and arg:   # roadie run: stick forward with A held
            out.append(f"e 3 1 -32700; e 1 304 1; s; sleep {float(arg[0])}; e 1 304 0; e 3 1 0; s; sleep 0.2")
        elif name in HATS:
            axis, value = HATS[name]
            out.append(f"e 3 {axis} {value}; s; sleep 0.15; e 3 {axis} 0; s; sleep 0.4")
        elif name in KEYS:
            out.append(f"e 1 {KEYS[name]} 1; s; sleep {float(arg[0]) if arg else 0.15}; e 1 {KEYS[name]} 0; s; sleep 0.2")
        elif name in ("LS", "RS") and len(arg) == 3:
            ax, ay = (0, 1) if name == "LS" else (2, 5)
            x, y = (max(-100, min(100, int(v))) * 327 for v in arg[:2])
            out.append(f"e 3 {ax} {x}; e 3 {ay} {y}; s; sleep {float(arg[2])}; e 3 {ax} 0; e 3 {ay} 0; s; sleep 0.2")
        else:
            raise SystemExit(f"unknown press: {step}")
    return "; ".join(out)


def slot(serial):
    """(path, size, sha256) of the one file in the slot; anything else is a stop."""
    out = dev.sh(serial, f"for f in {SLOT}/*; do [ -f \"$f\" ] && sha256sum \"$f\" && stat -c 'size %s' \"$f\"; done; echo end")
    files = re.findall(r"^([0-9a-f]{64})\s+(.+?)\s*\nsize (\d+)", out.replace("\r", ""), re.M)
    if "end" not in out or len(files) != 1:
        raise dev.Stop(f"the checkpoint slot holds {len(files)} files, expected one: {out.strip()!r}")
    return files[0][1], int(files[0][2]), files[0][0]


def chapter(serial, number):
    if not 37 <= number <= 69:
        raise SystemExit("chapters are 37 to 69")
    path, _, before = slot(serial)
    source = f"{CHAPTERS}/chapter{number}.sav"
    want = re.match(r"[0-9a-f]{64}", dev.sh(serial, f"sha256sum {source}"))
    if not want:
        raise dev.Stop(f"no {source} on the device")
    dev.check(serial, running=False)   # last look, directly before the write
    # The app owns the file and shell may only read it; the folder lets shell replace it (the new file is shell's own).
    dev.sh(serial, f"cp --remove-destination {source} {dev.quote(path)}")
    _, size, after = slot(serial)
    if after != want[0]:
        raise dev.Stop("the slot does not hold the chapter's checkpoint after the copy")
    print(f"chapter {number} in place: {size} bytes, {after[:16]} (before: {before[:16]})")


FILM = {"film": ("1280", "16M"), "film1080": ("1920", "40M")}   # longest side, video bit rate


def recorder(serial, out, seconds, size, bits):
    exe = env.ROOT / "toolchain/scrcpy/scrcpy-win64-v5.0.1/scrcpy.exe"
    return [exe, "-s", serial, "--no-playback", "--no-control", f"--time-limit={seconds}", f"--max-size={size}",
            f"--video-bit-rate={bits}", "--max-fps=120", "--audio-source=playback", "--audio-bit-rate=192K", f"--record={out}"]


def film(serial, name, seconds, steps, node, kind="film"):
    """Recorded by scrcpy over the running ADB server. The presses start 3 s in."""
    out = OUT / f"{name}.mkv"
    if out.exists():
        raise SystemExit(f"{out} exists")
    e = dict(os.environ, ADB=str(Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk/platform-tools/adb.exe"))
    with open(OUT / f"{name}.mkv.txt", "w") as log:
        p = subprocess.Popen(recorder(serial, out, seconds, *FILM[kind]), stdout=log, stderr=log, env=e,
                             creationflags=subprocess.CREATE_NO_WINDOW)
        time.sleep(3)
        if p.poll() is not None:
            raise SystemExit(f"the recorder stopped at once, see {log.name}")
        if steps:
            dev.check(serial, running=True)
            dev.sh(serial, presses(steps, node), timeout=seconds + 30)
        p.wait(timeout=seconds + 30)
    print("film", out, out.stat().st_size if out.exists() else "MISSING")


FRAMES = re.compile(r"^\S+ (\d\d:\d\d:\d\d)\S* .*EN frames 5 s: presented (\d+), median ([\d.]+) ms, p95 ([\d.]+) ms, max ([\d.]+) ms, "
                    r"over 50 ms (\d+), over 100 ms (\d+), cinematic (\d+), gpu busy (\d+)%, clock (\d+) MHz, place \"([^\"]*)\"")


def frames(text, start, end):
    rows = [m.groups() for m in map(FRAMES.match, text.splitlines()) if m and start <= m[1] <= end]
    if not rows:
        return None
    n = len(rows)
    total = sum(int(r[1]) for r in rows)
    return {"rows": n, "fps": total / (5.0 * n), "worst 5 s": min(int(r[1]) for r in rows) / 5.0,
            "median ms": sorted(float(r[2]) for r in rows)[n // 2], "highest p95 ms": max(float(r[3]) for r in rows),
            "max ms": max(float(r[4]) for r in rows), "over 50 ms": sum(int(r[5]) for r in rows),
            "over 100 ms": sum(int(r[6]) for r in rows), "gpu busy %": round(sum(int(r[8]) for r in rows) / n),
            "places": sorted({r[10] for r in rows})}


def circle(pictures, rate):
    """Seconds after which the view looks the same again (about 0.94 s at full stick, so one picture a second misleads). pictures: equal-sized byte strings, one each 1/rate s."""
    n = len(pictures)
    score = {}
    for lag in range(int(rate * 0.6), min(int(rate * 8), int(n * 0.6))):
        pairs = range(0, n - lag, max(1, (n - lag) // 40))
        score[lag] = sum(sum(abs(a - b) for a, b in zip(pictures[i], pictures[i + lag])) for i in pairs) / (len(pairs) * len(pictures[0]))
    if not score:
        return None
    low = min(score.values())
    mean = sum(score.values()) / len(score)
    # The first deep dip: later ones are two or three circles.
    for lag in sorted(score):
        near = [score.get(lag + d, 1e9) for d in range(-int(rate / 3), int(rate / 3) + 1)]
        if score[lag] == min(near) and score[lag] <= low + 0.4 * (mean - low):
            return lag / rate, score[lag], mean
    return None


def turns(name, start, end):
    w, h, rate = 48, 27, 60
    cmd = [FFMPEG, "-v", "error", "-i", OUT / f"{name}.mkv", "-an", "-vf", f"trim={start}:{end},setpts=PTS-STARTPTS,fps={rate},"
           f"crop=iw:ih*0.5:0:ih*0.1,scale={w}:{h},format=gray", "-f", "rawvideo", "-"]
    raw = subprocess.run(cmd, capture_output=True, check=True).stdout
    size = w * h
    found = circle([raw[i:i + size] for i in range(0, len(raw) - size + 1, size)], rate)
    print("no full circle found" if not found else f"one circle {found[0]:.2f} s (difference {found[1]:.1f} against {found[2]:.1f} on average)")


def main():
    action, args = (sys.argv[1] if len(sys.argv) > 1 else ""), sys.argv[2:]
    OUT.mkdir(parents=True, exist_ok=True)
    if action == "turns":
        return turns(args[0], float(args[1]) if len(args) > 2 else 3, float(args[2]) if len(args) > 2 else 16)
    if action == "frames":
        found = frames((OUT / f"{args[0]}.log").read_text(encoding="utf-8", errors="replace"), args[1], args[2])
        if not found:
            sys.exit("no frame lines in that time")
        return print("\n".join(f"{k}: {v:.1f}" if isinstance(v, float) else f"{k}: {v}" for k, v in found.items()))
    if action not in ("look", "save", "chapter", "shot", "pad", *FILM, "log"):
        raise SystemExit(__doc__)
    if not os.environ.get("EN_ADB_SERIAL"):
        raise SystemExit("set EN_ADB_SERIAL to the device handed over")
    serial = adb.pick_device()
    if action == "look":
        print(dev.look(serial))
        print(dev.sh(serial, "getprop ro.product.model; date +%T; dumpsys battery | grep -E 'level|temperature|powered: true'; "
                             "dumpsys thermalservice | grep -m1 'Thermal Status'; dumpsys power | grep -m1 mWakefulness; "
                             "dumpsys display | grep -m1 -o 'mActiveRenderFrameRate=[0-9.]*'; getprop log.tag.ENGow1Rates"))
        print("pad", pad_node(dev.sh(serial, "cat /proc/bus/input/devices")))
    elif action == "save":
        print(*slot(serial))
    elif action == "chapter":
        chapter(serial, int(args[0]))
    elif action == "shot":
        png, jpg = OUT / f"{args[0]}.png", OUT / f"{args[0]}.jpg"
        png.write_bytes(adb.stream(serial, "exec:screencap -p", timeout=30))
        subprocess.run([FFMPEG, "-v", "error", "-y", "-i", png, "-vf", "scale=960:-2", "-q:v", "4", jpg], check=True)
        png.unlink()
        print("shot", jpg)
    elif action == "pad":
        node = pad_node(dev.sh(serial, "cat /proc/bus/input/devices"))
        line = presses(args, node)
        dev.check(serial, running=True)   # directly before the presses: the owner may have taken over
        dev.sh(serial, line, timeout=120)
        print("pressed", *args)
    elif action in FILM:
        steps = args[2:]
        node = pad_node(dev.sh(serial, "cat /proc/bus/input/devices")) if steps else ""
        film(serial, args[0], int(args[1]), steps, node, action)
    elif action == "log":
        state = dev.look(serial)
        data = adb.stream(serial, f"exec:cat {state['log']}", timeout=60)
        (OUT / f"{args[0]}.log").write_bytes(data)
        text = data.decode(errors="replace")
        stdio = dev.sh(serial, f"grep -a 'gow1 rate fixes' {dev.ROOT}/logs/stdio.txt")
        (OUT / f"{args[0]}.stdio.txt").write_text(stdio)
        print(state["log"], len(data), "bytes;", dev.sh(serial, "date +%T").strip())
        for line in text.splitlines():
            if re.search(r"EN frame cap|device lost|Failed to submit|FATAL|fatal error", line):
                print(line[:200])
        print("corrections:", stdio.strip() or "none")
        last = [x for x in text.splitlines() if "EN frames 5 s" in x][-1:]
        print(*last)


if __name__ == "__main__":
    try:
        main()
    except dev.Stop as stop:
        sys.exit(f"STOP: {stop}")
