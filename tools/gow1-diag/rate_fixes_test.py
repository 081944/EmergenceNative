"""Test games/gow1/engine/src/rate_fixes.h against the game's own script, without the game.

  tools\\py.cmd -B tools\\gow1-diag\\rate_fixes_test.py <WarfareGame.u> [<other package.u> ...]

The packages are the owner's, unpacked under private/work (docs/GOW1_NOTES.md). Each correction is tried at every
byte: it must take hold exactly once in WarfareGame and never elsewhere, change only its own number, and give the
same time on screen at 40 and 60 as at 30. Prints what it found; exit code 1 on any failure.
"""
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CPP = r'''
#include "rate_fixes.h"
#include <cmath>
#include <cstdio>
#include <fstream>
#include <iterator>
#include <vector>
using namespace gow1_rate;
static int bad = 0;
static void Check(bool ok, const char* what) { if (!ok) ++bad; std::printf("%s  %s\n", ok ? "ok  " : "FAIL", what); }
static float F(const uint8_t* p) { uint32_t b = Read32(p); float f; std::memcpy(&f, &b, 4); return f; }
int main(int argc, char** argv) {
  const char* name[] = {"hit marker", "turning aim", "blood pools"};
  bool (*fix[])(uint8_t*, float) = {HitMarker, TurnPenalty, BloodPool};
  for (int a = 1; a < argc; ++a) {
    std::ifstream in(argv[a], std::ios::binary);
    const std::vector<uint8_t> file((std::istreambuf_iterator<char>(in)), {});
    std::vector<uint8_t> d(file);
    std::printf("%s: %zu bytes\n", argv[a], d.size());
    if (d.size() < 1000) { Check(false, "readable"); continue; }
    for (int k = 0; k < 3; ++k) {
      d = file; size_t at = 0; int hits = 0;
      for (size_t i = 0x80; i + 0x80 < d.size(); ++i) if (fix[k](d.data() + i, 1.0f)) { at = i; ++hits; }
      std::printf("  %s: %d match(es)\n", name[k], hits);
      Check(hits == (a == 1 ? 1 : 0), "expected number of matches");
      if (hits != 1 || a != 1) continue;
      const int num = k == 0 ? 0x41 : k == 1 ? -0x5F : -0x13;
      if (k < 2) Check(d == file, "at scale 1 the bytecode is byte for byte the game's own");
      else Check(d[at - 0x14] == 0x1E && F(&d[at + num]) == 0.003f, "at scale 1 the amount is the game's 0.003");
      for (int fps : {40, 60}) {
        const float s = Scale(fps, 1.0 / fps);
        Check(fix[k](d.data() + at, s), "takes hold again on what it wrote");
        size_t changed = 0; for (size_t i = 0; i < d.size(); ++i) if (d[i] != file[i] && !(i >= at + num - 1 && i < at + num + 4)) ++changed;
        Check(changed == 0, "nothing else changed");
        if (k == 1) { const double v = Read32(&d[at + num]); std::printf("     %d fps: divisor %.0f, penalty at the same turn speed %.3f of the console's\n", fps, v, (30.0 / fps) / (v / 1024)); Check(std::fabs((30.0 / fps) / (v / 1024) - 1) < 0.001, "same penalty"); }
        else { const float step = F(&d[at + num]); float x = 0; int n = 0; while (x < 1.0f && n < 10000) { x += step; ++n; }
          const double t = double(n) / fps, want = k == 0 ? 20.0 / 30 : 334.0 / 30; std::printf("     %d fps: step %.5f, %.2f s (console %.2f s)\n", fps, step, t, want); Check(std::fabs(t - want) < 0.06, "same time"); }
      }
    }
  }
  Check(Scale(30, 1.0 / 60) == 1.0f && Scale(0, 1.0 / 60) == 1.0f, "cap 30 or none: always 1");
  Check(Scale(60, 1.0 / 20) == 1.0f && Scale(60, 0) == 1.0f && Scale(60, NAN) == 1.0f, "slow or missing frame time: 1");
  Check(Scale(60, 0.0001) == 0.25f, "very short frame: held at a quarter");
  std::printf("%d failure(s)\n", bad);
  return bad ? 1 : 0;
}
'''
if len(sys.argv) < 2:
    raise SystemExit(__doc__)
compiler = next(iter(sorted((ROOT / "toolchain/llvm-mingw").rglob("x86_64-w64-mingw32-clang++.exe"))), None)
if not compiler:
    raise SystemExit("no llvm-mingw compiler under toolchain")
with tempfile.TemporaryDirectory(dir=ROOT / "tmp") as t:
    src, exe = Path(t) / "t.cpp", Path(t) / "t.exe"
    src.write_text(CPP)
    subprocess.run([compiler, "-std=c++20", "-O2", "-Wall", "-static", "-I", ROOT / "games/gow1/engine/src", src, "-o", exe], check=True)
    sys.exit(subprocess.run([exe, *sys.argv[1:]]).returncode)
