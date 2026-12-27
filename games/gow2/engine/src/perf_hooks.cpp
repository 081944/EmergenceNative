// Gears of War 2 (TU6) wait-loop hooks - Emergence Native, GPL-3.0-only.
//
// Copied from games/gowj/engine/src/perf_hooks.cpp (itself Gears 3's) on 2026-11-29 with Gears 2's
// addresses, matched to Gears 3's functions by opcode sequence (ratios 0.95, 0.93, 0.96, 0.85):
//   sub_82B09158 -> sub_829A6240  the D3D library's wait for the GPU (61 instructions, calls the step)
//   sub_82B0D078 -> sub_82991628  one step of that wait (54 instructions, the same 8 db16cyc)
//   sub_82B0DEA8 -> sub_82992348  one poll of a query result (221 instructions here, 216 there)
//   sub_82972948 -> sub_828170F0  the render-thread loop that calls the poll (37 instructions)
// The hooks only add waits; they read no game structures. NOT YET MEASURED for Gears 2 (no PC
// profile, no device run). The comments below are Judgment's and Gears 3's, with addresses replaced;
// the measurements quoted are Gears 3's on the Thor. The two return addresses in the query note
// are Judgment's.
//
// Valid ONLY for the TU6 image (0.0.6.5, media ID 63AF211E). Off switch for comparison: the host
// option --en.wait_hooks=0 (title_main.cpp), or the environment variable EN_GOW2_WAIT_HOOKS=0.
//
// ----- Judgment's header follows -----
//// Gears of War: Judgment (TU4) wait-loop hooks - Emergence Native, GPL-3.0-only.
//
// Copied from games/gow3/engine/src/perf_hooks.cpp on 2026-11-29 with Judgment's addresses. The
// four functions were matched to Gears 3's by identical opcode sequences (61, 54, 216 and 36
// instructions; the step has the same 8 db16cyc) after a PC profile showed the render thread at
// 100% of a core in the first three. The measurements quoted below are Gears 3's on the Thor;
// nothing has been measured for Judgment on a device yet. games/gow2/codegen/ has no hooks
// reference file: the paths in the comments below are Gears 3's.
//
// The Xbox 360 Direct3D library that is linked into the game waits for the GPU by polling in a
// loop whose only delay is a run of `db16cyc` instructions. Those are no-ops in recompiled code,
// so the game's render thread spins on a full CPU core for as long as the GPU thread is busy
// (measured on the Thor: 35% of all CPU samples of the process in sub_829A6240 / sub_82991628 /
// sub_82992348).
//
// The generated functions are weak aliases of their __imp__ bodies, so a strong definition here
// replaces them without regenerating code. Each hook runs the original step unchanged and only
// adds a wait in front of it when the step is being called in a tight loop.
//
// The sites are the ones COGBox found for Gears 3 (games/gow3/codegen/gow3_tu6_hooks_reference.toml,
// MIT, LICENSES/COGBox-MIT.txt), carried to Gears 2 by the opcode match above. The code is this
// project's own: COGBox waits on an event of its patched runtime, which does not exist here.

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <thread>
#include <unordered_map>

#include <rex/logging/log_category.h>
#include <rex/perf/frame_events.h>
#include <rex/ppc/hook.h>
#include <rex/settings_registry.h>

REX_EXTERN(__imp__sub_829A6240);
REX_EXTERN(__imp__sub_82991628);
REX_EXTERN(__imp__sub_82992348);
REX_EXTERN(__imp__sub_828170F0);
REX_EXTERN(__imp__sub_8273E030);
REX_EXTERN(__imp__sub_827C0F70);
REX_EXTERN(__imp__sub_82362C20);
REX_EXTERN(__imp__sub_82363D58);
REX_EXTERN(__imp__sub_82363F10);
REX_EXTERN(__imp__sub_82371830);
REX_EXTERN(__imp__sub_82738B88);
REX_EXTERN(__imp__sub_82739B58);

namespace {

std::atomic<int> g_wait_hooks{-1};

bool WaitHooksEnabled() {
  int state = g_wait_hooks.load(std::memory_order_relaxed);
  if (state < 0) {
    const char* value = std::getenv("EN_GOW2_WAIT_HOOKS");
    state = (value && value[0] == '0') ? 0 : 1;
    g_wait_hooks.store(state, std::memory_order_relaxed);
  }
  return state != 0;
}

// How a wait is treated depends on how long that one wait has lasted:
//   - the first 300 microseconds: nothing added. Most waits are over by then, and a sleep here
//     costs far more than it saves: on Android a 100 microsecond sleep returns after 200 or more;
//   - up to 4 milliseconds: the thread yields between polls;
//   - longer (the GPU really is the limit): short sleeps, so a long wait costs almost no CPU.
//
// "That one wait" matters. The first versions of this code guessed a wait from calls following
// each other closely. A level whose render thread waits hundreds of times per frame, back to
// back, then looked like one endless wait and every poll slept: Act IV "Crater" and Act V
// "Ascension" ran at 18 fps on the Thor with the hooks and 29 without. The D3D wait is now timed
// from the entry of the function that loops over the steps (sub_829A6240).
void PaceWait(std::chrono::steady_clock::duration waited) {
  if (waited > std::chrono::milliseconds(4)) {
    std::this_thread::sleep_for(std::chrono::microseconds(100));
  } else if (waited > std::chrono::microseconds(300)) {
    std::this_thread::yield();
  }
}

thread_local bool t_in_gpu_wait = false;
thread_local std::chrono::steady_clock::time_point t_gpu_wait_start{};

// The query poll loop has no function of its own to time, so a run of polls is recognised by
// calls less than 100 microseconds apart; anything slower starts a new run.
struct PollRun {
  std::chrono::steady_clock::time_point last{};
  std::chrono::steady_clock::time_point start{};

  void Step() {
    const auto now = std::chrono::steady_clock::now();
    if (now - last > std::chrono::microseconds(100)) {
      start = now;
    }
    // Yield only: a sleep here would make the next poll look like a new run anyway.
    if (now - start > std::chrono::microseconds(300)) {
      std::this_thread::yield();
    }
    last = std::chrono::steady_clock::now();
  }
};

}  // namespace

namespace {
void BlurTick(uint8_t* base);  // motion blur in play, below
}  // namespace

// The D3D library's wait for the GPU: loops over sub_82991628 until the GPU has caught up.
REX_HOOK_RAW(sub_829A6240) {
  BlurTick(base);
  const bool outer = !t_in_gpu_wait;
  if (outer) {
    t_in_gpu_wait = true;
    t_gpu_wait_start = std::chrono::steady_clock::now();
  }
  __imp__sub_829A6240(ctx, base);
  if (outer) {
    t_in_gpu_wait = false;
  }
}

// One step of that wait.
// EN_PACE_ALL_WAITS=1: the step is called from five more loops of the library (sub_829A5268, sub_829A5898,
// sub_829A73D0, sub_829AB8E0, sub_829AC378: waits for a stretch of the command ring, for a resource, for
// idle), and those spin on a full core. On the Mali tablet the first of them was half of the render
// thread's time in Act 5 "Free Parking". Each loop notes the time it began at +20 of the record it
// hands to the step, so a new record or time is a new wait: many short waits in a row are not taken
// for a long one (see PaceWait). From Judgment's file (57350fd). Run on the Mali tablet only
// (2026-12-26, Free Parking, one run each: 119 -> 127 frames per 5 s); on no other device.
bool PaceAllWaits() {
  static const bool on = [] {
    const char* value = std::getenv("EN_PACE_ALL_WAITS");
    return value && value[0] == '1';
  }();
  return on;
}
REX_HOOK_RAW(sub_82991628) {
  if (t_in_gpu_wait && WaitHooksEnabled()) {
    PaceWait(std::chrono::steady_clock::now() - t_gpu_wait_start);
  } else if (PaceAllWaits() && WaitHooksEnabled()) {
    thread_local uint32_t record = 0, began = 0;
    thread_local std::chrono::steady_clock::time_point start{};
    const uint32_t this_record = ctx.r3.u32;
    uint32_t this_began;  // compared only, so its byte order does not matter
    std::memcpy(&this_began, base + this_record + 20, sizeof(this_began));
    const auto now = std::chrono::steady_clock::now();
    if (this_record != record || this_began != began) {
      record = this_record;
      began = this_began;
      start = now;
    }
    PaceWait(now - start);
  }
  __imp__sub_82991628(ctx, base);
}

// One poll of a GPU query result (called in a loop by the render thread, sub_828170F0).
REX_HOOK_RAW(sub_82992348) {
  if (WaitHooksEnabled()) {
    thread_local PollRun run;
    run.Step();
  }
  {
    // With real occlusion queries the game waits here for last frame's results. Past one
    // millisecond of polling it is losing frame time: tell the graphics side, which answers
    // from the newest results it has (SDK patch 0029). Polls less than two milliseconds apart
    // count as one wait.
    //
    // What this amounts to (measured 2026-11-29, PC, Act I chapter 1): the game polls its
    // queries one after another, so the polls run together into one wait and practically every
    // result is answered early. Timing each query on its own instead (the caller, sub_828170F0,
    // polls once and then from its wait loop; Judgment's return addresses were 0x8299339C/0x829933C0)
    // changed nothing at limits of 1 and 4 ms, and at 12 ms a quarter to a half of the results
    // were still late: the real results arrive most of a frame after the game asks. Using them
    // again needs the graphics side to deliver sooner, not a longer wait here.
    thread_local std::chrono::steady_clock::time_point wait_start{};
    thread_local std::chrono::steady_clock::time_point last_poll{};
    const auto now = std::chrono::steady_clock::now();
    if (now - last_poll > std::chrono::milliseconds(2)) {
      wait_start = now;
    }
    last_poll = now;
    // EN_GOW2_QUERY_WAIT_US changes the limit for tests (0: every poll is overdue, which shows
    // on a fast PC what a slow GPU does to the picture).
    static const std::chrono::microseconds limit = [] {
      const char* value = std::getenv("EN_GOW2_QUERY_WAIT_US");
      return std::chrono::microseconds(value ? std::atol(value) : 1000);
    }();
    if (now - wait_start >= limit) {
      rex::perf::QueryResultsOverdue().store(true, std::memory_order_relaxed);
    }
  }
  __imp__sub_82992348(ctx, base);
}
// ---- Occlusion results answered per object ----------------------------------------------------
// Ported 2026-11-30 from games/gowj/engine/src/perf_hooks.cpp (REX_HOOK_RAW(sub_82993380), itself
// Gears 3's sub_82972948; needs SDK patch 0036). In Judgment it took the first checkpoint on the
// Thor from 22.4 to 29-30 fps (draws 3,959 -> 1,483), because a query the game could not wait for
// was answered with the last result of a reused record, so culled lights were drawn anyway.
//
// Gears 2's wait-for-result function is sub_828170F0 (it polls sub_82992348 once, then in a loop).
// Unlike Judgment's, it is given the D3D query object itself in r3 (not an engine wrapper with the
// query at +4), and r4 is where the sample count goes. The D3D query object has Judgment's layout
// (+0 device, +4 type 9 = occlusion, +24 fence stamp of its end, +28 its sample count records,
// +148 their number); the device fields moved: +10896 the fence address and +10908 the current
// fence (Judgment +11024/+11036), read from sub_82992348. Two callers (Judgment has three):
//   0x827310B0 in sub_82730F70 : r3 = *(r29+4), slot r29+4
//   0x827314E4 in sub_82731468 : r3 = *(r11),   slot r11
// Each read is answered with this object's own last real result (keyed by caller and slot), and
// the query read now is registered so its result becomes the object's next one; an object seen
// for the first time counts as visible. EN_GOW2_OCCLUSION=record keeps the game's own behaviour
// (for comparison), =wait lets it wait for every result. NOT YET MEASURED (PC or Thor).
namespace {

enum OcclusionModeKind { kOcclusionByObject = 0, kOcclusionByRecord = 1, kOcclusionWait = 2 };

int ModeFromText(const char* value) {
  return !value || !value[0] ? kOcclusionByObject : value[0] == 'r' ? kOcclusionByRecord
                                                  : value[0] == 'w' ? kOcclusionWait
                                                                    : kOcclusionByObject;
}

std::atomic<int> g_occlusion_mode{-1};
// Cutscenes wait for every result (2026-12-02): with per-object answers, the first frames after a
// cutscene camera cut used results from the old camera, so characters the new shot hides showed for
// two frames (Intervention's pod cut) or a foreground character was culled for a frame (Leviathan's
// cut to the three-character shot); the 360 shows neither, and waiting is clean on the PC.
// Set by the cinematic hook below. EN_GOW2_OCCLUSION_CUTSCENES: "wait" (default), "visible" (no wait:
// a late answer never hides, as in play; NOT YET MEASURED on the Thor), "object" (the fault, to compare).
std::atomic<bool> g_occlusion_cinematic{false};
int OcclusionCutsceneMode() {  // 'w', 'v' or 'o'
  static const int mode = [] {
    const char* v = std::getenv("EN_GOW2_OCCLUSION_CUTSCENES");
    return v && (v[0] == 'o' || v[0] == 'v') ? v[0] : 'w';
  }();
  return mode;
}
bool OcclusionWaitInCutscenes() { return OcclusionCutsceneMode() == 'w'; }
// Diagnosis only (on/off picture comparisons, Judgment's tools/gowj-diag/pc_lights_sweep.py): when
// EN_GOW2_OCCLUSION_FILE names a file, its first word (object|record|wait) is re-read about every
// 250 ms, so the answers can be switched in a running game between two pictures of the same view.
const char* g_mode_file = nullptr;
std::atomic<int64_t> g_mode_file_next{0};

int OcclusionMode() {
  int mode = g_occlusion_mode.load(std::memory_order_relaxed);
  if (mode < 0) {
    mode = ModeFromText(std::getenv("EN_GOW2_OCCLUSION"));
    g_mode_file = std::getenv("EN_GOW2_OCCLUSION_FILE");
    g_occlusion_mode.store(mode, std::memory_order_relaxed);
  }
  if (g_mode_file) {
    const int64_t now = std::chrono::duration_cast<std::chrono::milliseconds>(
                            std::chrono::steady_clock::now().time_since_epoch()).count();
    int64_t due = g_mode_file_next.load(std::memory_order_relaxed);
    if (now >= due && g_mode_file_next.compare_exchange_strong(due, now + 250)) {
      if (FILE* f = std::fopen(g_mode_file, "rb")) {
        char text[16] = {};
        std::fread(text, 1, sizeof(text) - 1, f);
        std::fclose(f);
        const int next = ModeFromText(text);
        if (next != mode) {
          std::fprintf(stderr, "gow2 occlusion mode %s\n",
                       next == kOcclusionByObject ? "object" : next == kOcclusionByRecord ? "record" : "wait");
          g_occlusion_mode.store(next, std::memory_order_relaxed);
          mode = next;
        }
      }
    }
  }
  return mode;
}

uint32_t GuestU32(const uint8_t* base, uint32_t address) {
  uint32_t value;
  std::memcpy(&value, base + address, sizeof(value));
  return __builtin_bswap32(value);
}

void PutGuestU32(uint8_t* base, uint32_t address, uint32_t value) {
  value = __builtin_bswap32(value);
  std::memcpy(base + address, &value, sizeof(value));
}

// Lights whose glare is scaled by how much of them is in view (sub_827C0F70 below). Ported 2026-12-25
// from Gears 3 (7d71de5, games/gow3 perf_hooks.cpp). The rules against pop-in are wrong for these: an
// object the game believes visible is tested again only now and then, and in every frame without a test
// the game sets its share of the view to the largest value there is, so a light behind cover keeps
// glowing whatever count it was answered with. A light gets its own last real result, zero included;
// the game then tests it again every frame. OFF unless EN_GOW2_OCCLUSION_LIGHTS=1:
// never exercised yet, and only a few Gears 2 levels have such lights (docs/GOW2_NOTES.md).
struct LightState {
  std::chrono::steady_clock::time_point drawn{};      // last time the game asked for its brightness
  std::chrono::steady_clock::time_point result_at{};  // when `samples` was last answered from
  uint32_t samples = 0;
  uint64_t tag = 0;
};
std::mutex g_lights_mutex;
std::unordered_map<uint64_t, LightState> g_lights;  // by view state and primitive
std::atomic<size_t> g_lights_known{0};

// Off while the reads are not answered here: in a waiting cutscene the game has the real results, and
// what is remembered is from before it.
bool LightRuleEnabled() {
  static const bool on = [] {
    const char* v = std::getenv("EN_GOW2_OCCLUSION_LIGHTS");
    return v && v[0] && v[0] != '0';
  }();
  return on && OcclusionMode() == kOcclusionByObject &&
         !(OcclusionWaitInCutscenes() && g_occlusion_cinematic.load(std::memory_order_relaxed));
}

uint64_t LightKey(uint32_t view_state, uint32_t primitive) {
  return (static_cast<uint64_t>(view_state) << 32) | primitive;
}

// The count to answer a read with if the primitive is such a light; false if it is not one (or has not
// been drawn for a while: the address may be another object's by now, and a light that is drawn again
// is recognised again).
bool LightAnswer(uint64_t key, uint64_t tag, uint32_t* samples, bool* known) {
  if (!g_lights_known.load(std::memory_order_relaxed)) {
    return false;
  }
  std::lock_guard lock(g_lights_mutex);
  auto it = g_lights.find(key);
  if (it == g_lights.end()) {
    return false;
  }
  LightState& light = it->second;
  const auto now = std::chrono::steady_clock::now();
  if (now - light.drawn > std::chrono::seconds(10)) {
    g_lights.erase(it);
    g_lights_known.store(g_lights.size(), std::memory_order_relaxed);
    return false;
  }
  light.tag = tag;
  *known = rex::perf::OcclusionQueryLookup(tag, samples);
  if (*known) {
    light.samples = *samples;
    light.result_at = now;
  } else {
    // The history table moved (results are kept by its entries): for a moment, what the light had.
    *samples = now - light.result_at < std::chrono::milliseconds(250) ? light.samples : 0;
  }
  return true;
}

}  // namespace

REX_HOOK_RAW(sub_828170F0) {
  if (OcclusionMode() != kOcclusionByObject ||
      (OcclusionWaitInCutscenes() && g_occlusion_cinematic.load(std::memory_order_relaxed))) {
    __imp__sub_828170F0(ctx, base);
    return;
  }
  uint32_t slot;
  switch (static_cast<uint32_t>(ctx.lr)) {
    case 0x827310B0:
      slot = ctx.r29.u32 + 4;
      break;
    case 0x827314E4:
      slot = ctx.r11.u32;
      break;
    default:
      __imp__sub_828170F0(ctx, base);
      return;
  }
  const uint32_t query = ctx.r3.u32;
  if (!query) {
    __imp__sub_828170F0(ctx, base);
    return;
  }
  const uint32_t out = ctx.r4.u32;
  const uint32_t count = GuestU32(base, query + 148);
  if (GuestU32(base, query + 4) != 9 || !count || count > 8) {
    __imp__sub_828170F0(ctx, base);
    return;
  }
  uint32_t records[8];
  for (uint32_t i = 0; i < count; ++i) {
    // The 0xE0000000 range maps 4 KB further on in physical memory, where the command
    // processor sees the record.
    const uint32_t va = GuestU32(base, query + 28 + 4 * i);
    records[i] = (va & 0x1FFFFFFF) + (va >= 0xE0000000u ? 0x1000u : 0u);
  }
  bool reached = true;
  const uint32_t stamp = GuestU32(base, query + 24);
  {
    const uint32_t device = GuestU32(base, query);
    const uint32_t fence_address = GuestU32(base, device + 10896);
    static std::atomic<uint32_t> fence_registered{0};
    if (fence_address && fence_registered.exchange(fence_address) != fence_address) {
      rex::perf::OcclusionFenceSource(reinterpret_cast<const uint32_t*>(base + fence_address));
    }
    if (stamp && fence_address) {
      const uint32_t current = GuestU32(base, device + 10908);
      const uint32_t completed = GuestU32(base, fence_address);
      reached = (current - stamp) >= (current - completed);
    }
  }
  const uint64_t tag = (static_cast<uint64_t>(static_cast<uint32_t>(ctx.lr)) << 32) | slot;
  // Each use of a query object (one issue, one fence stamp) is registered once.
  thread_local std::unordered_map<uint32_t, uint32_t> registered_stamp;
  bool own = false;
  auto seen = registered_stamp.find(query);
  if (seen == registered_stamp.end() || seen->second != stamp || !stamp) {
    if (registered_stamp.size() > 65536) {
      registered_stamp.clear();
    }
    registered_stamp[query] = stamp;
    own = rex::perf::OcclusionQueryRegister(tag, records, count, stamp, reached);
  }
  // ---- A late answer does not hide (ported 2026-12-03 from Gears 3, games/gow3 perf_hooks.cpp,
  // EN_GOW3_OCCLUSION_PRIMS=auto; docs/SHADER_PLAN.md "3 December") --------------------------------
  // The GPU's result comes a whole frame after the game's read (Thor, Gears 3: 16 to 33 ms), so a
  // by-object answer is the object's result from an earlier frame, and while the camera moves that
  // is "hidden" for objects that are really visible, about 24 times a second roaming in Gears 3: the
  // owner's pop-in when moving (Gears 2, 2026-12-02: "if the character moves, there's pop in").
  // Gears 2's two readers match Gears 3's by what they do with the count (generated code):
  //   0x827310B0 (sub_82730F70)  stores samples / (view width x height) in the primitive's history
  //                              (+16): Gears 3's two primitive readers. Never hidden by a late
  //                              answer while the frame rate holds: it keeps its own count, and
  //                              only zero becomes one sample (drawn; a flare behind a wall stays
  //                              as good as dark).
  //   0x827314E4 (sub_82731468)  only asks "zero or not" of a table of its own: Gears 3's third
  //                              reader (shadows, by the look of it). Keeps by-object answers.
  // EN_GOW2_OCCLUSION_PRIMS (default: neither; hide as before with the hold rule, see below): "auto" hides again, carefully (a result older than 120 ms or
  // an object visible within the last 3 s does not hide), only while the mean frame time stays
  // above 37 ms (27 fps) for 1.5 s, and tries always-visible again after 6 s, doubling to 48 s;
  // "visible" never hides; "object" is the behaviour before (to compare). Never hides in a cutscene.
  // Thor, 2026-12-03: "auto" fixed the pop-in (5,817 -> 76 wrong "hidden" answers per 90 s roaming Sinkhole)
  // but cost 5 to 8 fps standing in heavy views, so it is not the default.
  enum { kPrimsByObject = 0, kPrimsVisible = 1, kPrimsAuto = 2 };
  static const int prims_mode = [] {
    const char* v = std::getenv("EN_GOW2_OCCLUSION_PRIMS");
    return !v ? kPrimsByObject : v[0] == 'v' ? kPrimsVisible : v[0] == 'a' ? kPrimsAuto : kPrimsByObject;
  }();
  const bool cinematic = g_occlusion_cinematic.load(std::memory_order_relaxed);
  bool auto_hiding = false;
#ifdef REX_PERF_OCCLUSION_TIMELY
  if (prims_mode == kPrimsAuto) {
    // One render thread reads the queries, so plain statics do.
    using Clock = std::chrono::steady_clock;
    // Gears 2 (Thor, Sinkhole, 2026-12-04): one 1.5 s try of "hide nothing" put the frame time from 43 to
    // 51 ms and it took about 50 s to come back, because the game stops asking about objects it was
    // told are visible; a try every 6 to 48 s kept the start of Sinkhole at 21 fps against the hold
    // rule's 26. So here: start hiding, try "hide nothing" only when the frame time has been at the
    // 30 fps cap for 2 s (never on the timer alone), give a try up after 0.6 s of slow frames, and
    // back off up to 5 min after a failed one.
    static bool hiding = true;
    static Clock::time_point changed = Clock::now(), checked{}, retry_at{};
    static int backoff_s = 6;
    static bool trial = false;
    // Both limits below are for 30 fps: with the 40 or 60 option auto then never hides above 27 fps, and
    // heavy views draw everything (Odin 3 at 60, 2026-12-25: on in 0% of campaign play, 44% of the answers
    // "visible" for hidden objects). EN_GOW2_OCCLUSION_AUTO_RATE=1 (off by default; run on the PC
    // 2026-12-26, NOT MEASURED on a device) makes them follow gpu.xenos.fps_cap when that is 40 or 60; at 30 nothing changes. A value
    // given in _SLOW_US or _FAST_US always wins.
    static const long frame_target_us = [] {
      const char* on = std::getenv("EN_GOW2_OCCLUSION_AUTO_RATE");
      if (!on || on[0] != '1') {
        return 0L;  // the 30 fps limits
      }
      int cap = 0;
      if (auto found = rex::GetSettingsRegistry().Find("gpu.xenos.fps_cap")) {
        cap = std::atoi((*found)->GetText().c_str());
      }
      std::fprintf(stderr, "gow2 occlusion auto: cap %d, limits follow it: %s\n", cap,
                   cap == 40 || cap == 60 ? "yes" : "no");
      return cap == 40 || cap == 60 ? 1000000L / cap : 0L;
    }();
    static const long slow_us = [] {
      const char* v = std::getenv("EN_GOW2_OCCLUSION_AUTO_SLOW_US");
      // 37000: 27 fps (Gears 3's value); the same 11% over the target at 40 and 60 (27.75 and 18.5 ms).
      return v ? std::atol(v) : frame_target_us ? frame_target_us * 111 / 100 : 37000L;
    }();
    const auto now = Clock::now();
    if (now - checked > std::chrono::milliseconds(100)) {
      checked = now;
      const long frame_us = static_cast<long>(rex::perf::FrameTimeUs());
      const auto since = now - changed;
      static int slow_checks = 0;  // slow for 1.5 s, so one long frame (a load) does not count
      slow_checks = frame_us > slow_us ? slow_checks + 1 : 0;
      static const long fast_us = [] {
        const char* v = std::getenv("EN_GOW2_OCCLUSION_AUTO_FAST_US");
        return v ? std::atol(v) : frame_target_us ? frame_target_us + 500 : 33700L;  // at the frame cap
      }();
      static int fast_checks = 0;
      fast_checks = frame_us <= fast_us ? fast_checks + 1 : 0;
      if (!hiding) {
        if (slow_checks >= (trial ? 6 : 15) && since > std::chrono::milliseconds(trial ? 500 : 1200)) {
          hiding = true;
          changed = now;
          if (trial) {
            backoff_s = std::min(backoff_s * 2, 300);  // always-visible did not hold: try later
          }
          trial = false;
          retry_at = now + std::chrono::seconds(backoff_s);
        } else if (trial && since > std::chrono::seconds(8)) {
          trial = false;
          backoff_s = 6;
        }
      } else if (now >= retry_at && fast_checks >= 20) {
        hiding = false;
        changed = now;
        trial = true;
      }
      rex::perf::OcclusionNoteHiding(hiding);
    }
    auto_hiding = hiding && !cinematic;
  }
#endif
  const bool primitive_reader = static_cast<uint32_t>(ctx.lr) == 0x827310B0;
  const bool never_hide =
      primitive_reader && (prims_mode == kPrimsVisible || (prims_mode == kPrimsAuto && !auto_hiding) ||
                           (cinematic && OcclusionCutsceneMode() == 'v'));
  uint32_t samples = 0;
  int how = own ? 0 : 1;
  bool known = false;
  // The view state and the primitive as sub_82730F70 looks the history up by.
  const bool is_light = primitive_reader && LightRuleEnabled() &&
                        LightAnswer(LightKey(ctx.r24.u32, ctx.r30.u32), tag, &samples, &known);
#ifdef REX_PERF_OCCLUSION_TIMELY
  // Gears 2's default (2026-12-03, after the Thor and PC runs of that day): always hide as before, but
  // an object with a visible result in the last 3 s is not hidden by a late answer (the hold rule).
  //   - Never hiding ("visible", and "auto" while the frame rate holds) is too dear here: standing at
  //     Sinkhole's start the PC drew 6,762 draws a frame against 2,796, and the Thor ran 16.5 fps
  //     against 23. The game re-asks about an object it believes visible only rarely, so one wrong
  //     "visible" keeps a hidden object drawn for seconds.
  //   - The age rule (a result older than 120 ms does not hide) does the same damage for the same
  //     reason (5,987 draws a frame): off unless EN_GOW2_OCCLUSION_MAX_AGE_MS is set.
  //   - The hold rule alone costs nothing standing (2,800 draws) and, roaming Nexus for 75 s on the
  //     PC, leaves 438 answers "hidden" for a visible object of by-object's 3,319 (1 s hold: 1,352).
  static const long max_age_us = [] {
    const char* v = std::getenv("EN_GOW2_OCCLUSION_MAX_AGE_MS");
    return v ? std::atol(v) * 1000L : 0L;  // off: see the 2026-12-03 note above
  }();
  static const long hold_us = [] {
    const char* v = std::getenv("EN_GOW2_OCCLUSION_HOLD_MS");
    // 3 s, not Gears 3's 1 s: PC, Nexus, 75 s roaming (2026-12-03), answers "hidden" for a visible object:
    // by object 3,319; these rules with 1 s 956, with 3 s 153, for 21,761 against 23,272 answers
    // "visible" for a hidden one (never hiding: 34 and 99,290).
    const long us = v ? std::atol(v) * 1000L : 3000000L;
    rex::perf::OcclusionHoldVisible(us);
    return us;
  }();
  // The rules are for the primitive reader only. The table reader (shadows) asks rarely and nearly
  // always gets "hidden" (Thor, Sinkhole, 2026-12-03: 23 visible of 19,484 queries per 5 s), so its
  // results age past the limit and the rule answered "visible": the game then drew those shadows and
  // stopped asking (that query class vanished from the log), and the frame time stood at 60.7 ms
  // against 42 ms, whether primitives were hidden or not (16.5 fps against 23, standing).
  // EN_GOW2_OCCLUSION_TABLE_HOLD=1 (2026-12-05, NOT YET MEASURED on the Thor): the hold rule alone for the
  // table reader, never the age limit that did the damage above. Why: at Landown the number of
  // per-object shadow volumes drawn changes almost every frame (frame signature, 419 changes in 90 s;
  // 214 with this reader forced visible), i.e. shadows come and go for a frame on late answers. An
  // entry seen visible in the last 3 s is then not hidden by a late "hidden"; one that is nearly
  // always hidden (the 19,461 of 19,484 above) never had a visible result to hold, so it stays hidden.
  static const bool table_hold = [] {
    const char* v = std::getenv("EN_GOW2_OCCLUSION_TABLE_HOLD");
    return v && v[0] == '1';
  }();
  const bool rules_apply =
      primitive_reader || table_hold || (cinematic && OcclusionCutsceneMode() == 'v');
  static const long return_gap_us = [] {  // an object not read for this long has come back: see Gears 3's hook
    const char* v = std::getenv("EN_GOW2_OCCLUSION_RETURN_MS");
    const long us = v ? std::atol(v) * 1000L : 0L;
    rex::perf::OcclusionReturnGap(us);
    return us;
  }();
  if (is_light) {
    // Answered above.
  } else if (rules_apply && (max_age_us > 0 || hold_us > 0 || return_gap_us > 0 || OcclusionCutsceneMode() == 'v')) {
    int64_t waited_us = 0;
    // The age limit only while there is headroom (2026-12-05): where auto has gone back to hiding
    // because the frame rate is not held, turning stale "hidden" answers into "visible" adds draws
    // exactly where they cost most (Thor, Sinkhole: 27.2 fps with the limit, 28.5 without; the
    // hospital and Landown, where auto does not hide, lose nothing and keep the pop-in gain).
    // EN_GOW2_OCCLUSION_AGE_ALWAYS=1 keeps it on regardless, to compare.
    static const bool age_always = [] {
      const char* v = std::getenv("EN_GOW2_OCCLUSION_AGE_ALWAYS");
      return v && v[0] == '1';
    }();
    const long age_us = (!primitive_reader && !(cinematic && OcclusionCutsceneMode() == 'v'))
                            ? 0L  // the table reader in play: hold only, see table_hold above
                        : (prims_mode == kPrimsAuto && auto_hiding && !age_always) ? 0L : max_age_us;
    known = rex::perf::OcclusionQueryLookupTimely(tag, &samples, 0, age_us, &waited_us);
    // In a cutscene without waiting: after a camera cut every earlier result is from the other
    // camera, so an object whose own result is not in is not hidden (either reader).
    if (cinematic && OcclusionCutsceneMode() == 'v' && !own && known && samples == 0) {
      known = false;
    }
    // A rule said "do not hide": drawn, but with one sample when its last result was zero, not the
    // made-up count of an unknown object (flares and coronas take their brightness from the count).
    if (!known) {
      uint32_t earlier = 0;
      if (rex::perf::OcclusionQueryLookup(tag, &earlier)) {
        samples = earlier ? earlier : 1;
        known = true;
      }
    }
  } else {
    known = rex::perf::OcclusionQueryLookup(tag, &samples);
  }
#else
  if (!is_light) {
    known = rex::perf::OcclusionQueryLookup(tag, &samples);
  }
#endif
  if (is_light) {
    how = known ? how : 2;
  } else if (!known) {
    // Not known yet: visible. EN_GOW2_OCCLUSION_UNKNOWN=<n> sets the count for the primitive reader. One
    // sample (Judgment's rule, 25dd056) was tried for lights that shine through walls (2026-12-25, PC): it
    // is not the cure, and later reads were wrongly answered "hidden" more often (65 against 4 in the same
    // camera turn, two runs each), so 1000 stays.
    static const uint32_t unknown_samples = [] {
      const char* v = std::getenv("EN_GOW2_OCCLUSION_UNKNOWN");
      const long n = v && v[0] ? std::strtol(v, nullptr, 10) : 1000;
      return static_cast<uint32_t>(n > 0 ? n : 1000);
    }();
    samples = primitive_reader ? unknown_samples : 1000;
    how = 2;
  }
  if (never_hide && samples == 0 && !is_light) {
    samples = 1;
  }
  // Diagnosis only: EN_GOW2_OCCLUSION_TABLE=visible|hidden forces every answer to the table reader
  // (0x827314E4), to see on the PC what that table gates (2026-12-04: outdoors its late answers are
  // the wrong-hidden ones that are left while the primitive reader is never told "hidden").
  if (!primitive_reader) {
    static const int table_force = [] {
      const char* v = std::getenv("EN_GOW2_OCCLUSION_TABLE");
      return !v ? 0 : v[0] == 'v' ? 1 : v[0] == 'h' ? 2 : 0;
    }();
    if (table_force == 1) samples = samples ? samples : 1;
    if (table_force == 2) samples = 0;
  }
  rex::perf::OcclusionTagCountRead(how);
#ifdef REX_PERF_OCCLUSION_TIMELY
  rex::perf::OcclusionNoteAnswer(tag, samples, how != 2);  // the log's "hidden for a visible object" count
#endif
  PutGuestU32(base, out, samples);
  ctx.r3.u64 = 1;
}

namespace {
// Diagnosis only: EN_GOW2_OCCLUSION_LIGHTS_LOG=1 writes a line when a light goes behind cover or comes out
// (its real results), and every 5 s how many lights were asked for. It also runs with the rule off.
bool LightLogEnabled() {
  static const bool on = std::getenv("EN_GOW2_OCCLUSION_LIGHTS_LOG") != nullptr;
  return on;
}
void LightLog(uint64_t key, bool known, uint32_t samples) {
  if (!LightLogEnabled()) {
    return;
  }
  static std::mutex mutex;
  static std::unordered_map<uint64_t, int> last;  // 0 no result, 1 hidden, 2 visible
  static uint32_t asked = 0, hidden = 0;
  static auto window = std::chrono::steady_clock::now();
  std::lock_guard lock(mutex);
  const double at = std::chrono::duration<double>(std::chrono::system_clock::now().time_since_epoch()).count();
  const int state = !known ? 0 : samples ? 2 : 1;
  int& before = last[key];
  if (state && before != state) {
    std::fprintf(stderr, "gow2 light %.3f %08X %s -> %s (%u samples)\n", at, static_cast<uint32_t>(key),
                 before == 0 ? "new" : before == 1 ? "hidden" : "visible", state == 1 ? "hidden" : "visible", samples);
    before = state;
  }
  ++asked;
  hidden += state == 1;
  const auto now = std::chrono::steady_clock::now();
  if (now - window > std::chrono::seconds(5)) {
    std::fprintf(stderr, "gow2 lights 5 s to %.3f: %u asked, %u of them hidden, %zu lights seen\n", at, asked, hidden,
                 last.size());
    std::fflush(stderr);
    asked = hidden = 0;
    window = now;
  }
}
}  // namespace
// The brightness of a light's glare: the primitive's share of the view (its history entry, +16) divided
// by the light's own area on the screen, limited to 0..1 and faded by the game. [[r3 + 16] + 8] is the
// primitive, [r4 + 4] the view state (its history table at +536). Being asked for here is what makes a
// primitive a light for the reads above. While its last real result is zero the share is zero, not the
// largest value the game assumes in frames without a test.
REX_HOOK_RAW(sub_827C0F70) {
  const bool rule = LightRuleEnabled();
  if (rule || (LightLogEnabled() && OcclusionMode() == kOcclusionByObject)) {
    const uint32_t info = GuestU32(base, ctx.r3.u32 + 16);
    const uint32_t primitive = info ? GuestU32(base, info + 8) : 0;
    const uint32_t view_state = GuestU32(base, ctx.r4.u32 + 4);
    if (primitive && view_state) {
      PPCContext call = ctx;
      call.r3.u64 = view_state + 536;
      call.r4.u64 = primitive;
      __imp__sub_8273E030(call, base);
      if (const uint32_t history = call.r3.u32) {
        uint64_t tag = 0;
        {
          std::lock_guard lock(g_lights_mutex);
          if (g_lights.size() > 4096) {
            g_lights.clear();
          }
          LightState& light = g_lights[LightKey(view_state, primitive)];
          light.drawn = std::chrono::steady_clock::now();
          tag = light.tag;
          g_lights_known.store(g_lights.size(), std::memory_order_relaxed);
        }
        if (!tag) {  // not read as a light yet: the primitive reader's tag for this entry
          tag = (0x827310B0ull << 32) | (history + 4);
        }
        uint32_t samples = 0;
        const bool known = rex::perf::OcclusionQueryLookup(tag, &samples);
        LightLog(LightKey(view_state, primitive), known, samples);
        if (rule && known && samples == 0) {
          PutGuestU32(base, history + 16, 0);
        }
      }
    }
  }
  __imp__sub_827C0F70(ctx, base);
}

extern "C" void en_gow2_set_wait_hooks(int enabled) {
  g_wait_hooks.store(enabled ? 1 : 0, std::memory_order_relaxed);
}

// ---- Cinematics: no draw left out while a cutscene plays (docs/SHADER_PLAN.md, SDK 0079) -------
// Judgment and Gears 3 use UInterpTrackInstDirector::InitTrackInst / TermTrackInst. Gears 2's older
// UE3 has no InitTrackInst of its own for the director (vtable 0x8210F310: entry 69 is the shared
// empty stub, which sibling instances override; the director overrides only entry 70). So:
//   sub_824AD710  the director instance's internal constructor (stores the vtable): Matinee makes one
//                 per director track when a cutscene starts. The first one, at boot, is the class
//                 default object and is never a cutscene; it is skipped.
//   sub_824B8770  TermTrackInst (vtable entry 70): the cutscene ends.
//   sub_824AD728  the director instance's deleting destructor (vtable entry 2): an instance that goes
//                 away without TermTrackInst (the title screen's, when the menu level is unloaded).
// Checked on the PC (2026-12-01 18:21-18:28, hospital): constructed at the in-engine cutscene's start
// ("Tip of the Spear"), TermTrackInst when Choose Path was answered, a new one for the next cutscene.
// The cutscene is on while any instance holds the camera (see sub_824B8360 below; until 2026-12-03 it
// was every constructed instance). EN_GOW2_CINEMATIC=log logs every change.
REX_EXTERN(__imp__sub_824B8770);
REX_EXTERN(__imp__sub_824AD728);

namespace {
bool CinematicLog() {
  static const bool on = [] {
    const char* v = std::getenv("EN_GOW2_CINEMATIC");
    return v && std::strcmp(v, "log") == 0;
  }();
  return on;
}
double CinematicSeconds() {  // wall clock, to line up with the driver's screenshot times
  return std::chrono::duration<double>(std::chrono::system_clock::now().time_since_epoch()).count();
}
std::mutex g_cinematic_lock;
std::unordered_map<uint32_t, int> g_cinematic_live;  // director instances that hold the camera
// Of those, the ones that cut the view to something else than what it already was. A radio talk the
// player walks through (hospital lobby, Anya; owner 2026-12-04: no blur while the player walks) is a
// director whose camera was already the view target: instance+60 (taken from) == what it looks through.
// The Tai cutscene right after takes the camera from another object. Only motion blur uses this.
std::unordered_map<uint32_t, int> g_cinematic_cut;

// ---- Motion blur in play (owner, 2026-12-02: "cutscenes can keep it ... regular play doesn't need it")
// The engine settings object (FSystemSettings, 0x831598B8 in TU6; filled from [SystemSettings] by
// sub_82362C20, which pairs each key name with a field address: "MotionBlur", UTF-16 at 0x820C0D70,
// with the object + 44, a 32-bit UBOOL). The field is checked at every D3D GPU wait (BlurTick): 0
// while no cutscene plays, the game's own value while one does (director-track signal above).
// EN_GOW2_MOTION_BLUR: "play-off" (default), "game" (untouched), "off" (always off), "log" (play-off and
// log each change).
constexpr uint32_t kBlurField = 0x831598B8 + 44;
enum class BlurMode { kPlayOff, kGame, kOff };
BlurMode g_blur_mode = BlurMode::kOff;  // owner, 2026-12-04: off everywhere, cutscenes included
bool g_blur_log = false;
std::atomic<bool> g_blur_cinematic{false};
std::atomic<uint32_t> g_blur_game{2};  // the game's own value; 2 = not read yet
std::once_flag g_blur_once;

// The blur pass reads a texture that the screen buffers' object (0x8315ED80) keeps at +560. The game makes
// it (sub_82738B88) only if the render thread's copy of the setting (the settings object + 536) is on when
// the buffers are built, but picks the blur pass (sub_82371830) by the setting itself, which BlurTick
// writes. Blur on without the texture reads guest address 8 (device crash, 2026-12-25; GOW2_NOTES.md).
// So blur stays off while the texture is missing. Test switches, compiled out of the Android library:
//   EN_GOW2_MOTION_BLUR_GUARD=0          leaves the guard out
//   EN_GOW2_MOTION_BLUR_TEST=no-texture  builds the buffers without the texture
//   EN_GOW2_MOTION_BLUR_TEST=command     sends one engine command before the buffers are built
//   EN_GOW2_MOTION_BLUR_KEEP=0           lets the render thread's copy take our 0, as before 2026-12-25
constexpr uint32_t kBlurCopy = 0x831598B8 + 536;
constexpr uint32_t kScreenBuffers = 0x8315ED80;
constexpr uint32_t kBlurTexture = kScreenBuffers + 560;

bool BlurMayRun(uint8_t* base) {
#ifndef __ANDROID__
  static const bool guard = [] {
    const char* v = std::getenv("EN_GOW2_MOTION_BLUR_GUARD");
    return !(v && std::strcmp(v, "0") == 0);
  }();
  if (!guard) return true;
#endif
  return GuestU32(base, kBlurTexture) != 0;
}

/** True for the first 40 calls: these events are rare, and a report must not fill up with them. */
bool BlurEventLogged() {
  static std::atomic<int> count{0};
  return count.load(std::memory_order_relaxed) < 40 && count.fetch_add(1, std::memory_order_relaxed) < 40;
}

/** "Kept off" can repeat every frame: three lines, counted apart so that they cannot use up the others. */
void LogBlurKeptOff(uint8_t* base, const char* where) {
  static std::atomic<int> count{0};
  if (count.load(std::memory_order_relaxed) >= 3 || count.fetch_add(1, std::memory_order_relaxed) >= 3) return;
  REXLOG_INFO("EN motion blur: kept off {}, its texture is missing (copy {})", where, GuestU32(base, kBlurCopy));
}

/** Logs each change of the render thread's copy and of the texture, whoever made it: the game makes the
 *  texture only if the copy is on when the buffers are built, once, before the menu. */
void BlurWatch(uint8_t* base) {
  static std::atomic<uint32_t> last{0};  // bit 0: the copy is on, bit 1: the texture is there
  const uint32_t now = (GuestU32(base, kBlurCopy) ? 1u : 0u) | (GuestU32(base, kBlurTexture) ? 2u : 0u);
  if (last.load(std::memory_order_relaxed) == now) return;
  const uint32_t before = last.exchange(now);
  if (before != now && BlurEventLogged()) {
    REXLOG_INFO("EN motion blur: now copy {}, texture {} (before: copy {}, texture {})", now & 1,
                now & 2 ? "there" : "none", before & 1, before & 2 ? "there" : "none");
  }
}
void BlurInit() {
  const char* v = std::getenv("EN_GOW2_MOTION_BLUR");
  // "off" (default since 2026-12-04), "play-off" (the game's blur in real cutscenes only: the launcher's
  // optional "Cinematic motion blur"), "game" (untouched), "log" (play-off, logging each change).
  if (v && std::strcmp(v, "game") == 0) g_blur_mode = BlurMode::kGame;
  if (v && std::strcmp(v, "off") == 0) g_blur_mode = BlurMode::kOff;
  if (v && (std::strcmp(v, "play-off") == 0 || std::strcmp(v, "log") == 0)) g_blur_mode = BlurMode::kPlayOff;
  g_blur_log = v && std::strcmp(v, "log") == 0;
  REXLOG_INFO("EN motion blur: option received \"{}\", so {}", v ? v : "(none)",
              g_blur_mode == BlurMode::kGame ? "the game's own"
              : g_blur_mode == BlurMode::kPlayOff ? "in cutscenes only" : "off");
}

void BlurTick(uint8_t* base) {
  std::call_once(g_blur_once, BlurInit);
  BlurWatch(base);
  if (g_blur_mode == BlurMode::kGame) return;
  const uint32_t current = GuestU32(base, kBlurField);
  uint32_t game = g_blur_game.load(std::memory_order_relaxed);
  if (game == 2) {
    if (current > 1) return;  // not set up yet (or not a UBOOL): leave it
    if (current == 0) return;  // the game's settings not read yet, or blur off by the game itself
    game = current;
    g_blur_game.store(game);
    if (g_blur_log) std::fprintf(stderr, "gow2 motion blur: game value %u found t=%.1f\n", game, CinematicSeconds());
  }
  const bool cinematic = g_blur_cinematic.load(std::memory_order_relaxed);
  const bool wanted = g_blur_mode == BlurMode::kPlayOff && cinematic;
  const bool may_run = !wanted || BlurMayRun(base);
  if (!may_run) LogBlurKeptOff(base, "in a cutscene");
  const uint32_t want = (wanted && may_run) ? game : 0;
  if (current == want) return;
  PutGuestU32(base, kBlurField, want);
  if (g_blur_log) {
    std::fprintf(stderr, "gow2 motion blur -> %u (%s) t=%.1f\n", want, cinematic ? "cutscene" : "play",
                 CinematicSeconds());
  }
}

}  // namespace

// The game's handler for the engine command SCALE (r4: the command, UTF-16). It applies the settings for every
// other command that reaches it too, so any command in play or at the start copies the live settings.
namespace {
thread_local char t_command[24] = "";  // the first word of the command being handled, for the log

void NoteCommand(uint8_t* base, uint32_t text) {
  size_t n = 0;
  for (; text && n + 1 < sizeof(t_command); ++n) {
    const uint32_t at = text + static_cast<uint32_t>(n) * 2;
    const uint32_t c = (GuestU32(base, at & ~3u) >> ((at & 2) ? 0 : 16)) & 0xFFFF;
    if (c <= ' ') break;
    t_command[n] = c < 127 ? static_cast<char>(c) : '?';
  }
  t_command[n] = 0;
}

/** The value of blur the render thread's copy takes: the game's own, never the 0 that BlurTick holds in the live
 *  setting. With a 0 in the copy the screen buffers are built without the blur texture. */
uint32_t BlurForCopy(uint32_t taken) {
#ifndef __ANDROID__
  static const bool keep = [] {  // EN_GOW2_MOTION_BLUR_KEEP=0: without this, to show the difference
    const char* v = std::getenv("EN_GOW2_MOTION_BLUR_KEEP");
    return !(v && std::strcmp(v, "0") == 0);
  }();
  if (!keep) return taken;
#endif
  const uint32_t game = g_blur_game.load(std::memory_order_relaxed);
  return taken == 0 && g_blur_mode != BlurMode::kGame && game != 2 ? game : taken;
}
}  // namespace

REX_HOOK_RAW(sub_82362C20) {
  NoteCommand(base, ctx.r4.u32);
  __imp__sub_82362C20(ctx, base);
  t_command[0] = 0;
}

// The game refreshes the render thread's copy of its settings.
REX_HOOK_RAW(sub_82363D58) {
  if (BlurEventLogged()) {
    REXLOG_INFO("EN motion blur: settings applied with blur {} (copy was {}), from {:08X}, command \"{}\"",
                GuestU32(base, kBlurField), GuestU32(base, kBlurCopy), static_cast<uint32_t>(ctx.lr), t_command);
  }
  __imp__sub_82363D58(ctx, base);
  // Without a render thread the game writes the copy itself, there and then.
  if (!GuestU32(base, 0x831451A8)) {
    const uint32_t copy = GuestU32(base, kBlurCopy), want = BlurForCopy(copy);
    if (copy != want) PutGuestU32(base, kBlurCopy, want);
  }
}

// The queued half of that: the render thread takes the values over (the first one, +8, is blur). Corrected here
// and not in the live setting, which the render thread reads and writes at the same time.
REX_HOOK_RAW(sub_82363F10) {
  const uint32_t message = ctx.r3.u32, taken = GuestU32(base, message + 8), want = BlurForCopy(taken);
  if (BlurEventLogged()) {
    REXLOG_INFO("EN motion blur: render thread takes copy {} (sent {}, was {})", want, taken, GuestU32(base, kBlurCopy));
  }
  if (want != taken) PutGuestU32(base, message + 8, want);
  __imp__sub_82363F10(ctx, base);
}

#ifndef __ANDROID__
// Test only, EN_GOW2_MOTION_BLUR_TEST=command: one engine command on the game's thread, after BlurTick has set the
// live setting to 0 and before the screen buffers are built. This function reads the gamepads there.
REX_EXTERN(__imp__sub_8280A040);
REX_HOOK_RAW(sub_8280A040) {
  static const bool wanted = [] {
    const char* v = std::getenv("EN_GOW2_MOTION_BLUR_TEST");
    return v && std::strcmp(v, "command") == 0;
  }();
  static std::atomic<bool> sent{false};
  if (wanted && !sent.load(std::memory_order_relaxed) && g_blur_game.load() != 2 && !GuestU32(base, kBlurField) &&
      !GuestU32(base, kScreenBuffers + 28) && !sent.exchange(true)) {
    REXLOG_INFO("EN motion blur: TEST sends one command before the screen buffers are built");
    const auto saved = ctx;
    ctx.r3.u64 = 0x831598B8;
    ctx.r4.u64 = 0x820C0CC4;  // a word the game holds itself ("DynamicShadows"); not SCALE
    ctx.r5.u64 = 0;           // where it would print; not used on this path
    sub_82362C20(ctx, base);
    ctx = saved;
  }
  __imp__sub_8280A040(ctx, base);
}
#endif

// The screen buffers are released.
REX_HOOK_RAW(sub_82739B58) {
  if (ctx.r3.u32 == kScreenBuffers && GuestU32(base, kScreenBuffers + 28) && BlurEventLogged()) {
    REXLOG_INFO("EN motion blur: screen buffers released, texture was {}",
                GuestU32(base, kBlurTexture) ? "there" : "none");
  }
  __imp__sub_82739B58(ctx, base);
}

// The screen buffers are built.
REX_HOOK_RAW(sub_82738B88) {
  const uint32_t self = ctx.r3.u32;
#ifndef __ANDROID__
  if (self == kScreenBuffers) {
    static const bool no_texture = [] {
      const char* v = std::getenv("EN_GOW2_MOTION_BLUR_TEST");
      return v && std::strcmp(v, "no-texture") == 0;
    }();
    if (no_texture) PutGuestU32(base, kBlurCopy, 0);
  }
#endif
  // Copy 0 at the start: the game skipped the texture. Copy 1 and no texture: making it failed. The texture
  // made just before it on the same path (+740, never skipped) tells a general failure from this one alone.
  const uint32_t copy_before = GuestU32(base, kBlurCopy), setting = GuestU32(base, kBlurField);
  __imp__sub_82738B88(ctx, base);
  if (self == kScreenBuffers && GuestU32(base, self + 28) && BlurEventLogged()) {
    REXLOG_INFO("EN motion blur: screen buffers {}x{} built with copy {} (after: {}), setting {}: texture {} at {:08X}, "
                "the one before it {:08X}", GuestU32(base, self + 28), GuestU32(base, self + 32), copy_before,
                GuestU32(base, kBlurCopy), setting, GuestU32(base, kBlurTexture) ? "made" : "MISSING",
                GuestU32(base, kBlurTexture), GuestU32(base, self + 740));
  }
}

// The game picks the blur version of the pass or the plain one. BlurTick alone is not enough: when the game
// swaps its settings block (sub_82363F78, split screen) the setting is the game's own until the next wait.
REX_HOOK_RAW(sub_82371830) {
  const uint32_t setting = GuestU32(base, kBlurField);
  const bool stop = setting != 0 && !BlurMayRun(base);
  if (stop) {
    PutGuestU32(base, kBlurField, 0);
    LogBlurKeptOff(base, "where the pass is picked");
  }
  __imp__sub_82371830(ctx, base);
  // Always put back: a 0 left here before BlurTick has read the game's own value would keep blur off for good.
  if (stop) PutGuestU32(base, kBlurField, setting);
}

namespace {
/** +1: a director instance was made; -1: it was terminated or destroyed. */
void CinematicEvent(uint8_t* base, const char* what, uint32_t instance, int delta) {
  bool was, now;
  {
    std::lock_guard<std::mutex> hold(g_cinematic_lock);
    was = !g_cinematic_live.empty();
    const size_t before = g_cinematic_live.size();
    if (delta > 0) {
      g_cinematic_live[instance] = 1;
    } else {
      g_cinematic_live.erase(instance);
      g_cinematic_cut.erase(instance);
      g_blur_cinematic.store(!g_cinematic_cut.empty());
      BlurTick(base);
    }
    if (g_cinematic_live.size() == before) {
      return;  // nothing changed (the track updates every frame; a Term or destructor of one not counted)
    }
    now = !g_cinematic_live.empty();
    if (was != now) {
      g_occlusion_cinematic.store(now);
    }
  }
  if (was != now) {
#ifdef REX_PERF_CINEMATIC
    rex::perf::SetCinematic(now);
#endif
  }
  if (CinematicLog()) {
    std::fprintf(stderr, "gow2 cinematic %s t=%.1f obj %08X -> %s\n", what, CinematicSeconds(), instance,
                 now ? "on" : "off");
  }
}
}  // namespace

// Only a director that HOLDS THE CAMERA is a cutscene (2026-12-03). Counting every constructed
// instance kept the state on during play on Assault's derrick ride (PC sweep of all 18 maps: map 4
// ended "on" in play with a dozen instances made by the ride's scripted Matinees; the other maps
// were off in play), which put the occlusion wait and the cutscene shader waits into play there.
// UInterpTrackDirector::UpdateTrack is sub_824B8360 (r3 the track, f1 the position, r5 the instance):
// when it cuts the camera to a cinematic view it stores the old view target at instance + 60 (four
// stores in that function); TermTrackInst reads it back and clears it. So after each update:
// instance + 60 non-zero = this director has the camera.
REX_EXTERN(__imp__sub_824B8360);
REX_HOOK_RAW(sub_824B8360) {
  const uint32_t instance = ctx.r5.u32;
  __imp__sub_824B8360(ctx, base);
  if (instance) {
    const uint32_t old_target = GuestU32(base, instance + 60);
    const bool holds = old_target != 0;
    const uint32_t view_group = GuestU32(base, instance + 40);
    const uint32_t view = view_group ? GuestU32(base, view_group + 64) : 0;
    {
      std::lock_guard<std::mutex> hold(g_cinematic_lock);
      const bool cut = holds && view != old_target;
      if (cut != (g_cinematic_cut.count(instance) != 0)) {
        if (cut) g_cinematic_cut[instance] = 1; else g_cinematic_cut.erase(instance);
        g_blur_cinematic.store(!g_cinematic_cut.empty());
        BlurTick(base);
      }
    }
    if (CinematicLog() && holds) {
      // What the director looks through (the group instance's actor, instance+40 -> +64) against the
      // view target it took the camera from: for telling a radio talk, where the player keeps walking,
      // from a cutscene (2026-12-04, not yet a rule).
      static std::unordered_map<uint32_t, uint32_t> last;
      const uint32_t group = GuestU32(base, instance + 40);
      const uint32_t target = group ? GuestU32(base, group + 64) : 0;
      std::lock_guard<std::mutex> hold(g_cinematic_lock);
      if (last[instance] != target) {
        last[instance] = target;
        std::fprintf(stderr, "gow2 cinematic view: instance %08X looks through %08X (class %08X), took the camera from "
                             "%08X (class %08X) t=%.1f\n", instance, target, target ? GuestU32(base, target) : 0,
                     old_target, GuestU32(base, old_target), CinematicSeconds());
      }
    }
    CinematicEvent(base, holds ? "director took the camera" : "director gave the camera back", instance,
                   holds ? +1 : -1);
  }
}

REX_HOOK_RAW(sub_824B8770) {
  const uint32_t self = ctx.r3.u32;
  __imp__sub_824B8770(ctx, base);
  CinematicEvent(base, "director term", self, -1);
}

REX_HOOK_RAW(sub_824AD728) {
  const uint32_t self = ctx.r3.u32;
  CinematicEvent(base, "director destroyed", self, -1);
  __imp__sub_824AD728(ctx, base);
}


// ---- Early shaders (docs/SHADER_PLAN.md M4; ported 2026-12-01 from games/gow3) ---------------
// EN_GOW2_EARLY_SHADERS=1 hands the SDK each pixel shader's microcode when UE3 creates it (at level
// load, long before the first draw) and each bound vertex shader with its pixel shader when D3D
// binds a new vertex shader copy, so their pipeline libraries (SDK 0064, 0067, 0072) are compiled
// before the first draw. Addresses from tools/match_functions.py against Gears 3 TU6, checked
// instruction by instruction (2026-12-01):
//   sub_82819608  UE3 pixel shader constructor (Gears 3 829751C0, ratio 0.84). Gears 2 inlines
//                 D3D's CreatePixelShader: r3 the shader, r4 its blob; the microcode data is at
//                 blob + BE32(blob+4), copied to physical memory; afterwards *(shader+8) is the D3D
//                 object and *(object+24) the physical copy (the same layout as Gears 3).
//                 info = blob + BE32(blob+24); (start, size) at info are the part the GPU loads
//                 (Judgment's rule, to be confirmed for Gears 2 with EN_GOW2_EARLY_SHADERS=log).
//   sub_829A9E30  D3D's bind of a new vertex shader copy (Gears 3 82B0CE28, ratio 0.97). Gears 2
//                 passes one more argument: r3 the vertex shader object, r5 the declaration, r6 the
//                 strides, r7 the pixel shader object (Gears 3: r4, r5, r6). Afterwards the stream 0
//                 block is *(vs+32) + *(entry+872), *(entry+876) bytes, entry = vs + *(vs+896)
//                 (offsets identical to Gears 3).
// EN_GOW2_EARLY_SHADERS=log also writes one line per hand-over to stderr.
REX_EXTERN(__imp__sub_82819608);
REX_EXTERN(__imp__sub_829A9E30);

namespace {

int EarlyShadersMode() {
  static const int mode = [] {
    const char* v = std::getenv("EN_GOW2_EARLY_SHADERS");
    if (!v) return 0;
    return std::strcmp(v, "log") == 0 ? 2 : (v[0] == '1' ? 1 : 0);
  }();
  return mode;
}

constexpr uint32_t kEarlyShaderBytesMax = 1u << 20;

/** Seconds since the first early-shader log line (log mode only: tells boot from level loads). */
double EarlyLogSeconds() {
  static const auto t0 = std::chrono::steady_clock::now();
  return std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
}

struct EarlyPixelShader {
  uint32_t address, bytes;
  int param_gen_register;
};
std::mutex g_early_pixel_lock;
/** D3D pixel shader object -> its loaded microcode, for the bind hook. */
std::unordered_map<uint32_t, EarlyPixelShader> g_early_pixel;

}  // namespace

REX_HOOK_RAW(sub_82819608) {
  if (!EarlyShadersMode()) {
    __imp__sub_82819608(ctx, base);
    return;
  }
  const uint32_t self = ctx.r3.u32, blob = ctx.r4.u32;
  uint32_t load_start = 0, load_bytes = 0, magic = 0;
  // The generated parameter's register, or -1: bit 18 of the info block's third word says the
  // shader has one, bits 8-15 of the fourth which register (Judgment's rule).
  int param_gen_register = -1;
  if (blob) {
    magic = GuestU32(base, blob);
    const uint32_t info = blob + GuestU32(base, blob + 24);
    load_start = GuestU32(base, info);
    load_bytes = GuestU32(base, info + 4);
    if ((GuestU32(base, info + 8) >> 18) & 1) {
      param_gen_register = static_cast<int>((GuestU32(base, info + 12) >> 8) & 0xFF);
    }
  }
  __imp__sub_82819608(ctx, base);
#ifdef REX_PERF_EARLY_SHADERS
  const uint32_t object = self ? GuestU32(base, self + 8) : 0;
  const uint32_t physical = object ? GuestU32(base, object + 24) : 0;
  if (EarlyShadersMode() == 2) {
    std::fprintf(stderr, "gow2 early PS t=%.1f blob %08X magic %08X object %08X physical %08X start %u dwords %u pg %d\n",
                 EarlyLogSeconds(), blob, magic, object, physical, load_start, load_bytes / 4,
                 param_gen_register);
  }
  if (!physical || !load_bytes || load_bytes >= kEarlyShaderBytesMax ||
      load_start >= kEarlyShaderBytesMax) {
    return;
  }
  {
    std::lock_guard<std::mutex> hold(g_early_pixel_lock);
    g_early_pixel[object] = {physical + load_start, load_bytes, param_gen_register};
  }
#if REX_PERF_EARLY_SHADERS >= 2
  rex::perf::EarlyPixelShaderPush(
      reinterpret_cast<const uint32_t*>(base + physical + load_start), load_bytes / 4,
      param_gen_register);
#else
  rex::perf::EarlyShaderPush(true, reinterpret_cast<const uint32_t*>(base + physical + load_start),
                             load_bytes / 4);
#endif
#else
  (void)self, (void)load_start, (void)load_bytes, (void)magic;
#endif
}

REX_HOOK_RAW(sub_829A9E30) {
  const uint32_t vs = ctx.r3.u32, ps = ctx.r7.u32;
  __imp__sub_829A9E30(ctx, base);
#ifdef REX_PERF_EARLY_SHADERS
  if (!EarlyShadersMode() || !vs) {
    return;
  }
  const uint32_t entry = vs + GuestU32(base, vs + 896);
  const uint32_t block = GuestU32(base, vs + 32) + GuestU32(base, entry + 872);
  const uint32_t block_bytes = GuestU32(base, entry + 876);
  if (!block || !block_bytes || block_bytes >= kEarlyShaderBytesMax) {
    return;
  }
  EarlyPixelShader pixel{0, 0, -1};
  if (ps) {
    std::lock_guard<std::mutex> hold(g_early_pixel_lock);
    auto it = g_early_pixel.find(ps);
    if (it != g_early_pixel.end()) {
      pixel = it->second;
    }
  }
#if REX_PERF_EARLY_SHADERS >= 2
  rex::perf::EarlyShaderPairWithParamGen(
      reinterpret_cast<const uint32_t*>(base + block), block_bytes / 4,
      pixel.address ? reinterpret_cast<const uint32_t*>(base + pixel.address) : nullptr,
      pixel.address ? pixel.bytes / 4 : 0, pixel.param_gen_register);
#else
  rex::perf::EarlyShaderPair(
      reinterpret_cast<const uint32_t*>(base + block), block_bytes / 4,
      pixel.address ? reinterpret_cast<const uint32_t*>(base + pixel.address) : nullptr,
      pixel.address ? pixel.bytes / 4 : 0);
#endif
  if (EarlyShadersMode() == 2) {
    std::fprintf(stderr, "gow2 early VS t=%.1f object %08X at %08X dwords %u with PS object %08X%s\n",
                 EarlyLogSeconds(), vs, block, block_bytes / 4, ps, pixel.address ? "" : " (PS not known)");
  }
#else
  (void)vs, (void)ps;
#endif
}
