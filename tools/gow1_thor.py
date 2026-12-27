"""Gears of War on the Thor (a copy of tools/gowj_thor.py, Judgment), inside the Emergence Native launcher (development aid).

  gow1_thor.py status       device, battery, free space, what is in the game folder, running game
  gow1_thor.py push-data    copy the owner's extracted disc and title update from the bulk drive
  gow1_thor.py push-download <package>   copy the disc as a folder to /sdcard/Download/gow1-disc with the
                            title update package file at its top level (for a Set up test)
  gow1_thor.py shot | keys <name[:hold_ms]> ...   picture of the main screen; scripted presses
  gow1_thor.py takeover     note the newest game log as known; only with a time window from the owner
  gow1_thor.py start        start Gears of War through the launcher (am start ... --es play gow1)
  gow1_thor.py end          end the game session this tool started (the launcher stays)

The owner may pick the device up at any time (director's rule, 2026-12-25). So start, end, keys and the push commands
first look at the device and stop if a game runs, or a Gears of War log is there, that this tool did not start; after
that only a new takeover goes on. This tool writes no options file, starts nothing while one is there, and never
touches a user or save folder.

Uses the existing ADB server only (tools/adb_client.py): never starts or stops it. The Thor is
shared: have a window from the session that holds it, never install or stop the launcher while
a game runs, stop at 10% battery. Game data goes to the launcher's own folder,
/sdcard/Android/data/org.emergencenative.frontend/files/gow1/{game,update}; it is the owner's
game and is never put anywhere else. The copy method is tools/owner_gow3.py's (folders with
mkdir, files streamed through cat), because adb's sync service may not create folders there.
"""
import json
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import adb_client as adb  # noqa: E402
import env  # noqa: E402

PKG = "org.emergencenative.frontend"
ROOT = f"/sdcard/Android/data/{PKG}/files/gow1"


STATE = env.ROOT / "tmp" / "gow1-thor-state.json"


class Stop(Exception):
    """The device is not in the state this tool left it in, or gave no clear answer: nothing is done."""


def look(serial):
    """One marked answer, so an empty or broken reply is never taken for "nothing there"."""
    out = sh(serial, f"echo pid=$(pidof {PKG}:game); echo log=$(ls -t {ROOT}/logs/gow1_*.log 2>/dev/null | head -1); "
                     f"[ -d {ROOT} ] && echo dir=yes || echo dir=no; "
                     f"[ -e {ROOT}/en_args.txt ] && echo args=yes || echo args=no; echo end=1")
    got = dict(line.partition("=")[::2] for line in out.split("\n") if "=" in line)
    got = {k: v.strip() for k, v in got.items()}
    if got.get("end") != "1" or not {"pid", "log", "dir", "args"} <= got.keys():
        raise Stop(f"no clear answer from the device: {out!r}")
    return got


def check(serial, running):
    """The device as this tool left it, with our game running or not; anything else stops for good."""
    state = json.loads(STATE.read_text()) if STATE.is_file() else {}
    if state.get("serial") != serial:
        raise Stop("no takeover for this device yet")
    if state.get("foreign"):
        raise Stop(f"stopped earlier for {state['foreign']}; ask first, only takeover clears this")
    now = look(serial)
    foreign = ""
    if now["log"] != state["log"]:
        foreign = f"a game log this tool did not start ({now['log'] or 'none left'})"
    elif now["pid"] and now["pid"] != state["pid"]:
        foreign = f"a running game this tool did not start (pid {now['pid']})"
    if foreign:
        STATE.write_text(json.dumps({**state, "foreign": foreign}))
        raise Stop(f"{foreign}: someone may be playing. Nothing was done")
    if now["args"] == "yes":
        raise Stop("an en_args.txt is on the device; this tool wrote none. Find out whose it is")
    if running and not now["pid"]:
        raise Stop("our game is not running")
    if not running and now["pid"]:
        raise Stop("our game is still running; end it first")
    return state


def takeover(serial):
    now = look(serial)
    if now["pid"]:
        raise Stop("a game is running: the device is in use")
    if now["args"] == "yes":
        raise Stop("an en_args.txt is on the device; it is not ours to assume")
    STATE.write_text(json.dumps({"serial": serial, "log": now["log"], "pid": "", "foreign": ""}))
    print("known newest log:", now["log"] or "none")


def start(serial):
    state = check(serial, running=False)
    print(sh(serial, f"am start -n {PKG}/.MainActivity --es play gow1").strip())
    for _ in range(30):
        time.sleep(1)
        now = look(serial)
        if now["pid"] and now["log"] != state["log"]:
            STATE.write_text(json.dumps({**state, "log": now["log"], "pid": now["pid"]}))
            print("started", now["log"])
            return
    raise Stop("no new game and log within 30 s; look at the device")


def end(serial):
    state = check(serial, running=True)
    print(sh(serial, f"am start -n {PKG}/.MainActivity --es end 1").strip())
    for _ in range(15):
        time.sleep(1)
        if not look(serial)["pid"]:
            STATE.write_text(json.dumps({**state, "pid": ""}))
            print("ended")
            return
    raise Stop("the game did not end")


def quote(path):

    return "'" + path.replace("'", "'\\''") + "'"


def sh(serial, command, timeout=60):
    return adb.stream(serial, "shell:" + command, timeout=timeout).decode(errors="replace")


def battery(serial):
    for line in sh(serial, "dumpsys battery").splitlines():
        if line.strip().startswith("level:"):
            return int(line.split(":")[1])
    return -1


def remote_sizes(serial, folder):
    out = sh(serial, f"cd {quote(folder)} 2>/dev/null && find . -type f -exec stat -c '%s %n' {{}} +", timeout=120)
    sizes = {}
    for line in out.splitlines():
        size, _, name = line.partition(" ")
        if size.isdigit():
            sizes[name[2:] if name.startswith("./") else name] = int(size)
    return sizes


def push_tree(serial, pairs, remote_root):
    have = remote_sizes(serial, remote_root)
    todo = [(src, rel) for src, rel in pairs if have.get(rel) != src.stat().st_size]
    total = sum(src.stat().st_size for src, _ in todo)
    print(f"{remote_root}: {len(pairs) - len(todo)} file(s) already present, copying {len(todo)} "
          f"({total / 2**30:.2f} GiB)", flush=True)
    folders = sorted({str(Path(rel).parent.as_posix()) for _, rel in todo} - {"."})
    for i in range(0, len(folders), 40):
        sh(serial, "mkdir -p " + " ".join(quote(f"{remote_root}/{d}") for d in folders[i:i + 40]))
    done = 0
    start = last = time.time()
    for src, rel in todo:
        reply = adb.exec_in(serial, "cat > " + quote(f"{remote_root}/{rel}"), src).decode(errors="replace").strip()
        if reply:
            raise RuntimeError(f"Copy of {rel} failed: {reply}")
        done += src.stat().st_size
        if time.time() - last > 30:
            last = time.time()
            print(f"  {done / 2**30:.2f} / {total / 2**30:.2f} GiB  ({done / 2**20 / max(1e-6, last - start):.0f} MB/s), "
                  f"battery {battery(serial)}%", flush=True)
            if battery(serial) <= 10:
                raise RuntimeError("Battery at 10%: stopped so the Thor can charge. Run push-data again later.")
    return len(todo)


def push_data(serial):
    bulk = env.bulk_root(required=True)
    disc = bulk / "game-inputs/gow1/disc"
    tu = bulk / "game-inputs/gow1/tu-package"
    if not (disc / "default.xex").is_file() or not (tu / "default.xexp").is_file():
        raise RuntimeError("Game inputs are missing on the bulk drive; see docs/OWNER_CODEGEN_GOW1.md.")
    # $SystemUpdate is the console's dashboard update; the game never reads it.
    game = [(f, f.relative_to(disc).as_posix()) for f in sorted(disc.rglob("*"))
            if f.is_file() and not f.relative_to(disc).as_posix().startswith("$SystemUpdate/")]
    game.append((tu / "default.xexp", "default.xexp"))
    update = [(f, f.relative_to(tu).as_posix()) for f in sorted(tu.rglob("*"))
              if f.is_file() and f.name != "default.xexp"]
    sh(serial, f"mkdir -p {quote(ROOT + '/game')} {quote(ROOT + '/update')}")
    push_tree(serial, update, f"{ROOT}/update")
    push_tree(serial, game, f"{ROOT}/game")
    print("Game files are in place.")


def push_download(serial, package):
    """The player's situation for a Set up test: the extracted disc as a folder on shared
    storage with the title update package file (as it comes off a console) at its top level."""
    bulk = env.bulk_root(required=True)
    disc = bulk / "game-inputs/gow1/disc"
    package = Path(package)
    if not (disc / "default.xex").is_file() or not package.is_file():
        raise RuntimeError("Need the extracted disc on the bulk drive and the title update package file.")
    dest = "/sdcard/Download/gow1-disc"
    pairs = [(f, f.relative_to(disc).as_posix()) for f in sorted(disc.rglob("*"))
             if f.is_file() and not f.relative_to(disc).as_posix().startswith("$SystemUpdate/")]
    pairs.append((package, package.name))
    sh(serial, f"mkdir -p {quote(dest)}")
    push_tree(serial, pairs, dest)
    print("Disc folder is at", dest)


def status(serial):
    print("battery", battery(serial), "%")
    print(sh(serial, "df -h /sdcard | tail -1").strip())
    print(sh(serial, f"ls -ld {quote(ROOT)} {quote(ROOT)}/* 2>&1").strip())
    print("game files:", len(remote_sizes(serial, ROOT + "/game")), " update files:", len(remote_sizes(serial, ROOT + "/update")))
    print("processes:", sh(serial, f"pidof {PKG} {PKG}:game").strip() or "none")


def main():
    action = sys.argv[1] if len(sys.argv) > 1 else ""
    if action not in ("status", "push-data", "push-download", "takeover", "start", "end", "shot", "keys"):
        raise SystemExit(__doc__)
    serial = adb.pick_device()
    if action == "status":
        status(serial)
    elif action == "push-data":
        check(serial, running=False)
        if battery(serial) <= 10:
            raise SystemExit("Battery at or below 10%: let the Thor charge.")
        push_data(serial)
    elif action == "push-download":
        check(serial, running=False)
        push_download(serial, sys.argv[2])
    elif action == "takeover":
        takeover(serial)
    elif action == "start":
        start(serial)
    elif action == "end":
        end(serial)
    elif action == "shot":
        # A picture of the main screen, saved under captures/ on the bulk drive (private).
        png = adb.stream(serial, "exec:screencap -p", timeout=30)
        out = env.captures_dir() / ("gow1-thor-" + time.strftime("%Y%m%d-%H%M%S") + ".png")
        out.write_bytes(png)
        print("shot", out, len(png), "bytes")
    elif action == "keys":
        # keys <name[:hold_ms]> ...  with --hid.mnk_mode=true in en_args.txt: Enter = Start,
        # Space = A, Backspace = B, W/A/S/D = left stick. wait:<s> pauses.
        codes = {"start": "KEYCODE_ENTER", "a": "KEYCODE_SPACE", "b": "KEYCODE_DEL", "up": "KEYCODE_W",
                 "down": "KEYCODE_S", "left": "KEYCODE_A", "right": "KEYCODE_D"}
        for step in sys.argv[2:]:
            name, _, arg = step.partition(":")
            if name == "wait":
                time.sleep(float(arg))
            else:
                check(serial, running=True)   # before every press: the owner may have taken over
                sh(serial, f"input keycombination -t {arg or 150} {codes[name]} {codes[name]}")
                time.sleep(0.4)


if __name__ == "__main__":
    try:
        main()
    except Stop as stop:
        sys.exit(f"STOP: {stop}")
