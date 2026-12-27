"""Clocks, load per thread and the device's performance mode, for places where Gears of War misses its frame rate.

  clocks_device.py note                 the mode and clock settings as they are now, kept on the PC (once; never written over)
  clocks_device.py watch <name> <s>     every second: clocks, their limits, run and wait time of each game thread (changes nothing)
  clocks_device.py show <name>          the table of an earlier watch again
  clocks_device.py set <key>=<value>    change one noted setting, e.g. system/performance_mode=2; --owner-agreed is required
  clocks_device.py restore              put back what "set" changed, and compare everything with the note

docs/GOW1_NOTES.md, "Towards a steady 60". EN_ADB_SERIAL must name the device. Only in a window from the session that holds
it. The mode is the owner's own setting: without their yes for it, only note, watch and show are used. Which key the device
keeps its mode in is not known beforehand: "note" lists the candidates. If a set changes no clock limit, the key is not the
switch: restore, and ask the owner to change the mode in the device's own menu, then "watch" again.
The note, what was set, and the samples are in EN_RATES_OUT, else private/work/gow1-rates-device.
"""
import json
import os
import re
import sys
import time

import rates_device as rates

adb, dev = rates.adb, rates.dev
OUT = rates.OUT
SPACES = ("system", "secure", "global")
WORDS = re.compile(r"perf|fan|power_mode|game_mode|cpu|gpu|clock|boost", re.I)
CPU = "/sys/devices/system/cpu/cpufreq"
GPU = "/sys/class/kgsl/kgsl-3d0"
LIMITS = (f"for p in {CPU}/policy*; do echo \"limit cpu$(cat $p/related_cpus | tr ' ' ',') $(cat $p/scaling_min_freq) $(cat $p/scaling_max_freq) "
          f"$(cat $p/cpuinfo_max_freq) $(cat $p/scaling_governor)\"; done 2>/dev/null; "
          f"echo \"limit gpu $(cat {GPU}/devfreq/min_freq) $(cat {GPU}/devfreq/max_freq) - $(cat {GPU}/devfreq/governor)\" 2>/dev/null; ")


def paths(serial):
    safe = re.sub(r"\W", "_", serial)
    return OUT / f"mode-note-{safe}.json", OUT / f"mode-set-{safe}.json"


def read(serial):
    """Settings whose name could be the mode, and the clock limits. An answer without its end mark counts as none."""
    out = dev.sh(serial, LIMITS + "".join(f"echo space {s}; settings list {s}; " for s in SPACES) + "echo end=1").replace("\r", "")
    if not out.rstrip().endswith("end=1") or out.count("\nspace ") + out.startswith("space ") != len(SPACES):
        raise dev.Stop(f"no complete answer from the device: {out[-200:]!r}")
    keys, limits, space = {}, {}, ""
    for line in out.split("\n"):
        if line.startswith("limit "):
            _, name, *rest = line.split()
            limits[name] = rest
        elif line.startswith("space "):
            space = line[6:]
        elif space and "=" in line:
            key, _, value = line.partition("=")
            if WORDS.search(key):
                keys[f"{space}/{key}"] = value
    return {"keys": keys, "limits": limits}


def limits_line(now):
    return "; ".join(f"{k} {' '.join(v)}" for k, v in now["limits"].items()) or "limits not readable"


def note(serial):
    kept, _ = paths(serial)
    if kept.exists():
        raise dev.Stop(f"{kept} exists: that is the state to go back to. Move it away yourself for a new window")
    now = read(serial)
    kept.write_text(json.dumps(now, indent=1))
    print("limits (kHz or Hz: min max hardware governor):", limits_line(now))
    for key, value in sorted(now["keys"].items()):
        print(f"  {key} = {value}")


def one(serial, key):
    space, _, name = key.partition("/")
    out = dev.sh(serial, f"settings get {space} {dev.quote(name)}; echo end=1").replace("\r", "")
    if not out.endswith("end=1\n") and not out.endswith("end=1"):
        raise dev.Stop("no complete answer from the device")
    return out.rpartition("end=1")[0].rstrip("\n")


def put(serial, key, value):
    space, _, name = key.partition("/")
    dev.sh(serial, f"settings put {space} {dev.quote(name)} {dev.quote(value)}")
    if one(serial, key) != value:
        raise dev.Stop(f"{key} did not take the value {value!r}; it is {one(serial, key)!r}")


def change(serial, what, agreed):
    kept, made = paths(serial)
    key, _, value = what.partition("=")
    if not agreed:
        raise dev.Stop("the mode is the owner's setting: only with their yes for it (--owner-agreed)")
    if not kept.exists():
        raise dev.Stop("run note first")
    before = json.loads(kept.read_text())
    if key not in before["keys"]:
        raise dev.Stop(f"{key} is not among the noted settings")
    if not re.fullmatch(r"\d{1,2}", value) or not re.fullmatch(r"\d{1,2}", before["keys"][key]):
        raise dev.Stop("only a setting that holds a small number, and only to a small number")
    done = json.loads(made.read_text()) if made.exists() else {}
    if set(done) - {key}:
        raise dev.Stop(f"another setting is still changed: {done}; restore first")
    dev.check(serial, running=bool(dev.look(serial)["pid"]))   # nobody else's session
    if one(serial, key) != done.get(key, before["keys"][key]):
        raise dev.Stop(f"{key} is {one(serial, key)!r}, neither as noted nor as set here: somebody changed it")
    made.write_text(json.dumps({key: value}))   # written first, so a broken connection still leaves the way back
    old = read(serial)
    put(serial, key, value)
    time.sleep(3)
    now = read(serial)
    print("before:", limits_line(old))
    print("after: ", limits_line(now))
    print("clock limits changed" if now["limits"] != old["limits"] else "NO clock limit changed")


def restore(serial):
    kept, made = paths(serial)
    if not kept.exists():
        raise dev.Stop("no note: nothing is known to go back to")
    before = json.loads(kept.read_text())
    done = json.loads(made.read_text()) if made.exists() else {}
    for key, value in done.items():
        now = one(serial, key)
        if now not in (value, before["keys"][key]):
            raise dev.Stop(f"{key} is {now!r}, which was not set here: somebody changed it, ask first")
        put(serial, key, before["keys"][key])
    if done:
        made.unlink()
        time.sleep(3)
    now = read(serial)
    other = [f"{k}: {before['keys'].get(k)} -> {now['keys'].get(k)}" for k in sorted({*before["keys"], *now["keys"]})
             if before["keys"].get(k) != now["keys"].get(k)]
    other += [f"limit {k}: {before['limits'].get(k)} -> {now['limits'].get(k)}" for k in sorted({*before["limits"], *now["limits"]})
              if before["limits"].get(k) != now["limits"].get(k)]
    print("put back:", ", ".join(f"{k} = {before['keys'][k]}" for k in done) or "nothing had been set")
    if other:
        raise dev.Stop("not as noted: " + "; ".join(other))
    print("everything noted is as before")


def watch(serial, name, seconds):
    out = OUT / f"{name}.clocks.txt"
    if out.exists():
        raise SystemExit(f"{out} exists")
    if not 5 <= seconds <= 180:
        raise SystemExit("5 to 180 seconds")
    pid = dev.look(serial)["pid"]
    if not pid.isdigit():
        raise dev.Stop("no game is running")
    # One line per thread: run time and time spent ready but without a processor, in ns (schedstat), and the core it was last on.
    loop = (f"i=0; while [ $i -lt {seconds} ] && [ -d /proc/{pid} ]; do echo \"@ $(date +%T) $(cat /proc/uptime)\"; "
            f"for p in {CPU}/policy*; do echo \"c $(cat $p/related_cpus | tr ' ' ',') $(cat $p/scaling_cur_freq) $(cat $p/scaling_max_freq)\"; done; "
            f"echo \"g $(cat {GPU}/gpuclk) $(cat {GPU}/gpu_busy_percentage)\"; "
            f"grep -H '' /proc/{pid}/task/*/schedstat /proc/{pid}/task/*/stat; i=$((i+1)); sleep 1; done 2>/dev/null; "
            "echo \"heat $(dumpsys thermalservice | grep -m1 'Thermal Status') $(dumpsys battery | grep -E 'level|temperature' | tr -d '\\n')\"; echo end=1")
    text = dev.sh(serial, loop, timeout=seconds * 2 + 60).replace("\r", "")
    out.write_text(text)
    table(text)
    if not text.rstrip().endswith("end=1"):
        raise dev.Stop("the answer was cut off; the table is from what came")


def samples(text):
    found = []
    for line in text.split("\n"):
        if line.startswith("@ "):
            part = line.split()
            found.append({"at": part[1], "up": float(part[2]), "cpu": {}, "gpu": "", "run": {}, "wait": {}, "name": {}, "core": {}})
        elif not found:
            continue
        elif line.startswith("c "):
            part = line.split()
            if len(part) == 4:
                found[-1]["cpu"][part[1]] = (int(part[2]) // 1000, int(part[3]) // 1000)
        elif line.startswith("g "):
            found[-1]["gpu"] = line[2:].replace("%", "").split()
        elif m := re.match(r"/proc/\d+/task/(\d+)/schedstat:(\d+) (\d+)", line):
            found[-1]["run"][m[1]], found[-1]["wait"][m[1]] = int(m[2]), int(m[3])
        elif m := re.match(r"/proc/\d+/task/(\d+)/stat:\d+ \((.*)\) (.*)", line):
            found[-1]["name"][m[1]] = m[2]
            field = m[3].split()
            found[-1]["core"][m[1]] = field[36] if len(field) > 36 else "?"
    return found


def table(text, step=5):
    got = samples(text)
    if len(got) < 2:
        return print("fewer than two samples")
    print("device time | processor MHz now/limit | GPU MHz, busy % | busiest threads: % of a core running, +% ready but waiting for a core, last core")
    for i in range(0, len(got) - 1, step):
        part = got[i:i + step + 1]
        a, b = part[0], part[-1]
        span = b["up"] - a["up"]
        if span <= 0 or len(part) < 2:
            continue
        share = sorted(((b["run"][t] - a["run"][t]) / span / 1e7, (b["wait"][t] - a["wait"][t]) / span / 1e7, t)
                       for t in b["run"] if t in a["run"])[::-1]
        clocks = " ".join(f"{k}: {sum(s['cpu'][k][0] for s in part if k in s['cpu']) // len([s for s in part if k in s['cpu']])}/{b['cpu'][k][1]}"
                          for k in b["cpu"])
        gpu = [s["gpu"] for s in part if len(s["gpu"]) == 2 and all(x.isdigit() for x in s["gpu"])]
        load = f"{sum(int(g[0]) for g in gpu) // len(gpu) // 10**6}, {sum(int(g[1]) for g in gpu) // len(gpu)}" if gpu else "-"
        print(f"{a['at']} | {clocks} | {load} | "
              + "; ".join(f"{b['name'].get(t, '?')}:{t} {r:.0f}+{w:.0f} c{b['core'].get(t, '?')}" for r, w, t in share[:6]))
    for line in text.split("\n"):
        if line.startswith("heat "):
            print(line[5:])


def main():
    args = [a for a in sys.argv[1:] if a != "--owner-agreed"]
    action, rest = (args[0] if args else ""), args[1:]
    if (action, len(rest)) not in (("note", 0), ("watch", 2), ("show", 1), ("set", 1), ("restore", 0)):
        raise SystemExit(__doc__)
    OUT.mkdir(parents=True, exist_ok=True)
    if action == "show":
        return table((OUT / f"{rest[0]}.clocks.txt").read_text())
    if not os.environ.get("EN_ADB_SERIAL"):
        raise SystemExit("set EN_ADB_SERIAL to the device handed over")
    serial = adb.pick_device()
    if action == "note":
        note(serial)
    elif action == "watch":
        watch(serial, rest[0], int(rest[1]))
    elif action == "set":
        change(serial, rest[0], "--owner-agreed" in sys.argv)
    else:
        restore(serial)


if __name__ == "__main__":
    try:
        main()
    except dev.Stop as stop:
        sys.exit(f"STOP: {stop}")
