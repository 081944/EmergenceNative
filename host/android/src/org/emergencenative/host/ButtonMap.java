// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.host;

/** A permutation keeps every game button reachable. LT and RT follow the ten original keys. */
public final class ButtonMap {
    public static final String EXTRA = "en.button_map";
    private static final int[] CODES = {96, 97, 99, 100, 102, 103, 106, 107, 108, 109, 104, 105};
    private static final String[] NAMES = {"A", "B", "X", "Y", "LB", "RB", "L3", "R3", "Start", "Select", "LT", "RT"};
    public static final int SIZE = CODES.length;
    private static final String DEFAULT = "0123456789ab";
    private String order = DEFAULT;

    public ButtonMap(String value) {
        if (value != null && value.length() == 10) value += "ab";
        if (value == null || value.length() != SIZE) return;
        for (int i = 0; i < SIZE; i++) if (value.indexOf(DEFAULT.charAt(i)) < 0) return;
        order = value;
    }

    public static String name(int i) { return NAMES[i]; }
    public int target(int i) { return DEFAULT.indexOf(order.charAt(i)); }
    public int translate(int code) {
        for (int i = 0; i < SIZE; i++) if (CODES[i] == code) return CODES[target(i)];
        return code;
    }

    public void assign(int physical, int logical) {
        char[] next = order.toCharArray();
        char wanted = DEFAULT.charAt(logical);
        next[order.indexOf(wanted)] = next[physical];
        next[physical] = wanted;
        order = new String(next);
    }

    @Override public String toString() { return order; }
}
