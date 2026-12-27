# Device storage: Games/GearsOfWar3

Local change (2026-12-14) for this handheld: the launcher keeps **everything it owns on the device** in one
folder in shared storage, the way every other port on this handheld does (Halo4, MGS4, Bayonetta, ...), instead
of the app's private `Android/data/.../files` folders. Made because the player asked for the games, the
launcher's settings and the saves to sit under `Games/`, visible and copyable.

The shared storage change lives in the launcher (`frontend`). The four games' packs and the runtime are laid out by the pack
format, and the game host (`host/android`) already takes every path from the launcher through the start intent
(`game_pack`, `runtime_pack`, `game_root`, `files`), so it follows automatically.

## Layout

```
/sdcard/Games/GearsOfWar3/
  gow1/ gow2/ gow3/ gowj/     each game's working copy
    game/                     the installed disc files (default.xex, packages)
    update/                   the title update (TU5 / TU6 / TU4)
    user/                     the game's own profile, saves it mounts, add-on content
    achievements/             the list read from the game's own files
    cache/                    shader and pipeline caches
    logs/
    saves-in/                 saves brought in, waiting for the game's next start
  saves/<game>/current|inbox  live saves and the import queue
  import/<game>/              files picked by the player, waiting for an install or a start
  addon-*.unpacking           an add-on being unpacked
  logs/launcher.log           the launcher's diary (Journal, and the details a report carries)
  files/                      pictures taken from the games (art/), splash, crash traces, the music note
  settings/launcher.json      every launcher setting, written as it changes
  source/                     the player's own originals (disc image, add-on package) — not written by the app
```

## How it is done

`frontend/src/org/emergencenative/frontend/Store.java` is the single place that decides the root:

- `Store.root(c)` = `Environment.getExternalStorageDirectory()/Games/GearsOfWar3` once all-files access is
  granted; until then the app's own external folder, so nothing crashes before the player grants it.
- `Games.base(c)` (the folder every game, save, log and import path is built from) now returns it.
  The microSD choice is gone: `Games.card(c)` returns null and the walkthrough picks the device without asking.
- `Store.files(c)` and `Store.logs(c)` replace the old `getFilesDir()` / `getExternalFilesDir("logs")` uses
  (art, splash, crash traces, imports, the diary).
- `Store.settingsIn` / `Store.watchSettings` keep `settings/launcher.json` in step with the app's own
  `SharedPreferences` ("frontend"): read back before any screen on start, written a second after any change.
  The developer reset (`first-run-again`) deletes it too, or the reset would be undone.
- Numbers in that file are typed (`format` 2): a `long` is written as `{"long": n}`, a `float` as
  `{"float": x}`. Without that, a value small enough for an `int` (a game's save size, 0 bytes) came back as an
  `Integer` and every `getLong` reading it threw — found on the Thor 2026-12-14 as a start-up crash in
  `Games.measured`. `Games.kept()` now also reads whatever number type it finds, so an old file cannot crash it.

## Compact launcher on this fork

The home icon starts Gears of War 3 directly. Android must grant all-files access to use the shared root.
The launcher checks for `gow3/game/default.xex`, the required title update and the installed game and runtime packs.
When something is missing, **安装管理** opens the upstream setup interface. Executable packs and custom driver
libraries still use app-private storage. Copying the shared folder alone does not reinstall them.

Long-press the app icon and choose **游戏设置** on launchers supporting Android shortcuts. During gameplay,
Back or Guide opens the compact panel. Frame rate, quality and driver changes apply on the next game start.
40 FPS requires a suitable 120 Hz mode. The physical button mapping applies on resume and is backed up
in `settings/launcher.json` under `en.button_map`. Each assignment swaps two functions. LT and RT can trade places or swap with a button. The Thor reports them as BRAKE and GAS.
Trigger-to-button mapping presses at 55% and releases at 35%. Button-to-trigger sends full travel or rest.
Directional input, touch input and the Guide button keep their original behavior.

**性能浮窗** shows the five-second presentation count divided by five, median and P95 frame time,
estimated total process CPU milliseconds per frame across all cores (CPUΣ), median GPU busy milliseconds
from Vulkan timestamps and GPU utilization. CPUΣ includes parallel workers and may exceed frame time.
The panel consumes existing log records and pauses with the game. It cannot measure power in watts.

**遮挡剔除** changes on the next game start. **平衡** is the Thor eco default. It uses the last
visibility result for each primitive, keeps recently visible objects for three seconds when results
arrive late and ignores old results after a 120 ms gap in queries. The test bounds are 10% larger to
anticipate objects entering view. **优先性能** uses unmodified bounds, a 350 ms hold and a 450 ms gap.
Both protect camera cuts during cinematics. **优先防闪烁**
keeps the previous always-visible fallback for ordinary primitives at higher draw cost. Explicitly
enabling the old anti-flicker setting retains this mode until a new mode is selected. Shadow queries
are unchanged. Developer overrides in en_args.txt win over these presets.

The eco profile enables SDK 0135 for eligible combined color and depth/stencil clears. The runtime
checks target ownership and sample invariance. Generic tile merging is left disabled because the
Gears 3 scene does not use the two-tile base pass (SDK 0121). Keep 100% screen percentage for Gears 3.
The 85% test changed scene colors on the Thor. The next start restores 100% on devices with the test marker.

## What stays in the app's private storage, on purpose

| Kept private | Why |
|---|---|
| `files/packs/` (downloaded game packs, runtime, driver pack) | They contain the `.so` shared libraries the game host maps with `System.load`. Android does not execute code from shared storage, so a pack there cannot start. |
| `files/drivers/custom/` | The same: it is a Vulkan driver library handed to the game's loader. |
| `shared_prefs/` | The live copy of the settings; `settings/launcher.json` in the Games folder is the durable one and wins on the next start. |

## Rebuild

```powershell
# tools/toolchain.local.json: fast_root, bulk_root, ndk, sdk, jdk, api, platform, build_tools
python tools/build_apks.py frontend --label gamesroot
# out/EmergenceNative-gamesroot.apk
adb install -r out/EmergenceNative-gamesroot.apk
adb shell appops set org.emergencenative.frontend MANAGE_EXTERNAL_STORAGE allow
```

The APK is signed with `private/development.p12` (created on first build if absent). The four games' code is
owner-generated and not in this repository, so this APK is the launcher only: it installs and plays games from
downloaded packs, exactly like the published build.

## Verified on the AYN Thor (2026-12-14)

- APK built, signed, verified and installed; `MANAGE_EXTERNAL_STORAGE` granted with `appops`.
- First start created `Games/GearsOfWar3/{files,logs,settings}` and wrote
  `settings/launcher.json` (`musicVolume`, `device.gpu` = Adreno 740, ...).
- `logs/launcher.log` records the start from inside that folder.
- The player's originals were put in `source/`: the World disc image as `GearsOfWar3.iso` (XGD3; XDVDFS at
  0x2080000, `default.xex` 21,938,176 bytes) and RAAM's Shadow as the 2,144,649,216-byte content package.
- Installed through the launcher's own setup from that image into `gow3/`: `game/` 7.2 GB, 33.5 s copy, verified;
  title update 6 (`TU_16L625B_000001C000000.00000000001GB`, 3,399,680 bytes, SHA-256 `E77418E0…4DD0A204`, the
  package for media ID `58122AD6`) applied into `gow3/update/` in 4.3 s; RAAM's Shadow an add-on in `gow3/user/`
  (1.9 GB). `needs_title_update` was written when the game went in without it and removed when the update landed.
- The game then started from `Games/GearsOfWar3/gow3` (intent `--es play gow3`, the same path as Play now): shader
  cache built 36,363 shaders on the first run, then the title screen ("Press START"), Adreno 740 / Turnip driver.
- Not yet done: a controller-driven run through the menu into gameplay, and a save written and read back.
