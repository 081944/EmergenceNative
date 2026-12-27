// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.host;

import java.util.ArrayList;
import java.util.List;

public final class Gow3VisibilityTest {
    private static void expect(List<String> args, String value) {
        if (!args.contains("--en.env=EN_GOW3_OCCLUSION_" + value)) throw new AssertionError(args);
    }

    public static void main(String[] unused) {
        String mode = Gow3Visibility.mode(null);
        for (int hold : new int[]{3000, 350, 0}) {
            List<String> args = new ArrayList<>();
            Gow3Visibility.apply(args, mode);
            if (hold == 0) {
                expect(args, "PRIMS=visible");
                if (args.size() != 1) throw new AssertionError(args);
            } else {
                expect(args, "PRIMS=object");
                expect(args, "HOLD_MS=" + hold);
                expect(args, "RETURN_MS=" + (hold == 3000 ? 120 : 450));
                if (args.contains("--en.env=EN_OCCLUSION_BOX_SCALE=110") != (hold == 3000))
                    throw new AssertionError(args);
                expect(args, "CUTSCENES=visible");
                expect(args, "WAIT_US=0");
            }
            mode = Gow3Visibility.next(mode);
        }
        if (!mode.equals(Gow3Visibility.BALANCED) || !mode.equals(Gow3Visibility.mode("invalid")))
            throw new AssertionError(mode);
        System.out.println("GOW3 visibility modes and fallback passed");
    }
}
