// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.frontend;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.emergencenative.host.QuickBinds;

/**
 * The quick keys as the pad's own buttons, for the walkthrough (owner, 2026-12-09: "a quick step in the walkthrough
 * that explains the quick keys (volume, brightness)"): hold Select, then the right stick for brightness or the
 * bumpers for volume; or the player's own keys, chosen in QuickKeysPage. The keys themselves are GameHostActivity's.
 */
final class QuickKeysCard {
    private QuickKeysCard() {}

    static View build(Context c) {
        Col col = new Col(c);
        col.setTag("wide");   // the walkthrough's upper screen gives it a wide card's width, the title keeps its half
        // Each line a combination, the way a controls screen reads (owner, 2026-12-09): Select + stick, Select +
        // bumpers, Home. The keys sit in one column of equal width so the words line up.
        QuickBinds b = QuickKeysPage.binds(c);
        int hold = b.get(QuickBinds.HOLD);
        LinearLayout bright = keys(c, hold, b.get(QuickBinds.BRIGHT_UP), b.get(QuickBinds.BRIGHT_DOWN)),
                volume = keys(c, hold, b.get(QuickBinds.VOLUME_UP), b.get(QuickBinds.VOLUME_DOWN)), home = strip(c);
        home.addView(new PadButton(c, "HOME"), new LinearLayout.LayoutParams(Math.round(Ui.dp(KEY_H) * SELECT_W), Ui.dp(KEY_H)));
        int w = Math.max(Math.round(Ui.dp(KEY_H) * (SELECT_W + PLUS_W + BUMPERS_W)), Math.max(wide(bright), wide(volume)));
        col.addView(row(c, bright, w, T.t("To control\nbrightness")));
        Kit.add(col, col.second = row(c, volume, w, T.t("To control\nvolume")), -1, -2, 40);
        // The device's Home button reaches the game as the pad's Mode key and opens the overlay.
        Kit.add(col, col.third = row(c, home, w, T.t("To open\nthe overlay")), -1, -2, 48);
        return col;
    }

    /**
     * The card itself. On a short screen (the walkthrough on a 16:9 handheld) its three lines move closer together,
     * which keeps the walkthrough's card clear of the screen's edges; nothing gets smaller.
     */
    private static final class Col extends LinearLayout implements Tour.Squeezable {
        View second, third;
        private int level;
        Col(Context c) { super(c); setOrientation(VERTICAL); }
        @Override public void squeeze(int l) {
            if (l == level) return;
            level = l;
            Tour.top(second, l == 0 ? 40 : l == 1 ? 26 : 16);
            Tour.top(third, l == 0 ? 48 : l == 1 ? 30 : 18);
        }
    }

    private static final float KEY_H = 33, SELECT_W = 2.5f, PLUS_W = 0.75f, BUMP_W = 1.45f, SLASH_W = 0.55f, BUMPERS_W = BUMP_W * 2 + SLASH_W;

    private static LinearLayout strip(Context c) {
        LinearLayout k = new LinearLayout(c);
        k.setGravity(Gravity.CENTER_VERTICAL);
        return k;
    }

    /** Hold + the two keys: one drawing for a stick or the D-pad pushed both ways, otherwise down / up. */
    private static LinearLayout keys(Context c, int hold, int up, int down) {
        LinearLayout k = strip(c);
        int h = Ui.dp(KEY_H);
        k.addView(key(c, hold, h));
        sign(c, k, "+", PLUS_W);
        int bu = QuickBinds.bit(up), bd = QuickBinds.bit(down);
        if (bu >= 0 && bu < 12 && bd >= 0 && bd < 12 && bu / 2 == bd / 2) k.addView(push(c, h, bu, bd));
        else { k.addView(key(c, down, h)); sign(c, k, "/", SLASH_W); k.addView(key(c, up, h)); }
        return k;
    }

    /** Plus: pressed together. Slash: either one (left lower, right raise). */
    private static void sign(Context c, LinearLayout k, String s, float w) {
        TextView sign = Ui.text(c, s, 26, Ui.SECOND);
        sign.setGravity(Gravity.CENTER);
        k.addView(sign, new LinearLayout.LayoutParams(Math.round(Ui.dp(KEY_H) * w), -2));
    }

    private static int wide(LinearLayout k) {
        int w = 0;
        for (int i = 0; i < k.getChildCount(); i++) w += k.getChildAt(i).getLayoutParams().width;
        return w;
    }

    /** One input as it looks on the pad, for a key this high: a button, or a stick or D-pad with the way to push it. */
    static View key(Context c, int id, int h) {
        int bit = QuickBinds.bit(id);
        if (bit >= 0 && bit < 12) return push(c, h, bit, bit);
        String cap = QuickKeysPage.cap(id);
        // Select and Start are words, not two letters: their lozenge is wider to hold them.
        float w = cap.length() == 1 ? 1f : cap.length() == 2 ? BUMP_W : cap.length() < 5 ? 1.9f : SELECT_W;
        PadButton b = new PadButton(c, cap);
        b.setLayoutParams(new LinearLayout.LayoutParams(Math.round(h * w), h));
        return b;
    }

    /** A stick or the D-pad seen from above, with the ways to push it round it (owner, 2026-12-09). */
    private static View push(Context c, int h, int bit, int other) {
        Stick s = new Stick(c, bit < 4 ? "LS" : bit < 8 ? "RS" : null, 1 << bit % 4 | 1 << other % 4);
        boolean across = bit % 4 > 1;
        s.setLayoutParams(new LinearLayout.LayoutParams(Math.round(h * (across ? 2.3f : 1.3f)), Math.round(h * (across ? 1.3f : 2.3f))));
        return s;
    }

    private static View row(Context c, LinearLayout keys, int width, String label) {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.addView(keys, new LinearLayout.LayoutParams(width, -2));
        TextView t = Ui.display(c, label, Ui.locust ? 15 : 18, Ui.TEXT);
        t.setLetterSpacing(0.06f);
        t.setPadding(Ui.dp(18), 0, 0, 0);
        l.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));   // the rest of the row, wrapping when long
        return l;
    }

    /** A thumbstick (or the D-pad, without letters) in PadButton's gunmetal, with an arrow for each way. Drawn, no art. */
    private static final class Stick extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path tri = new android.graphics.Path();
        private final String letters;
        private final int ways;   // bits: up, down, left, right

        Stick(Context c, String letters, int ways) {
            super(c);
            this.letters = letters; this.ways = ways;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            p.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
            float r = Math.min(Math.min(w, h) / 2f, Math.max(w, h) * 0.27f), a = r * 0.42f, gap = r * 0.22f;
            // The arrows, pointing the ways it goes.
            p.setShader(null); p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(Ui.TEXT);
            float top = cy - r - gap;
            tri.reset(); tri.moveTo(cx, top - a); tri.lineTo(cx + a, top); tri.lineTo(cx - a, top); tri.close();
            int[] turn = {0, 180, 270, 90};
            for (int i = 0; i < 4; i++) if ((ways & 1 << i) != 0) {
                c.save(); c.rotate(turn[i], cx, cy); c.drawPath(tri, p); c.restore();
            }
            // The well it sits in, then the cap: lit from above.
            p.setColor(0xFF0E0B0A); c.drawCircle(cx, cy, r, p);
            p.setShader(new android.graphics.LinearGradient(0, cy - r, 0, cy + r,
                    new int[]{0xFF6B605A, 0xFF2A2421, 0xFF141110}, new float[]{0f, 0.55f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            if (letters == null) {   // the D-pad's cross
                float l = r * 0.8f, t = r * 0.29f, k = r * 0.1f;
                c.drawRoundRect(cx - t, cy - l, cx + t, cy + l, k, k, p);
                c.drawRoundRect(cx - l, cy - t, cx + l, cy + t, k, k, p);
                p.setShader(null);
                return;
            }
            c.drawCircle(cx, cy, r * 0.86f, p);
            // A grip ring, and the letters pressed in.
            p.setShader(null); p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(r * 0.06f);
            p.setColor(0x40FFFFFF); c.drawCircle(cx, cy, r * 0.66f, p);
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setTextSize(r * 0.62f);
            float ty = cy - (p.descent() + p.ascent()) / 2f;
            p.setColor(0x99000000); c.drawText(letters, cx, ty + r * 0.05f, p);
            p.setColor(Ui.TEXT); c.drawText(letters, cx, ty, p);
        }
    }
}
