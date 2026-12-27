"""Run and drive the Windows reference build of the Gears of War engine on this PC (diagnosis only).

A copy of tools/gowj-diag/pc.py (Judgment) with Gears of War's folders (2026-11-29). The "run" command and the
"waitfor:tutorial" step still carry Gears 3's menu timings and are NOT adapted to Gears of War yet.
One game at a time on this PC: ask the Gears 3 session before launching.
A plain campaign start hangs the graphics card as the 3D scene begins (open since 2026-11-29), so "launch" refuses to
start without the workaround: use pc_sweep.py, or pass pc_sweep.SETTINGS with the environment from
pc_sweep.gpuav_env(). See "The device loss at campaign load" in docs/GOW1_NOTES.md.

  pc.py prepare               build a game folder view under private/work (junctions to the bulk drive)
  pc.py launch [settings...]  start build/gow1-host/gow1.exe muted, keyboard-as-gamepad on
  pc.py do <steps>            steps: wait:<s> shot stats burst:<n>[:<press>], and presses "name[+name...][:hold_ms]" with the
                              names start a b x y up down left right (left stick) look_up look_down
                              look_left look_right (right stick) lt rt lb rb, e.g. up+look_left:1200
                              expect:<place>[@<s>] stops the script if the log names another place (tools/pc_place.py;
                              upper and lower case count the same here). Use it before anything is recorded:
                              expect:\\ASP_Prison_P for the campaign (first part the map, second the section last opened;
                              \\A is "at the start": tools\\py.cmd drops a ^, seen 2026-12-25),
                              expect:MP_RavenDown without \\A for versus (a campaign map can still stand in front).
                              The name appears when the map's file is opened, so a loading screen passes too, and it
                              stays after quitting to the menu; the menu itself has no steady name. Take a shot as well.
  pc.py stop

Background mode (the default since 2026-11-28, agreed with the owner): the game window is put on
one monitor (EN_PC_MONITOR, Windows display number, default 3) without being activated, key
presses come from the game host's own scripted input (environment variable EN_GOW1_KEYS, for
example "start@50,a@58,a@62,a@66": seconds after the title launch; see title_main.cpp) with
--hid.mnk_unfocused=true, because the SDK ignores keyboard messages of an unfocused window, and
pictures are taken from the window itself (PrintWindow). Nothing is typed anywhere and no other
window is captured, so it works while the owner uses the other monitors. Sound is muted. The window may take the focus for a moment when it first appears;
the previous window gets it back.

EN_PC_FOREGROUND=1 selects the old behaviour: bring the window to the front, send real key
presses and copy that part of the screen; only for an idle PC, and it stops instead of typing or
capturing when another window is in front.

The game folder view exists because the loader needs default.xexp next to default.xex and the
owner's inputs on the bulk drive must not be changed: the big folders are directory junctions,
the few loose files are copied. Everything stays under private/work (removed by clean.py
--generated; junctions are unlinked, never followed). Screenshots go to captures/ (private).
"""
import ctypes
import ctypes.wintypes as wt
import shutil
import struct
import subprocess
import sys
import time
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import env  # noqa: E402
import pc_place  # noqa: E402

R = env.ROOT
WORK = R / "private/work/gow1-pc"
EXE = R / "build/gow1-host/gow1.exe"
PIDFILE = WORK / "pid.txt"
KEYFILE = WORK / "keys.txt"
user32 = ctypes.windll.user32
gdi32 = ctypes.windll.gdi32
VK = {"start": 0x0D, "a": 0x20, "b": 0x08, "up": 0x57, "down": 0x53, "left": 0x41, "right": 0x44, "x": 0x4C, "y": 0x50}


def prepare():
    bulk = env.bulk_root(required=True)
    disc = bulk / "game-inputs/gow1/disc"
    tu = bulk / "game-inputs/gow1/tu-package"
    game = WORK / "game"
    update = WORK / "update"
    game.mkdir(parents=True, exist_ok=True)
    for entry in disc.iterdir():
        dest = game / entry.name
        if dest.exists():
            continue
        if entry.is_dir():
            subprocess.run(["cmd", "/c", "mklink", "/J", str(dest), str(entry)], check=True, stdout=subprocess.DEVNULL)
        else:
            shutil.copy2(entry, dest)
    shutil.copy2(tu / "default.xexp", game / "default.xexp")
    if not update.exists():
        shutil.copytree(tu, update, ignore=shutil.ignore_patterns("default.xexp"))
    print("game view ready:", game)


def window():
    pid = int(PIDFILE.read_text())
    found = []

    @ctypes.WINFUNCTYPE(wt.BOOL, wt.HWND, wt.LPARAM)
    def each(hwnd, _):
        p = wt.DWORD()
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(p))
        if p.value == pid and user32.IsWindowVisible(hwnd):
            r = wt.RECT()
            user32.GetClientRect(hwnd, ctypes.byref(r))
            if r.right > 300:
                found.append(hwnd)
        return True

    user32.EnumWindows(each, 0)
    if not found:
        raise SystemExit("game window not found (not running?)")
    return found[0]


def require_foreground(hwnd, what):
    """Never type into, or photograph, anything but the game: stop if another window is in front."""
    if user32.GetForegroundWindow() != hwnd:
        raise SystemExit(f"The game window is not in front, so {what} was NOT done (it would have affected "
                         "whatever else is on screen). Run this only while the PC is otherwise idle.")


def idle_seconds():
    class LastInput(ctypes.Structure):
        _fields_ = [("size", wt.UINT), ("tick", wt.DWORD)]

    info = LastInput(ctypes.sizeof(LastInput), 0)
    user32.GetLastInputInfo(ctypes.byref(info))
    return ((ctypes.windll.kernel32.GetTickCount() - info.tick) & 0xFFFFFFFF) / 1000


def require_idle(seconds=90):
    """Do not start a run while somebody is using the PC (keyboard or mouse touched recently)."""
    idle = idle_seconds()
    if idle < seconds:
        raise SystemExit(f"PC in use (last keyboard/mouse input {idle:.0f} s ago; need {seconds} s of quiet). "
                         "Nothing was started.")


FOREGROUND = __import__("os").environ.get("EN_PC_FOREGROUND") == "1"


def monitor_rect(number):
    """Work area of the monitor Windows calls \\\\.\\DISPLAY<number>, or None."""
    class Info(ctypes.Structure):
        _fields_ = [("size", wt.DWORD), ("monitor", wt.RECT), ("work", wt.RECT), ("flags", wt.DWORD),
                    ("device", wt.WCHAR * 32)]
    found = {}

    @ctypes.WINFUNCTYPE(wt.BOOL, wt.HANDLE, wt.HDC, ctypes.POINTER(wt.RECT), wt.LPARAM)
    def each(handle, _dc, _rect, _param):
        info = Info()
        info.size = ctypes.sizeof(Info)
        user32.GetMonitorInfoW(handle, ctypes.byref(info))
        found[info.device] = (info.work.left, info.work.top, info.work.right, info.work.bottom)
        return True

    user32.EnumDisplayMonitors(0, 0, each, 0)
    return found.get(f"\\\\.\\DISPLAY{number}"), sorted(found)


WINDOW = tuple(int(v) for v in __import__("os").environ.get("EN_PC_SIZE", "960x540").lower().split("x"))


def place(hwnd, previous_foreground):
    number = int(__import__("os").environ.get("EN_PC_MONITOR", "3"))
    rect, names = monitor_rect(number)
    if rect is None:
        print(f"monitor {number} not found (have {names}); window left where it is")
    else:
        # A plain window of EN_PC_SIZE client pixels (default 960x540), not one that fills the
        # monitor (owner's request, 2026-11-29). Un-maximize without activating, then size the
        # outer frame so the client area is exactly that size.
        cw, ch = WINDOW
        if user32.IsZoomed(hwnd):
            user32.ShowWindow(hwnd, 4)  # SW_SHOWNOACTIVATE restores a maximized window
        style = user32.GetWindowLongW(hwnd, -16)  # GWL_STYLE
        exstyle = user32.GetWindowLongW(hwnd, -20)  # GWL_EXSTYLE
        frame = wt.RECT(0, 0, cw, ch)
        user32.AdjustWindowRectEx(ctypes.byref(frame), style, False, exstyle)
        # SWP_NOZORDER | SWP_NOACTIVATE
        user32.SetWindowPos(hwnd, 0, rect[0] + 40, rect[1] + 40, frame.right - frame.left,
                            frame.bottom - frame.top, 0x0004 | 0x0010)
        print(f"window placed on monitor {number} at {rect[0] + 40},{rect[1] + 40}, client {cw}x{ch}")
    if previous_foreground and user32.GetForegroundWindow() == hwnd:
        user32.SetForegroundWindow(previous_foreground)


def grab(hwnd):
    r = wt.RECT()
    if not FOREGROUND:
        user32.GetClientRect(hwnd, ctypes.byref(r))
        w, h = r.right, r.bottom
        screen = user32.GetDC(0)
        mem = gdi32.CreateCompatibleDC(screen)
        bmp = gdi32.CreateCompatibleBitmap(screen, w, h)
        gdi32.SelectObject(mem, bmp)
        user32.PrintWindow(hwnd, mem, 1 | 2)  # PW_CLIENTONLY | PW_RENDERFULLCONTENT
        info = struct.pack("<IiiHHIIiiII", 40, w, -h, 1, 32, 0, 0, 0, 0, 0, 0)
        buf = ctypes.create_string_buffer(w * h * 4)
        gdi32.GetDIBits(mem, bmp, 0, h, buf, info, 0)
        gdi32.DeleteObject(bmp)
        gdi32.DeleteDC(mem)
        user32.ReleaseDC(0, screen)
        return w, h, buf.raw
    require_foreground(hwnd, "the screen capture")
    user32.GetClientRect(hwnd, ctypes.byref(r))
    w, h = r.right, r.bottom
    pt = wt.POINT(0, 0)
    user32.ClientToScreen(hwnd, ctypes.byref(pt))
    screen = user32.GetDC(0)
    mem = gdi32.CreateCompatibleDC(screen)
    bmp = gdi32.CreateCompatibleBitmap(screen, w, h)
    gdi32.SelectObject(mem, bmp)
    gdi32.BitBlt(mem, 0, 0, w, h, screen, pt.x, pt.y, 0x00CC0020)
    info = struct.pack("<IiiHHIIiiII", 40, w, -h, 1, 32, 0, 0, 0, 0, 0, 0)
    buf = ctypes.create_string_buffer(w * h * 4)
    gdi32.GetDIBits(mem, bmp, 0, h, buf, info, 0)
    gdi32.DeleteObject(bmp)
    gdi32.DeleteDC(mem)
    user32.ReleaseDC(0, screen)
    return w, h, buf.raw  # BGRA


def save_png(path, w, h, bgra):
    rows = bytearray()
    for y in range(h):
        row = bgra[y * w * 4:(y + 1) * w * 4]
        rows.append(0)
        rgb = bytearray(w * 3)
        rgb[0::3] = row[2::4]
        rgb[1::3] = row[1::4]
        rgb[2::3] = row[0::4]
        rows += rgb

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(bytes(rows), 6)) + chunk(b"IEND", b""))


def crop_bars(w, h, bgra):
    """Cut the black letterbox rows above and below the picture (the window may be taller)."""
    def dark(y):
        row = bgra[y * w * 4:(y + 1) * w * 4:4 * 16]
        return max(row) < 10
    top = 0
    while top < h - 1 and dark(top):
        top += 1
    bottom = h
    while bottom > top + 1 and dark(bottom - 1):
        bottom -= 1
    # Keep a 16:9 band when the picture itself is dark at its edges.
    want = min(h, w * 9 // 16)
    if bottom - top < want:
        mid = h // 2
        top, bottom = max(0, mid - want // 2), min(h, mid + want // 2)
    return w, bottom - top, bgra[top * w * 4:bottom * w * 4]


def stats(w, h, bgra):
    step = 4 * 97
    lum = [(bgra[i] + bgra[i + 1] + bgra[i + 2]) / 3 for i in range(0, len(bgra) - 3, step)]
    m = sum(lum) / len(lum)
    sd = (sum((x - m) ** 2 for x in lum) / len(lum)) ** 0.5
    return m, sd, max(lum)


def press(hwnd, name):
    if not FOREGROUND:
        vk = VK[name]
        scan = user32.MapVirtualKeyW(vk, 0)
        user32.PostMessageW(hwnd, 0x0100, vk, 1 | (scan << 16))                       # WM_KEYDOWN
        time.sleep(0.15)
        user32.PostMessageW(hwnd, 0x0101, vk, 1 | (scan << 16) | (1 << 30) | (1 << 31))  # WM_KEYUP
        time.sleep(0.5)
        return
    user32.SetForegroundWindow(hwnd)
    time.sleep(0.15)
    require_foreground(hwnd, f"the '{name}' key press")
    vk = VK[name]
    scan = user32.MapVirtualKeyW(vk, 0)
    user32.keybd_event(vk, scan, 0, 0)
    time.sleep(0.15)
    user32.keybd_event(vk, scan, 2, 0)
    time.sleep(0.5)


def missing_workaround(args, environ):
    """What is missing from the known workaround for the hang at campaign load; empty when it is all there."""
    out = []
    values = [a.partition("=")[2] for a in args if a.partition("=")[0] == "--gpu.vulkan.validation"]
    if not values or any(v != "true" for v in values):
        out.append("--gpu.vulkan.validation=true")
    gpuav = "VK_KHRONOS_VALIDATION_GPUAV_"
    for name in ("ENABLE", "SHADER_INSTRUMENTATION", "POST_PROCESS_DESCRIPTOR_INDEXING"):
        if environ.get(gpuav + name) != "true":
            out.append(gpuav + name + "=true")
    layer = environ.get("VK_LAYER_PATH", "")
    if not layer or not (Path(layer) / "VkLayer_khronos_validation.dll").is_file():
        out.append("VK_LAYER_PATH (the folder with VkLayer_khronos_validation.dll)")
    return out


def layer_loaded(since, seconds=20):
    """True once the log of the game started at <since> says that the validation layer is in the device."""
    end = time.time() + seconds
    while True:
        for log in (WORK / "logs").glob("gow1_*.log"):
            if log.stat().st_mtime >= since and \
                    'Inserted device layer "VK_LAYER_KHRONOS_validation"' in log.read_text("utf-8", "replace"):
                return True
        if time.time() > end:
            return False
        time.sleep(0.5)


def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    if cmd == "prepare":
        prepare()
    elif cmd == "launch":
        if not EXE.is_file():
            raise SystemExit("build it first: gow1_build_title.py configure/build --target host")
        args = [str(EXE), f"--app.root={WORK}", f"--title.game_root={WORK / 'game'}",
                f"--title.update_root={WORK / 'update'}", f"--app.cache_root={WORK / 'cache'}",
                "--gpu.driver=vulkan", "--hid.mnk_mode=true", "--apu.mute=true",
                # Faces and backs: SDK 0073's console 2x sample positions, on by default in the SDK
                # (gpu.vulkan.xenos_2x_sample_locations); the earlier depth_2x_centre stopgap is
                # not passed any more. Needs a host built from series 0073 or later.
                # Windowed, not the SDK's default borderless fullscreen (owner's request, 2026-11-29).
                "--ui.fullscreen=false", f"--ui.window_width={WINDOW[0]}", f"--ui.window_height={WINDOW[1]}",
                *([] if FOREGROUND else ["--hid.mnk_unfocused=true"]),
                # No caller may unmute a PC run: any --apu.mute/--apu.gain/--apu.driver passed is dropped.
                *[a for a in sys.argv[2:] if not a.startswith(("--apu.mute", "--apu.gain", "--apu.driver"))]]
        child_env = env.tool_env()
        # Albion director's rule (2026-12-25), after five plain starts hung the graphics card: no start without the
        # workaround. There is no switch to skip this.
        missing = missing_workaround(args, child_env)
        if missing:
            raise SystemExit("not started: a plain Gears of War start hangs the graphics card on this PC. Missing: "
                             + ", ".join(missing) + ". Use pc_sweep.SETTINGS and pc_sweep.gpuav_env().")
        (WORK / "cache").mkdir(parents=True, exist_ok=True)
        previous = user32.GetForegroundWindow()
        startup = subprocess.STARTUPINFO()
        if not FOREGROUND:
            startup.dwFlags |= subprocess.STARTF_USESHOWWINDOW
            startup.wShowWindow = 4  # SW_SHOWNOACTIVATE
        # Director's rule (2026-12-23): every PC hold runs with the OBS and Overwolf Vulkan layers
        # off, for this process only (they caused device loss in Gears 3). Check the log: only
        # NVIDIA's and the validation layer should show as "Inserted device layer".
        child_env["VK_LOADER_LAYERS_DISABLE"] = "VK_LAYER_OBS_HOOK,VK_LAYER_OW_OBS_HOOK,VK_LAYER_OW_OVERLAY"
        child_env["DISABLE_VULKAN_OBS_CAPTURE"] = "1"
        if not FOREGROUND:
            KEYFILE.write_text("")  # live input: `do` appends lines, the game host reads them
            child_env["EN_GOW1_KEYFILE"] = str(KEYFILE)
        # The host's own lines (wait-hook statistics, hash fix-ups) go to stderr: keep them.
        (WORK / "logs").mkdir(parents=True, exist_ok=True)
        stderr_file = open(WORK / "logs" / "stderr.txt", "w")
        started = time.time()
        p = subprocess.Popen(args, cwd=WORK, env=child_env, stdout=subprocess.DEVNULL, stderr=stderr_file,
                             startupinfo=startup,
                             creationflags=subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP)
        PIDFILE.write_text(str(p.pid))
        print("started pid", p.pid)
        # No game sound through the PC (2026-12-24, after a game on another runtime was heard despite
        # --apu.mute): SDK 0219 opens no audio output while apu.mute is set, and on top of that the game's
        # own Windows audio sessions are muted, on every output, for this process only (never the system
        # volume or another program). The guard mutes any session of the game the moment it appears, until
        # the game exits; once the window is up the launch reads them back. Shared script: tools/pc_audio_session.ps1.
        mute_ps = [r"C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe", "-MTA", "-NoProfile",
                   "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File",
                   str(Path(__file__).resolve().parents[1] / "pc_audio_session.ps1"), "-ProcessId", str(p.pid)]
        subprocess.Popen([*mute_ps, "-Mode", "guard", "-Log", str(WORK / "logs" / "audio_guard.txt")],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         creationflags=subprocess.CREATE_NO_WINDOW | subprocess.CREATE_NEW_PROCESS_GROUP)
        if not FOREGROUND:
            for _ in range(60):
                time.sleep(0.25)
                try:
                    place(window(), previous)
                    break
                except SystemExit:
                    continue
        m = subprocess.run([*mute_ps, "-Mode", "check"], capture_output=True, text=True,
                           creationflags=subprocess.CREATE_NO_WINDOW)
        print("audio:", m.stdout.strip() or m.stderr.strip())
        if m.returncode == 2:
            print("audio: the game has no Windows audio session (expected from SDK 0219); the guard mutes any it opens")
        elif m.returncode != 0:
            subprocess.run(["taskkill", "/PID", str(p.pid), "/T", "/F"], capture_output=True)
            PIDFILE.unlink()
            raise SystemExit("audio: the game's session would not read muted; game stopped")
        if not layer_loaded(started):
            subprocess.run(["taskkill", "/PID", str(p.pid), "/T", "/F"], capture_output=True)
            PIDFILE.unlink()
            raise SystemExit("the log does not show the validation layer in use (the workaround); game stopped")
        print("workaround: validation layer in use")
    elif cmd == "stop":
        if PIDFILE.is_file():
            subprocess.run(["taskkill", "/PID", PIDFILE.read_text().strip(), "/T", "/F"], capture_output=True)
            PIDFILE.unlink()
        print("stopped")
    elif cmd == "do":
        hwnd = window()
        for step in sys.argv[2:]:
            if step.startswith("waitfor:tutorial"):
                # Wait until a tutorial box is on screen (its orange "!" icon): the first one,
                # "WALK", marks the moment the prologue hands control to the player.
                limit = float(step.split(":")[2]) if step.count(":") > 1 else 400
                t_end = time.time() + limit
                while time.time() < t_end:
                    w, h, px = crop_bars(*grab(hwnd))
                    hits = 0
                    for y in range(int(h * 0.21), int(h * 0.26), 2):
                        for x in range(int(w * 0.465), int(w * 0.495), 2):
                            b, g, r = px[(y * w + x) * 4:(y * w + x) * 4 + 3]
                            hits += r > 190 and 60 < g < 170 and b < 80
                    if hits >= 12:
                        break
                    time.sleep(1)
                else:
                    raise SystemExit("no tutorial box appeared")
                print("tutorial box seen")
            elif step.startswith("expect:"):
                # The game names some maps in lower case (sp_factoryinterior_p). An empty place still fails.
                pc_place.expect(WORK / "logs", "(?i)" + step[7:] if step[7:].partition("@")[0] else "")
            elif step.startswith("burst:"):
                # burst:<n>[:<press>]: n pictures as fast as the window can be read, optionally while
                # <press> is held (e.g. burst:40:look_right:6000). For faults that last a frame or two
                # (geometry dropping out): prints the share of near-black picture per frame and keeps
                # every frame in captures/burst-<time>/.
                parts = step.split(":", 2)
                if len(parts) > 2 and not FOREGROUND:
                    with KEYFILE.open("a", encoding="ascii", newline="\n") as f:
                        f.write(parts[2] + "\n")
                    time.sleep(0.4)
                frames = []
                t0 = time.time()
                for _ in range(int(parts[1])):
                    frames.append((time.time() - t0, *crop_bars(*grab(hwnd))))
                folder = env.captures_dir() / ("burst-" + time.strftime("%Y%m%d-%H%M%S"))
                folder.mkdir(parents=True, exist_ok=True)
                shares = []
                for n, (at, w, h, px) in enumerate(frames):
                    sample = px[1::4 * 53]
                    shares.append(100 * sum(1 for v in sample if v < 5) // len(sample))
                    save_png(folder / f"{n:03d}.png", w, h, px)
                print(f"burst {folder} {len(frames)} frames in {frames[-1][0]:.1f} s, black %: " + " ".join(map(str, shares)))
            elif not FOREGROUND and not step.startswith("wait:") and step not in ("shot", "stats"):
                # A press through the game host: "name[+name...][:hold_ms]", e.g. up+look_left:1200
                with KEYFILE.open("a", encoding="ascii", newline="\n") as f:
                    f.write(step + "\n")
                hold = int(step.split(":")[1]) if ":" in step else 150
                time.sleep(hold / 1000 + 0.35)
            elif step in VK:
                press(hwnd, step)
            elif step.startswith("wait:"):
                time.sleep(float(step[5:]))
            elif step in ("shot", "stats"):  # shot: picture without the letterbox bars
                w, h, px = grab(hwnd)
                m, sd, mx = stats(w, h, px)
                print(f"{w}x{h} mean luma {m:.1f} stddev {sd:.1f} max {mx:.0f}")
                if step == "shot":
                    out = env.captures_dir() / ("gow1-pc-" + time.strftime("%Y%m%d-%H%M%S") + ".png")
                    w, h, px = crop_bars(w, h, px)
                    save_png(out, w, h, px)
                    print("shot", out)
    elif cmd == "run":
        # pc.py run <label> [settings...]: launch, go into the campaign (Continue when a checkpoint
        # exists, otherwise New on Normal), wait, capture, stop. Prints per-channel means.
        label = sys.argv[2]
        if FOREGROUND:
            require_idle()
        saves = WORK / "user/B13EBABEBABEBABE/4D5307D5/00000001/GearsCheckpoint"
        has_save = saves.is_dir() and any(f.stat().st_size > 0 for f in saves.glob("*.sav"))
        subprocess.run([sys.executable, __file__, "stop"], capture_output=True)
        subprocess.run([sys.executable, __file__, "launch", *sys.argv[3:]], check=True, capture_output=True)
        time.sleep(36)
        hwnd = window()
        for name, wait in (("start", 7), ("a", 2.5), ("a", 3.5), ("a", 3.5)) + ((() if has_save else (("a", 1),))):
            press(hwnd, name)
            time.sleep(wait)
        time.sleep(50 if has_save else 70)
        try:
            pc_place.expect(WORK / "logs", "(?i)^SP_")
        except SystemExit:
            subprocess.run([sys.executable, __file__, "stop"], capture_output=True)
            raise
        w, h, px = grab(hwnd)
        step = 4 * 97
        n = len(px) // step
        b = sum(px[0::step]) / n
        g = sum(px[1::step]) / n
        r = sum(px[2::step]) / n
        m, sd, mx = stats(w, h, px)
        out = env.captures_dir() / (f"gow1-pc-{label}-" + time.strftime("%H%M%S") + ".png")
        save_png(out, w, h, px)
        print(f"{label}: {'continue' if has_save else 'new'}  mean R {r:.0f} G {g:.0f} B {b:.0f}  contrast {sd:.0f}  -> {out.name}")
        subprocess.run([sys.executable, __file__, "stop"], capture_output=True)
    else:
        print(__doc__)


if __name__ == "__main__":
    main()
