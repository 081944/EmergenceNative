// Emergence Native - the game host. GPL-3.0-only.

package org.emergencenative.host;

/**
 * Which buttons the quick keys are on (owner, 2026-12-26: "we should allow for rebinding ... We should allow them to
 * use backpaddles if they have them"): the key that is held, and the four that go with it. Shared by the launcher,
 * which lets the player choose them, and the game, which listens for them. No Android classes, so it is tested on a PC
 * (tests/quickkeys).
 *
 * An input is one number: an Android key code; SCAN + the scan code for a button Android has no name for (many back
 * paddles); or PUSH + 0..7 for a stick pushed one way. The D-pad and the triggers reach an app as keys on some pads and
 * as axes on others: both count as the same input, the key code.
 */
public final class QuickBinds {
    /** The launch extra, and the launcher's setting: "1:" and the five inputs. Missing or unreadable: the standard keys. */
    public static final String EXTRA = "en.quick_keys";

    public static final int HOLD = 0, BRIGHT_UP = 1, BRIGHT_DOWN = 2, VOLUME_UP = 3, VOLUME_DOWN = 4, ROLES = 5;

    public static final int SCAN = 0x10000, PUSH = 0x20000;
    public static final int LS_UP = PUSH, LS_DOWN = PUSH + 1, LS_LEFT = PUSH + 2, LS_RIGHT = PUSH + 3,
            RS_UP = PUSH + 4, RS_DOWN = PUSH + 5, RS_LEFT = PUSH + 6, RS_RIGHT = PUSH + 7;

    // Android's key codes (android.view.KeyEvent), as numbers.
    public static final int DPAD_UP = 19, DPAD_DOWN = 20, DPAD_LEFT = 21, DPAD_RIGHT = 22, A = 96, B = 97, X = 99, Y = 100,
            LB = 102, RB = 103, LT = 104, RT = 105, SELECT = 109;
    private static final int KEY_HOME = 3, KEY_BACK = 4, KEY_VOLUME_UP = 24, KEY_VOLUME_DOWN = 25, KEY_POWER = 26,
            KEY_ESCAPE = 111, KEY_GUIDE = 110, KEY_VOLUME_MUTE = 164, KEY_APP_SWITCH = 187, KEY_SLEEP = 223, KEY_WAKEUP = 224;

    private static final int[] STANDARD = {SELECT, RS_UP, RS_DOWN, RB, LB};

    private final int[] ids;
    private QuickBinds(int[] ids) { this.ids = ids; }

    public static QuickBinds standard() { return new QuickBinds(STANDARD.clone()); }
    public boolean isStandard() { return java.util.Arrays.equals(ids, STANDARD); }
    public int get(int role) { return ids[role]; }

    /** The role this input has, or -1. */
    public int role(int id) {
        for (int i = 0; i < ROLES; i++) if (ids[i] == id) return i;
        return -1;
    }

    // ---- as text ----

    @Override public String toString() {
        StringBuilder s = new StringBuilder("1:");
        for (int i = 0; i < ROLES; i++) {
            if (i > 0) s.append(',');
            int id = ids[i];
            if (id >= PUSH) s.append('p').append(id - PUSH);
            else if (id >= SCAN) s.append('s').append(id - SCAN);
            else s.append('k').append(id);
        }
        return s.toString();
    }

    public static QuickBinds parse(String text) {
        if (text == null || !text.startsWith("1:")) return standard();
        String[] parts = text.substring(2).split(",", -1);
        if (parts.length != ROLES) return standard();
        int[] ids = new int[ROLES];
        for (int i = 0; i < ROLES; i++) {
            String p = parts[i];
            int n;
            try { n = Integer.parseInt(p.substring(1)); } catch (RuntimeException e) { return standard(); }
            char kind = p.charAt(0);
            if (kind == 'k' && n > 0 && n < SCAN) ids[i] = n;
            else if (kind == 's' && n > 0 && n < SCAN) ids[i] = SCAN + n;
            else if (kind == 'p' && n >= 0 && n < 8) ids[i] = PUSH + n;
            else return standard();
            if (!allowed(i, ids[i])) return standard();
            for (int j = 0; j < i; j++) if (ids[j] == ids[i]) return standard();
        }
        return new QuickBinds(ids);
    }

    // ---- choosing ----

    /** Home, Back, power and the device's own volume keys are never quick keys. */
    public static boolean reserved(int id) {
        switch (id) {
            case 0: case KEY_HOME: case KEY_BACK: case KEY_VOLUME_UP: case KEY_VOLUME_DOWN: case KEY_POWER: case KEY_ESCAPE:
            case KEY_GUIDE: case KEY_VOLUME_MUTE: case KEY_APP_SWITCH: case KEY_SLEEP: case KEY_WAKEUP: return true;
            default: return false;
        }
    }

    /** The held key is a button: a stick, the D-pad or a trigger can reach the game as an axis, which cannot be held back alone. */
    public static boolean allowed(int role, int id) {
        if (id <= 0 || reserved(id)) return false;
        return role != HOLD || bit(id) < 0;
    }

    /**
     * The bindings with this input in this role. An input already in use changes places with the one it replaces; null
     * when it cannot (the held key would have to become a stick, the D-pad or a trigger).
     */
    public QuickBinds with(int role, int id) {
        if (!allowed(role, id)) return null;
        int other = role(id);
        int[] n = ids.clone();
        if (other >= 0 && other != role) {
            if (!allowed(other, ids[role])) return null;
            n[other] = ids[role];
        }
        n[role] = id;
        return new QuickBinds(n);
    }

    // ---- reading a pad ----

    /** The input a key event stands for; 0 for none. */
    public static int fromKey(int keyCode, int scanCode) {
        return keyCode > 0 ? keyCode : scanCode > 0 && scanCode < SCAN ? SCAN + scanCode : 0;
    }

    /** What can be pushed, one bit each: the left stick's four ways, the right stick's, the D-pad's, then the two triggers. */
    public static final int BITS = 14;
    private static final int[] PUSHED = {LS_UP, LS_DOWN, LS_LEFT, LS_RIGHT, RS_UP, RS_DOWN, RS_LEFT, RS_RIGHT,
            DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT, LT, RT};

    public static int bit(int id) {
        for (int i = 0; i < BITS; i++) if (PUSHED[i] == id) return i;
        return -1;
    }
    public static int fromBit(int bit) { return PUSHED[bit]; }

    /**
     * What is pushed now, given what was: a push starts well out and ends near rest, so a stick or trigger held about
     * half-way does not flutter. Up and left are negative, triggers run from 0 to 1.
     */
    public static int pushed(int was, float lx, float ly, float rx, float ry, float hatX, float hatY, float lt, float rt) {
        float[] v = {-ly, ly, -lx, lx, -ry, ry, -rx, rx, -hatY, hatY, -hatX, hatX, lt, rt};
        int now = 0;
        for (int i = 0; i < BITS; i++) {
            float on = i < 8 ? 0.6f : 0.5f, off = i < 8 ? 0.25f : 0.1f;
            if (v[i] > ((was & 1 << i) != 0 ? off : on)) now |= 1 << i;
        }
        return now;
    }
}