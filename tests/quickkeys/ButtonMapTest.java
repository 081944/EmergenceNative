// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.host;

public final class ButtonMapTest {
    private static final int[] KEYS = {96, 97, 99, 100, 102, 103, 106, 107, 108, 109, 104, 105};

    public static void main(String[] args) {
        for (String broken : new String[]{null, "", "0012345678", "012345678a", "01234567890"}) {
            ButtonMap map = new ButtonMap(broken);
            for (int key : KEYS) if (map.translate(key) != key) throw new AssertionError("invalid fallback");
        }
        ButtonMap migrated = new ButtonMap("1023456789");
        if (migrated.translate(96) != 97 || migrated.translate(104) != 104 || migrated.translate(105) != 105)
            throw new AssertionError("migration");
        ButtonMap map = new ButtonMap(null);
        for (int source = 0; source < KEYS.length; source++) {
            for (int dest = 0; dest < KEYS.length; dest++) {
                map.assign(source, dest);
                map = new ButtonMap(map.toString());
                if (map.translate(KEYS[source]) != KEYS[dest]) throw new AssertionError("assignment");
                boolean[] seen = new boolean[KEYS.length];
                for (int i = 0; i < KEYS.length; i++) {
                    int j = map.target(i);
                    if (seen[j] || map.translate(KEYS[i]) != KEYS[j]) throw new AssertionError("permutation");
                    seen[j] = true;
                }
                for (int key : new int[]{4, 19, 20, 21, 22, 110, 111}) {
                    if (map.translate(key) != key) throw new AssertionError("reserved key");
                }
            }
        }
        System.out.println("ButtonMap: 144 assignments and persistence checks passed");
    }
}
