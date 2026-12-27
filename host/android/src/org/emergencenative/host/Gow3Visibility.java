// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.host;

import java.util.List;

/** Policy for the two Gears 3 primitive readers. The independent shadow reader stays on its own path. */
public final class Gow3Visibility {
    public static final String EXTRA = "en.gow3_visibility";
    public static final String BALANCED = "balanced", FAST = "fast", STABLE = "stable";
    private Gow3Visibility() {}

    public static String mode(String value) {
        if (FAST.equals(value) || STABLE.equals(value)) return value;
        return BALANCED;
    }

    public static String next(String value) {
        return BALANCED.equals(value) ? FAST : FAST.equals(value) ? STABLE : BALANCED;
    }

    static void apply(List<String> args, String value) {
        String mode = mode(value);
        if (STABLE.equals(mode)) {
            args.add("--en.env=EN_GOW3_OCCLUSION_PRIMS=visible");
            return;
        }
        // SDK 0091. Do not intermittently draw the whole scene to probe FPS (auto mode).
        // Keep the previous visible result for a short camera turn. On re-entry after a gap
        // discard the pre-turn result until a new one arrives. No blocking GPU reads.
        args.add("--en.env=EN_GOW3_OCCLUSION=object");
        args.add("--en.env=EN_GOW3_OCCLUSION_PRIMS=object");
        boolean fast = FAST.equals(mode);
        args.add("--en.env=EN_GOW3_OCCLUSION_HOLD_MS=" + (fast ? 350 : 3000));
        // 120 ms covers a gap of about four frames at 30 FPS. A 450 ms gap missed short turns.
        args.add("--en.env=EN_GOW3_OCCLUSION_RETURN_MS=" + (fast ? 450 : 120));
        // SDK 0126: expand only the visibility bounds, never the rendered mesh or the framebuffer.
        if (!fast) args.add("--en.env=EN_OCCLUSION_BOX_SCALE=110");
        args.add("--en.env=EN_GOW3_OCCLUSION_CUTSCENES=visible");
        args.add("--en.env=EN_GOW3_OCCLUSION_WAIT_US=0");
    }
}
