"""Refusals for scripts that drive a handheld.

On 2026-12-25 a test left en_args.txt on a device, pointing a game at a copy of the save folder. The
owner played into that copy and the script's next start replaced it. Rules since then, for every script
that drives a handheld:
  - options for one start only, and removed as soon as the game has read them;
  - never replace or delete a save folder;
  - before starting, ending or sleeping the device, stop for good if a game runs, or a game log is
    there, that the script did not start;
  - a time window agreed with the owner before a long job.
A tool that breaks one of these calls retired() before it touches the device. There is no switch
to get past it: rewrite the tool to the rules, then remove the call.
"""


def retired(tool, why):
    raise SystemExit(f"REFUSED {tool}: {why}. Nothing was sent to the device. See tools/device_guard.py.")


def refuse_if_game_runs(running, what):
    """running: the output of pidof for the game process."""
    if running.strip():
        raise SystemExit(f"REFUSED {what}: a game is running on the device and is left alone. Nothing was changed.")
