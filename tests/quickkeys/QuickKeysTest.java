package org.emergencenative.host;

import java.util.ArrayList;
import java.util.List;
import static org.emergencenative.host.QuickBinds.*;

/** The quick keys' bindings and their rules, on a PC: tools/check_quick_keys.py. */
public final class QuickKeysTest {
    static int checks;
    static void eq(Object want, Object got, String what) {
        checks++;
        if (!String.valueOf(want).equals(String.valueOf(got))) throw new AssertionError(what + ": wanted " + want + ", got " + got);
    }

    /** A game and a clock: writes down what reaches the game and every step. */
    static final class Rig implements QuickChord.Host<String> {
        final List<String> log = new ArrayList<>();
        final long[] due = {-1, -1, -1};
        long now;
        final QuickChord<String> c;
        Rig(QuickBinds b) { c = new QuickChord<>(b, this); }
        @Override public void send(String e, boolean down) { log.add((down ? "+" : "-") + e); }
        @Override public void step(int role) { log.add("step" + role); }
        @Override public void after(int what, long ms) { due[what] = now + ms; }
        @Override public void cancel(int what) { due[what] = -1; }
        void wait(int ms) {
            long end = now + ms;
            while (true) {
                int next = -1;
                for (int i = 0; i < 3; i++) if (due[i] >= 0 && due[i] <= end && (next < 0 || due[i] < due[next])) next = i;
                if (next < 0) break;
                now = due[next]; due[next] = -1;
                c.later(next);
            }
            now = end;
        }
        Rig down(int id) { if (!c.key("k" + id, id, true, 0)) log.add("+k" + id); return this; }
        Rig again(int id) { if (!c.key("k" + id, id, true, 1)) log.add("again" + id); return this; }
        Rig up(int id) { if (!c.key("k" + id, id, false, 0)) log.add("-k" + id); return this; }
        /** One pad event: values as QuickBinds.pushed takes them. True when the game sees it. */
        boolean pad(float... v) { return !c.motion(pushed(c.pushed(), v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7])); }
        String log() { String s = String.join(" ", log); log.clear(); return s; }
    }
    static final float[] REST = new float[8];
    static float[] v(int at, float x) { float[] f = new float[8]; f[at] = x; return f; }
    static final int RY = 3, HAT_Y = 5, RTRIG = 7;

    public static void main(String[] a) {
        binds(); reading(); standardKeys(); order(); padPushes(); paddles(); away();
        System.out.println("Quick keys: " + checks + " checks passed.");
    }

    static void binds() {
        QuickBinds d = standard();
        eq("1:k109,p4,p5,k103,k102", d, "standard as text");
        eq(true, parse(d.toString()).isStandard(), "round trip");
        String own = "1:s705,k19,k20,k105,k188";
        eq(own, parse(own), "own round trip");
        for (String bad : new String[]{null, "", "1:", "2:k109,p4,p5,k103,k102", "1:k109,p4,p5,k103", "1:k109,p4,p5,k103,k102,k96",
                "1:k109,p4,p5,k103,", "1:k109,p4,p5,k103,x", "1:k109,p4,p5,k103,k", "1:k109,p4,p5,k103,k103", "1:p4,k109,p5,k103,k102",
                "1:k19,p4,p5,k103,k102", "1:k104,p4,p5,k103,k102", "1:k109,p4,p5,k103,k4", "1:k110,p4,p5,k103,k102", "1:k109,p4,p8,k103,k102",
                "1:k109,p4,p5,k103,k-5", "1:k109,p4,p5,k103,s0", "1:k109,p4,p5,k103,k99999999999", "1:k109,p4,p5,k103,k70000"})
            eq(true, parse(bad).isStandard(), "falls back: " + bad);
        eq("1:k109,p4,p5,k102,k103", d.with(VOLUME_UP, LB), "swap of two");
        eq("1:k103,p4,p5,k109,k102", d.with(HOLD, RB), "swap with the held key");
        eq(null, d.with(BRIGHT_UP, SELECT), "the held key cannot become a stick");
        eq(d, d.with(VOLUME_UP, RB), "same input again changes nothing");
        for (int id : new int[]{0, 3, 4, 24, 25, 26, 110, 111, 187}) { eq(null, d.with(VOLUME_UP, id), "never: " + id); eq(null, d.with(HOLD, id), "never held: " + id); }
        for (int id : new int[]{RS_UP, LS_LEFT, DPAD_UP, LT, RT}) eq(null, d.with(HOLD, id), "not as the held key: " + id);
        eq("1:s705,p4,p5,k103,k102", d.with(HOLD, SCAN + 705), "a paddle without a name");
        for (int i = 0; i < BITS; i++) eq(i, bit(fromBit(i)), "bit " + i);
    }

    static void reading() {
        eq(SCAN + 705, fromKey(0, 705), "scan code");
        eq(188, fromKey(188, 705), "a name wins over the scan code");
        eq(0, fromKey(0, 0), "nothing");
        eq(1 << bit(RS_UP), pushed(0, 0, 0, 0, -0.9f, 0, 0, 0, 0), "stick up is negative");
        eq(0, pushed(0, 0, 0, 0, -0.5f, 0, 0, 0, 0), "half a push does not start");
        eq(1 << bit(RS_UP), pushed(1 << bit(RS_UP), 0, 0, 0, -0.5f, 0, 0, 0, 0), "but keeps going");
        eq(1 << bit(DPAD_DOWN), pushed(0, 0, 0, 0, 0, 0, 1, 0, 0), "hat down");
        eq(1 << bit(LT) | 1 << bit(LS_RIGHT), pushed(0, 1, 0, 0, 0, 0, 0, 1, 0), "two at once");
    }

    static void standardKeys() {
        Rig r = new Rig(standard());
        r.down(SELECT); r.wait(80); eq("", r.log(), "Select waits");
        r.up(SELECT); eq("+k109", r.log(), "a tap reaches the game"); r.wait(119); eq("", r.log(), "for a moment"); r.wait(1); eq("-k109", r.log(), "and ends");
        r.down(SELECT); r.again(SELECT); r.wait(300); eq("+k109", r.log(), "a hold reaches the game"); r.wait(500); eq("", r.log(), "once"); r.up(SELECT); eq("-k109", r.log(), "until let go");
        r.wait(500); eq("", r.log(), "no tap after a hold");
        r.down(SELECT).down(RB).up(RB).up(SELECT); r.wait(1000); eq("step3", r.log(), "volume up; the game sees nothing");
        r.down(SELECT).down(LB).up(LB).down(LB).up(LB).up(SELECT); r.wait(1000); eq("step4 step4", r.log(), "volume down twice");
        r.down(RB).again(RB).up(RB).down(96).up(96); eq("+k103 again103 -k103 +k96 -k96", r.log(), "without Select the keys are the game's");
        r.down(SELECT).down(96).up(96); eq("+k96 -k96", r.log(), "other keys pass while Select is held"); r.up(SELECT); r.wait(200); r.log();
        r.down(SELECT); r.down(RB); eq("step3", r.log(), "press"); r.again(RB); r.wait(399); eq("", r.log(), "Android's own repeats do not step");
        r.wait(1); eq("step3", r.log(), "held: again after 400 ms"); r.wait(440); eq("step3 step3", r.log(), "then every 220 ms");
        r.up(RB); r.wait(1000); eq("", r.log(), "let go: stops"); r.up(SELECT); r.wait(200); eq("", r.log(), "no late Select");
        r.down(SELECT); r.wait(300); r.down(RB).up(RB).up(SELECT); eq("+k109 step3 -k109", r.log(), "a quick key after the hold reached the game");
        r.down(SELECT).up(SELECT).down(SELECT); eq("+k109 -k109", r.log(), "two quick taps stay two"); r.up(SELECT); r.wait(200); eq("+k109 -k109", r.log(), "second tap");
    }

    static void order() {
        Rig r = new Rig(standard());
        r.down(SELECT).down(RB).up(SELECT).again(RB); r.wait(2000); r.up(RB); r.wait(1000);
        eq("step3", r.log(), "Select let go first: the bumper's release is ours, and it stops stepping");
        r.down(RB).down(SELECT).again(RB); r.wait(10); r.up(RB); eq("+k103 again103 -k103", r.log(), "a bumper pressed before Select stays the game's");
        r.up(SELECT); r.wait(200); eq("+k109 -k109", r.log(), "and Select was a tap");
        r.up(RB); eq("-k103", r.log(), "a stray release passes");
    }

    static void padPushes() {
        Rig r = new Rig(standard());
        eq(true, r.pad(v(RY, -1)), "the camera is the game's"); eq(true, r.pad(REST), "rest");
        r.down(SELECT); eq(false, r.pad(v(RY, -1)), "held back"); eq("step1", r.log(), "brighter"); r.wait(440); eq("step1 step1", r.log(), "keeps going, also with the stick still");
        eq(false, r.pad(v(RY, 1)), "held back"); eq("step2", r.log(), "darker");
        r.up(SELECT); eq(1 << bit(RS_DOWN), r.c.ourPushes(), "the stick is still ours"); eq(true, r.pad(v(RY, 0.8f)), "the event goes on, the caller rests the stick");
        eq(1 << bit(RS_DOWN), r.c.ourPushes(), "still"); r.pad(REST); eq(0, r.c.ourPushes(), "until it is back"); r.wait(1000); eq("", r.log(), "nothing late");

        r = new Rig(parse("1:k109,k19,k20,k105,k104"));   // the D-pad and the triggers
        r.down(SELECT); r.pad(v(HAT_Y, -1)); r.pad(REST); eq("step1", r.log(), "D-pad as a hat");
        r.down(DPAD_UP).up(DPAD_UP); eq("step1", r.log(), "D-pad as keys");
        r.down(RT); r.pad(v(RTRIG, 1)); r.up(RT); r.pad(v(RTRIG, 0.3f)); r.pad(REST); eq("step3", r.log(), "trigger as key and axis: once");
        r.pad(v(RTRIG, 1)); r.down(RT); r.up(SELECT); eq("step3", r.log(), "the axis first: once");
        eq(1 << bit(RT), r.c.ourPushes(), "ours after Select"); r.up(RT); eq("", r.log(), "its key too"); eq(1 << bit(RT), r.c.ourPushes(), "axis still out"); r.pad(REST);
        eq(0, r.c.ourPushes(), "back at rest"); r.down(RT).up(RT); eq("+k105 -k105", r.log(), "then the trigger is the game's again");
        r.pad(v(RTRIG, 1)); r.down(SELECT); r.pad(v(RTRIG, 0.9f)); eq("", r.log(), "a trigger already pulled does not step"); eq(0, r.c.ourPushes(), "and stays the game's");
    }

    static void paddles() {
        Rig r = new Rig(parse("1:s705,s706,s707,k188,k189"));
        r.down(SCAN + 705).down(SCAN + 706).up(SCAN + 706).down(188).up(188).up(SCAN + 705); r.wait(500);
        eq("step1 step3", r.log(), "paddles only");
        r.down(SCAN + 705).up(SCAN + 705); r.wait(200); eq("+k66241 -k66241", r.log(), "an unused paddle's own tap is passed on, harmless");
        r.down(SELECT).up(SELECT).down(RB).up(RB); eq("+k109 -k109 +k103 -k103", r.log(), "Select and the bumpers are plain keys then");
    }

    static void away() {
        Rig r = new Rig(standard());
        r.down(SELECT); r.wait(300); r.log(); r.c.reset(); eq("-k109", r.log(), "Select does not stay down");
        r.wait(1000); r.up(SELECT); r.wait(1000); eq("", r.log(), "nothing late");
        r.down(SELECT).down(RB); r.log(); r.c.reset(); r.wait(2000); eq("", r.log(), "steps stop"); eq(0, r.c.ourPushes(), "nothing ours"); eq(false, r.c.held(), "not held");
        r.down(SELECT).up(SELECT); r.log(); r.c.reset(); eq("-k109", r.log(), "a tap under way ends");
        r.down(RB).up(RB); eq("+k103 -k103", r.log(), "and the bumper is the game's");
    }
}