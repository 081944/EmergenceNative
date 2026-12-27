"""Translate a title's stored shaders as a Mali-like device would and validate them. No GPU, no game.

    tools\\py.cmd tools\\shader_check.py <folder with <title>.xsh and <title>.fbo.vk.xpso> [--keep 40] [--jobs 2]

Uses the object files of build/gow3-host, so build that first. The modules it writes come from the
title's shaders: they go to tmp/shader-check and are deleted at the end.
"""
import argparse, os, re, shlex, shutil, subprocess, sys
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import env

IDLE = 0x00000040 | 0x08000000  # IDLE_PRIORITY_CLASS, CREATE_NO_WINDOW


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("folder", type=Path)
    ap.add_argument("--keep", type=int, default=40, help="validate one in n of the shaders that do not export")
    ap.add_argument("--jobs", type=int, default=2)
    ap.add_argument("--val", action="append", default=[], help="an extra option for spirv-val")
    a = ap.parse_args()
    build = env.ROOT / "build/gow3-host"
    work = env.ROOT / "tmp/shader-check"
    shutil.rmtree(work, ignore_errors=True)
    (work / "spv").mkdir(parents=True)
    try:
        return run(a, build, work)
    finally:
        shutil.rmtree(work, ignore_errors=True)


def run(a, build, work):
    ninja = (build / "build.ninja").read_text(encoding="utf8")
    link = re.search(r"^build out/win-amd64/rexgpu-xenos-vulkan\.dll .*?: \S+ (.*?)(?: \| .*)?\n((?:  .*\n)+)", ninja, re.M)
    objects = [o for o in link[1].split() if o.endswith(".obj")]
    libraries = re.search(r"LINK_LIBRARIES = (.*)", link[2])[1].split()
    comp = re.search(r"^build \S*spirv_translator_memexport\.cpp\.obj: .*\n((?:  .*\n)+)", ninja, re.M)[1]
    var = {k: v for k, v in re.findall(r"  (\w+) = (.*)", comp)}
    cxx = env.ROOT / "toolchain/llvm-mingw/bin/x86_64-w64-mingw32-clang++.exe"
    flags = [f for k in ("DEFINES", "INCLUDES", "FLAGS") for f in shlex.split(var[k])]
    flags = [f for f in flags if f != "-Werror"]
    exe = work / "translate_all.exe"
    os.environ["TEMP"] = os.environ["TMP"] = str(env.ROOT / "tmp")
    subprocess.run([str(cxx), *flags, "-c", str(Path(__file__).parent / "shader-check/translate_all.cpp"), "-o", str(work / "t.obj")], cwd=build, check=True, creationflags=IDLE)
    rsp = work / "link.rsp"
    rsp.write_text("\n".join([(work / "t.obj").as_posix(), *objects, *libraries]), encoding="utf8")
    subprocess.run([str(cxx), "-static", "-o", str(exe), f"@{rsp.as_posix()}"], cwd=build, check=True, creationflags=IDLE)
    os.environ["PATH"] = str(build / "out/win-amd64") + os.pathsep + os.environ["PATH"]
    xsh = next(a.folder.glob("*.xsh")); xpso = next(a.folder.glob("*.fbo.vk.xpso"))
    r = subprocess.run([str(exe), str(xsh), str(xpso), str(work / "spv"), str(a.keep), *map(str, a.folder.glob("*.early.list"))], capture_output=True, text=True, creationflags=IDLE)
    print(r.stdout.strip()); code = r.returncode
    if code not in (0, 1):
        print(f"stopped with {code:#x} at", (work / "spv/current.txt").read_text() if (work / "spv/current.txt").exists() else "the start")
        return 1
    val = env.load()["ndk"] / "shader-tools/windows-x86_64/spirv-val.exe"
    files = sorted((work / "spv").glob("*.spv"))

    def check(f):
        r = subprocess.run([str(val), "--target-env", "vulkan1.3", "--scalar-block-layout", *a.val, str(f)], capture_output=True, text=True, creationflags=IDLE)
        return f.name, r.returncode, (r.stderr or r.stdout).strip().splitlines()[:1]

    with ThreadPoolExecutor(a.jobs) as pool:
        results = list(pool.map(check, files))
    kinds = {"cs": "exporting, compute form", "ex": "exporting, vertex form", "sh": "others, sampled"}
    for k, text in kinds.items():
        mine = [r for r in results if r[0].startswith(k)]
        print(f"{text}: {len(mine)} validated, {sum(1 for r in mine if r[1])} invalid")
    bad = [r for r in results if r[1]]
    for text, n in Counter(re.sub(r"\d+", "#", r[2][0] if r[2] else "?") for r in bad).most_common(12):
        print(f"  {n} x {text}  (first: {next(r[0] for r in bad if re.sub(r'[0-9]+', '#', r[2][0] if r[2] else '?') == text)})")
    return 1 if bad or code else 0


sys.exit(main())
