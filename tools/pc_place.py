r"""Is the running game where a scripted run expects it to be?

The runtime logs an "EN frames 5 s: ... place "<map> / <sub-level>"" line every 5 seconds. A script that
walks the menus blind can end up in another mode and then measure the wrong thing (2026-12-25: two "Horde"
runs of Gears 3 were the campaign's first level). So: check the place before recording anything.

In a pc.py "do" loop:   elif step.startswith("expect:"): pc_place.expect(WORK / "logs", step[7:])
As a step:              expect:<regular expression>[@<seconds to wait, default 20>], e.g. expect:\AMP_@30
                        Use \A for the start of the place, not ^: through tools\py.cmd, cmd removes an
                        unquoted ^ and the expression then matches anywhere in the place.
It prints the place, and ends the script with an error if no line of the last 15 seconds matches.

  pc_place.py <log folder or file> [<expression>[@seconds]]   from the command line; exit 0 match, 1 not
"""
import re
import sys
import time
from datetime import datetime
from pathlib import Path

LINE = re.compile(r'^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d).*EN frames .*place "([^"]*)"')
FRESH_S = 15


def newest_log(where):
    where = Path(where)
    if where.is_file():
        return where
    logs = sorted(where.glob("*.log"), key=lambda p: p.stat().st_mtime)
    return logs[-1] if logs else None


def current(where):
    """(place, age in seconds) from the last such line of the newest log, or (None, None)."""
    log = newest_log(where)
    if log is None:
        return None, None
    with log.open("rb") as f:
        f.seek(0, 2)
        f.seek(max(0, f.tell() - 400_000))
        text = f.read().decode("utf-8", "replace")
    for line in reversed(text.splitlines()):
        m = LINE.match(line)
        if m:
            at = datetime.strptime(m.group(1), "%Y-%m-%d %H:%M:%S")
            return m.group(2), (datetime.now() - at).total_seconds()
    return None, None


def expect(where, spec):
    pattern, _, limit = spec.rpartition("@") if re.search(r"@\d+$", spec) else (spec, "", "20")
    if not pattern:
        raise SystemExit("expect: no place given")
    end = time.time() + float(limit)
    while True:
        place, age = current(where)
        fresh = place is not None and age <= FRESH_S
        if fresh and re.search(pattern, place):
            print(f'place "{place}": as expected')
            return place
        if time.time() >= end:
            raise SystemExit(f'WRONG PLACE: wanted {pattern}, the log says '
                             + (f'"{place}"' + ("" if fresh else f" ({age:.0f} s ago)") if place is not None else "nothing"))
        time.sleep(1)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    if len(sys.argv) > 2:
        expect(sys.argv[1], sys.argv[2])
    else:
        print(current(sys.argv[1]))
