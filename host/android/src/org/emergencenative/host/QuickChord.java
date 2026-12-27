// Emergence Native - the game host. GPL-3.0-only.

package org.emergencenative.host;

/**
 * The quick keys while a game runs: which presses are ours and which are the game's. The held key is kept from the
 * game while it is down; let go without a quick key, the game gets the press then (a tap still works, a moment later).
 * The game polls the pad once a frame and the input layer keeps no latch, so a passed-on tap is held down for TAP_MS;
 * a hold with no quick key reaches the game after HOLD_MS ("press Select to begin wave", hold Back for the scoreboard).
 *
 * A quick key's press belongs to us until it is let go, also when the held key is let go first: the game sees neither
 * half. One that was already down when the held key was pressed stays the game's, both halves.
 *
 * No Android classes: the clock and the game are behind Host, so tests/quickkeys can run it on a PC. E is a key event.
 */
final class QuickChord<E> {
    static final long TAP_MS = 120, HOLD_MS = 300, REPEAT_MS = 220, KEY_REPEAT_AFTER_MS = 400;
    /** The three things that happen later: the hold reaches the game, a tap ends, a held quick key steps again. */
    static final int HOLD = 0, TAP = 1, REPEAT = 2;

    interface Host<E> {
        /** Give the held key to the game: this event, as a press or a release. */
        void send(E event, boolean down);
        /** One step of the volume or brightness: a role of QuickBinds. */
        void step(int role);
        void after(int what, long ms);
        void cancel(int what);
    }

    private final Host<E> host;
    private final QuickBinds binds;
    private boolean held, chord, passed;
    private E down, tapUp;
    private final boolean[] keyOn = new boolean[QuickBinds.ROLES], axisOn = new boolean[QuickBinds.ROLES], ours = new boolean[QuickBinds.ROLES];
    private int pushed, repeating;

    QuickChord(QuickBinds binds, Host<E> host) { this.binds = binds; this.host = host; }

    boolean held() { return held; }
    int pushed() { return pushed; }

    /** A key: true when the game must not see it. */
    boolean key(E event, int id, boolean isDown, int repeat) {
        int role = binds.role(id);
        if (role < 0) return false;
        if (role == QuickBinds.HOLD) { if (!isDown) letGo(event); else if (repeat == 0) hold(event); return true; }
        if (!isDown) {
            if (!keyOn[role]) return false;
            keyOn[role] = false;
            released(role);
            return true;
        }
        if (repeat > 0) return keyOn[role];
        if (!held && !ours[role]) return false;
        keyOn[role] = true;
        press(role, KEY_REPEAT_AFTER_MS);
        return true;
    }

    /** What the sticks, D-pad and triggers are doing (QuickBinds.pushed): true when the game must not see the event at all. */
    boolean motion(int now) {
        for (int role = 1; role < QuickBinds.ROLES; role++) {
            int bit = QuickBinds.bit(binds.get(role));
            if (bit < 0) continue;
            boolean on = (now & 1 << bit) != 0, was = (pushed & 1 << bit) != 0;
            if (on && !was && (held || ours[role])) { axisOn[role] = true; press(role, REPEAT_MS); }
            else if (!on && axisOn[role]) { axisOn[role] = false; released(role); }
        }
        pushed = now;
        return held;
    }

    /** The pushes that are still ours after the held key was let go: the game must see them at rest. */
    int ourPushes() {
        int bits = 0;
        for (int role = 1; role < QuickBinds.ROLES; role++) {
            int bit = ours[role] ? QuickBinds.bit(binds.get(role)) : -1;
            if (bit >= 0) bits |= 1 << bit;
        }
        return bits;
    }

    void later(int what) {
        if (what == HOLD) {
            if (held && !chord && !passed && down != null) { host.send(down, true); passed = true; }
        } else if (what == TAP) {
            E up = tapUp;
            tapUp = null;
            if (up != null) host.send(up, false);
        } else if (held && repeating > 0 && ours[repeating]) {
            host.step(repeating);
            host.after(REPEAT, REPEAT_MS);
        }
    }

    /** The player is away (pause, another window): nothing of ours stays down, here or in the game. */
    void reset() {
        host.cancel(HOLD);
        flushTap();
        stopRepeat();
        if (passed && down != null) host.send(down, false);
        held = chord = passed = false;
        down = null;
        for (int i = 0; i < QuickBinds.ROLES; i++) keyOn[i] = axisOn[i] = ours[i] = false;
        pushed = 0;
    }

    private void hold(E event) {
        flushTap();
        held = true; chord = false; passed = false; down = event;
        host.cancel(HOLD);
        host.after(HOLD, HOLD_MS);
    }

    private void letGo(E event) {
        held = false;
        host.cancel(HOLD);
        stopRepeat();
        if (passed) host.send(event, false);
        else if (!chord && down != null) {
            host.send(down, true);
            tapUp = event;
            host.after(TAP, TAP_MS);
        }
        passed = false;
        down = null;
    }

    private void press(int role, long again) {
        if (ours[role]) return;   // a trigger that is both a key and an axis counts once
        ours[role] = true;
        chord = true;
        host.step(role);
        repeating = role;
        host.cancel(REPEAT);
        host.after(REPEAT, again);
    }

    private void released(int role) {
        if (keyOn[role] || axisOn[role]) return;
        ours[role] = false;
        if (repeating == role) stopRepeat();
    }

    private void stopRepeat() { repeating = 0; host.cancel(REPEAT); }

    private void flushTap() { host.cancel(TAP); later(TAP); }
}