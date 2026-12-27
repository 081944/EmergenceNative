"""Check an EN_APU_DUMP file by numbers, never by ear: clipping, sample jumps, silence gaps, level.

    tools\\py.cmd tools\\audio_dump_check.py A.wav [B.wav]

The dump is the whole mix (6 channels, 32-bit float, 48 kHz) before the mute and the gains, so a
muted run is recorded. Per file it prints: length, peak, samples at or beyond full scale, the
largest sample-to-sample jump and how many jumps exceed 0.5, silence gaps (50 ms or longer at
below -80 dBFS on every channel, between louder stretches), and RMS per second (front L+R) as a
compact row. Given two files (old against new on the same fight) it also prints the differences.
Standard library only.
"""
import array
import math
import struct
import sys
from pathlib import Path

RATE = 48000
JUMP = 0.5
SILENT = 10 ** (-80 / 20)
GAP_MS = 50


def read(path):
    raw = Path(path).read_bytes()
    if raw[:4] != b"RIFF" or raw[8:16] != b"WAVEfmt ":
        raise SystemExit(f"{path}: not a WAV file")
    fmt, channels, rate = struct.unpack_from("<HHI", raw, 20)
    bits = struct.unpack_from("<H", raw, 34)[0]
    if fmt != 3 or bits != 32 or rate != RATE:
        raise SystemExit(f"{path}: expected 32-bit float at {RATE} Hz (format {fmt}, {bits} bits, {rate} Hz)")
    size = struct.unpack_from("<I", raw, 40)[0]
    body = raw[44:44 + size]
    body = body[: len(body) - len(body) % (4 * channels)]
    samples = array.array("f")
    samples.frombytes(body)
    if sys.byteorder != "little":
        samples.byteswap()
    return channels, samples


def check(path):
    channels, x = read(path)
    frames = len(x) // channels
    peak = 0.0
    clipped = 0
    max_jump = 0.0
    jumps = 0
    not_finite = 0
    prev = [0.0] * channels
    rms_rows = []
    acc = 0.0
    gaps = []
    quiet_run = 0
    heard = False
    gap_frames = RATE * GAP_MS // 1000
    for f in range(frames):
        base = f * channels
        loud = False
        for c in range(channels):
            v = x[base + c]
            if not math.isfinite(v):
                not_finite += 1
                v = 0.0
            a = abs(v)
            if a > peak:
                peak = a
            if a >= 1.0:
                clipped += 1
            d = abs(v - prev[c])
            if d > max_jump:
                max_jump = d
            if d > JUMP:
                jumps += 1
            prev[c] = v
            if a >= SILENT:
                loud = True
        l, r = x[base], x[base + 1]
        acc += l * l + r * r
        if loud:
            if heard and quiet_run >= gap_frames:
                gaps.append(((f - quiet_run) / RATE, quiet_run * 1000 // RATE))
            quiet_run = 0
            heard = True
        else:
            quiet_run += 1
        if (f + 1) % RATE == 0:
            rms = math.sqrt(acc / (2 * RATE))
            rms_rows.append(max(-120.0, 20 * math.log10(rms)) if rms > 0 else -120.0)
            acc = 0.0
    return {
        "seconds": frames / RATE, "peak": peak, "clipped": clipped, "max_jump": max_jump,
        "jumps": jumps, "not_finite": not_finite, "gaps": gaps, "rms": rms_rows,
    }


def show(path, r):
    print(f"{path}")
    print(f"  {r['seconds']:.1f} s, peak {r['peak']:.3f}, at/over full scale {r['clipped']}, "
          f"not finite {r['not_finite']}")
    print(f"  largest jump {r['max_jump']:.3f}, jumps over {JUMP} {r['jumps']}")
    print(f"  silence gaps >= {GAP_MS} ms between sound: {len(r['gaps'])}"
          + "".join(f"\n    at {t:.2f} s, {ms} ms" for t, ms in r["gaps"][:20]))
    print("  RMS dBFS per second (front L+R): " + " ".join(f"{v:.0f}" for v in r["rms"]))


def main():
    if not 2 <= len(sys.argv) <= 3:
        raise SystemExit(__doc__)
    results = [(p, check(p)) for p in sys.argv[1:]]
    for p, r in results:
        show(p, r)
    if len(results) == 2:
        (_, a), (_, b) = results
        n = min(len(a["rms"]), len(b["rms"]))
        diffs = [abs(a["rms"][i] - b["rms"][i]) for i in range(n)]
        print("Second against first:")
        print(f"  clipped {b['clipped'] - a['clipped']:+d}, jumps {b['jumps'] - a['jumps']:+d}, "
              f"gaps {len(b['gaps']) - len(a['gaps']):+d}, peak {b['peak'] - a['peak']:+.3f}")
        if n:
            print(f"  RMS per second: mean difference {sum(diffs) / n:.1f} dB, largest "
                  f"{max(diffs):.1f} dB (runs are not frame-locked; read as a level check only)")


if __name__ == "__main__":
    main()
