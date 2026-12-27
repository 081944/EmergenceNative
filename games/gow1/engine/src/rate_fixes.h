// Gears of War (TU5): three effects that count frames, corrected at a 40 or 60 fps cap.
// Emergence Native, GPL-3.0-only. Used by perf_hooks.cpp; tested by tools/gow1-diag/rate_fixes_test.py.
//
// The console game always ran at 30, and three of its script functions step once per frame:
//   WarHUD.DrawAHitLocator                    the red hit-direction marker loses 0.05 per drawn frame
//   WarInventoryManager.UpdatePlayerAccuracy  the aim penalty for turning is the angle per frame / 1024
//   BloodPool.Tick                            a blood pool grows by its ini value, 0.003, per frame
// The number each one uses sits in the function's bytecode (or, for the blood, is read from a property
// there), close to a call of a native function. The hooks on those natives pass the script's code
// pointer (just after the call's function reference); each function below checks the bytes around it
// against that one script function and, only when they all match, writes the number for this frame:
// scale = frame time x 30, never above 1, so a frame of 33 ms or more behaves as on the console.
//
// Script bytecode: 1C final call, 1D int constant, 1E float constant, 01 instance variable, 21 name,
// 16 end of parameters, B8 "+=" and B9 "-=" on floats, AC "/" on floats, F6 clamp, 0F let. Numbers
// are big-endian. The checks run from the bytes next to the pointer outwards, so a different function
// is turned down before anything outside it is read.
#pragma once

#include <cstdint>
#include <cstring>

namespace gow1_rate {

inline uint32_t Read32(const uint8_t* p) {
  return uint32_t{p[0]} << 24 | uint32_t{p[1]} << 16 | uint32_t{p[2]} << 8 | p[3];
}

inline void Write32(uint8_t* p, uint32_t value) {
  p[0] = static_cast<uint8_t>(value >> 24);
  p[1] = static_cast<uint8_t>(value >> 16);
  p[2] = static_cast<uint8_t>(value >> 8);
  p[3] = static_cast<uint8_t>(value);
}

inline void WriteFloat(uint8_t* p, float value) {
  uint32_t bits;
  std::memcpy(&bits, &value, sizeof(bits));
  Write32(p, bits);
}

/** The step for one frame: its length against 1/30 s. At any other cap than 40 or 60 it is always 1. */
inline float Scale(int cap, double frame_seconds) {
  if ((cap != 40 && cap != 60) || !(frame_seconds > 0)) return 1.0f;
  const double scale = frame_seconds * 30.0;
  return static_cast<float>(scale > 1.0 ? 1.0 : scale < 0.25 ? 0.25 : scale);
}

/** code: at entry of SetVectorParameterValue. True when it was DrawAHitLocator's first call. */
inline bool HitMarker(uint8_t* code, float scale) {
  // Between the call and the constant: the parameters end in MakeLinearColor(angle, 0, 0, 1), then "-=".
  static constexpr uint8_t kColourEnd[] = {0x1E, 0, 0, 0, 0, 0x1E, 0, 0, 0, 0, 0x1E, 0x3F, 0x80, 0, 0, 0x16, 0x16, 0xB9, 0x35};
  if (code[-5] != 0x1C || code[0] != 0x21 || code[9] != 0x1C || code[0x0E] != 0x35) return false;
  if (std::memcmp(code + 0x1E, kColourEnd, sizeof(kColourEnd)) != 0) return false;
  if (code[0x40] != 0x1E || code[0x45] != 0x16) return false;
  WriteFloat(code + 0x41, 0.05f * scale);
  return true;
}

/** code: at entry of FInterpTo. True when it was UpdatePlayerAccuracy's; the number counts from its next frame. */
inline bool TurnPenalty(uint8_t* code, float scale) {
  // Before the call, "Accuracy = clamp(": 0F 01 <property> F6 1C <function>.
  if (code[-5] != 0x1C || code[-6] != 0xF6 || code[-11] != 0x01 || code[-12] != 0x0F || code[-13] != 0x16) return false;
  // Further back, "ratio = RSize(turned) / float(1024); inaccuracy += ...".
  if (code[-0x5A] != 0xB8 || code[-0x5B] != 0x16 || code[-0x60] != 0x1D || code[-0x61] != 0x3F || code[-0x62] != 0x38 ||
      code[-0x63] != 0x16 || code[-0x6D] != 0x1C || code[-0x6E] != 0xAC) {
    return false;
  }
  // The angle per frame is divided by it, so a shorter frame needs a smaller divisor.
  Write32(code - 0x5F, static_cast<uint32_t>(1024.0f * scale + 0.5f));
  return true;
}

/** code: at entry of SetScalarParameterValue. True when it was BloodPool.Tick's; counts from its next frame. */
inline bool BloodPool(uint8_t* code, float scale) {
  // The call's value is the property that "+=" has just changed: both must name the same one.
  if (code[-5] != 0x1C || code[0] != 0x21 || code[9] != 0x01 || code[0x0E] != 0x16) return false;
  if (code[-0x0D] != 0x01 || code[-0x0E] != 0x19 || code[-0x0F] != 0x16 || code[-0x19] != 0x01 || code[-0x1A] != 0xB8 ||
      std::memcmp(code + 0x0A, code - 0x18, 4) != 0) {
    return false;
  }
  // The amount is read from a property; a float constant takes the same five bytes.
  uint8_t* amount = code - 0x14;
  if (amount[0] != 0x01 && amount[0] != 0x1E) return false;
  WriteFloat(amount + 1, 0.003f * scale);
  amount[0] = 0x1E;
  return true;
}

}  // namespace gow1_rate
