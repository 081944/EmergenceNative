// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.frontend;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.ArrayDeque;

/**
 * "Achievement unlocked", out of the ground (owner, 2026-12-26: the old pop-and-unroll card was "diff colors, more
 * blocky, less well animated" than the rest of the app; he asked for smoke or a cog, "DOPAMINE but also so very
 * gearsy and emergence native coded", and chose this of three).
 *
 *   0 to 360 ms     a red crack opens in the ground where the card's foot will be; smoke starts up through it
 *   200 to 760 ms   the six stones of the app's own emblem fly in and close into a ring round the achievement's
 *                   picture; as the ring closes (760 ms) a white-hot flash, a ring of light and sparks, and the
 *                   sound's strike
 *   420 to 980 ms   the iron plate rises out of the smoke, cut off at the crack
 *   900 ms on       "Achievement unlocked", the name and what it was for burn in behind a hot edge
 *   1100 to 1540    the gamerscore counts up and, on the sound's two tones, pops white-hot with sparks
 *   1650 to 2170    an active reload along the plate's foot: the marker sweeps and locks in the bright part
 *                   with a flash; from then the red line under it runs down as the card's own clock
 *   while it holds  embers lift off the plate's red edge and the smoke keeps coming
 *   then            the words go, the plate sinks back, the stones leave, the crack closes
 *
 * Since 2026-12-26 the times above are no longer the card's: it is cut to its sound, moment for moment (see the
 * constants: the crack on the shatter, the ring on the hit, the plate on the thud, name, lines and score on the
 * three shards), about twice as fast into the hit as before.
 *
 * Turned up on his word after the first clips (2026-12-26, "Turn it up"): the ring is as tall as the plate allows
 * and its stones come from far out and slam shut past their place; the close is white-hot over the whole ring with
 * a ring of light that runs out past the card; smoke has soot under it and lights are added on soot, so both read
 * on a bright picture; the crack is wide and never lies still. All of it stays in the clear room round the card:
 * nothing reaches the edges of someone's game.
 *
 * The plate is opaque, so it reads over any picture. Two unlocks in a row each get their card; any more are
 * gathered into one last card that counts them. With reduced motion there are no flying parts and no particles:
 * the finished card fades in and out. One sound (made here from arithmetic, nothing recorded or borrowed). The
 * copy on the lower screen beside a game is silent: the card over the game rings.
 *
 * Nothing is allocated while it draws: the smoke and the sparks live in fixed arrays, the count-up's figures are
 * made when the card starts.
 */
final class UnlockCard extends View {
    // The card is cut to its sound (owner, 2026-12-26: "build the achievement modal around that sound"; the earlier
    // card "isn't timed to it"). Measured in the sound's file, in ms from its start: a swell from 130, the shatter
    // at 270, the hit at 350, a second low thud at 530, and three bright shards at 630, 780 and 950; after that a
    // glow that dies away by about 1500. The sound starts with the card (SOUND_AT); every moment below is the
    // sound's own time plus LAG, the time a device takes to start a sample. Change LAG if hits look early or late.
    // Measured on the tablet (recording with sound, 2026-12-26): at LAG 50 the flash came 50 ms after the hit; so close to none.
    private static final long SOUND_AT = 0, LAG = 10;
    private static final long SWELL = SOUND_AT + LAG + 130, BREAK = SOUND_AT + LAG + 270, RING = SOUND_AT + LAG + 350,
            THUD = SOUND_AT + LAG + 530, SHARD_1 = SOUND_AT + LAG + 630, SHARD_2 = SOUND_AT + LAG + 780, SHARD_3 = SOUND_AT + LAG + 950;
    /** The crack splits on the shatter; the ring closes on the hit; the plate lands on the thud; the name, the lines and the score's pop take the three shards. */
    private static final long SCORE = SHARD_1, SCORE_POP = SHARD_3, RELOAD = SHARD_3 + 110, RELOAD_LOCK = RELOAD + 400,
            HOLD_END = 6100, END = 6650, GAP = 350;
    private static final int SPARKS = 44, PUFFS = 110, FLECKS = 200, COUNTS = 8, EMBERS = 26;
    /** Clear room round the card for what is thrown past it (card dp): the view is larger, the card stays where it was. */
    private static final float EXTRA_X = 100, EXTRA_Y = 120;
    private static final android.graphics.PorterDuffXfermode ADD = new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD);

    private static final class Entry { String name, text, game; int score, more; Bitmap picture; }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG), eyebrow = new TextPaint(Paint.ANTI_ALIAS_FLAG), points = new TextPaint(Paint.ANTI_ALIAS_FLAG),
            about = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    /**
     * What it was for, under the name, in up to two lines (owner, 2026-12-05: "the achievement unlock should have like a
     * brief description of what it is ... I don't wanna have to open a menu to go 'what'd I just unlock'").
     */
    private String[] aboutLines = new String[0];
    private final Path slab = new Path(), cog = new Path(), notch = new Path(), crackLine = new Path();
    // Smoke: soft puffs that rise and spread. Sparks: short hot streaks that fall. Fixed arrays, reused.
    private final float[] pfX = new float[PUFFS], pfY = new float[PUFFS], pfVx = new float[PUFFS], pfVy = new float[PUFFS],
            pfR = new float[PUFFS], pfLife = new float[PUFFS], pfMax = new float[PUFFS], pfA = new float[PUFFS];
    /** Smoke behind the plate (drawn before it) or in front of it. */
    private final boolean[] pfBack = new boolean[PUFFS];
    private final float[] skX = new float[FLECKS], skY = new float[FLECKS], skVx = new float[FLECKS], skVy = new float[FLECKS],
            skLife = new float[FLECKS], skMax = new float[FLECKS], skHot = new float[FLECKS];
    /** Pale smoke, the soot under it (so it reads on a bright picture), and a hot light that is added to what is under it. */
    private final Bitmap puff, soot, light;
    private final String[] counts = new String[COUNTS + 1];
    private long lastT, smokeAt;
    private int smokeN;
    private boolean ringDone, popDone, lockDone, plateOut, footDone;
    private int rnd = 20261226;
    private final RectF dst = new RectF();
    private final float[] seed = new float[SPARKS * 3];
    private final ArrayDeque<Entry> waiting = new ArrayDeque<>();
    private Entry now;
    private String shown = "", head = "", score = "";
    private long since = -1;
    private float width;
    private Shader sheen, pocket;
    private boolean rang;
    /** This build has no unlock sound of its own: the card makes one, at its own moment. */
    private boolean own;
    /**
     * Words longer than the card move through it (owner, 2026-12-25: "with longer text than the card, make it scroll"):
     * the name slides to its end, the description climbs line by line, and the card stays until both have been read.
     */
    private static final long NAME_AT = 1250, LINES_AT = 2700, LINE_MS = 1700, READ = 1500;
    /** A name that is too long is set smaller, down to this part of its size, before it is made to slide; and the slide's speed in dp per ms. */
    private static final float NAME_SMALLEST = 0.76f, NAME_SPEED = 0.17f;
    private static final int LINES_MAX = 8;
    private long hold = HOLD_END;
    private float nameOver;

    private static final int BACK = 0xFF100E0E, IRON = 0xFF302725, HOT = 0xFFFFD0A2, SCORE_PLATE = 0xFF1A1514;

    UnlockCard(Context c) { this(c, 0.5f); }

    UnlockCard(Context c, float size) {
        super(c);
        K = size;
        Ui.init(c);
        eyebrow.setTypeface(Ui.MEDIUM); eyebrow.setTextSize(d(13.5f)); eyebrow.setColor(Ui.ACCENT_TEXT); eyebrow.setLetterSpacing(0.2f);
        points.setTypeface(Ui.MEDIUM); points.setTextSize(d(25f)); points.setTextAlign(Paint.Align.CENTER);
        about.setTypeface(Ui.MEDIUM); about.setTextSize(d(20.5f)); about.setColor(Ui.SECOND); about.setLetterSpacing(0.01f);
        java.util.Random r = new java.util.Random(29);
        for (int i = 0; i < seed.length; i++) seed[i] = r.nextFloat();
        // One soft grey puff, drawn many times at different sizes and strengths.
        int n = 48;
        puff = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Paint soft = new Paint(Paint.ANTI_ALIAS_FLAG);
        soft.setShader(new android.graphics.RadialGradient(n / 2f, n / 2f, n / 2f, new int[]{0xFFC8B8A8, 0x8C7A6A64, 0x003C3232},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        new Canvas(puff).drawCircle(n / 2f, n / 2f, n / 2f, soft);
        soot = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        soft.setShader(new android.graphics.RadialGradient(n / 2f, n / 2f, n / 2f, new int[]{0xE6120C0B, 0x8C120C0B, 0x00120C0B},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        new Canvas(soot).drawCircle(n / 2f, n / 2f, n / 2f, soft);
        int m = 96;
        light = Bitmap.createBitmap(m, m, Bitmap.Config.ARGB_8888);
        soft.setShader(new android.graphics.RadialGradient(m / 2f, m / 2f, m / 2f, new int[]{0xFFFFF6E6, 0xD0FF9A5A, 0x60E0353F, 0x00E0353F},
                new float[]{0f, 0.22f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        new Canvas(light).drawCircle(m / 2f, m / 2f, m / 2f, soft);
        for (int i = 0; i < PUFFS; i++) pfMax[i] = 0f;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /**
     * The card's body is 96 to 160 high in a box of 624 by 190, as it always was; round that box is clear room for
     * the smoke, the sparks and the ring of light. The view is moved back by that room (onLayout), so whoever places
     * it by a gravity and a margin still gets the card exactly where it was.
     */
    @Override protected void onMeasure(int w, int h) { setMeasuredDimension(id(624) + 2 * id(EXTRA_X), id(190) + 2 * id(EXTRA_Y)); }

    @Override protected void onLayout(boolean changed, int a, int b, int c2, int e) {
        super.onLayout(changed, a, b, c2, e);
        int v = Gravity.TOP;
        ViewGroup.LayoutParams lp = getLayoutParams();
        if (lp instanceof FrameLayout.LayoutParams && ((FrameLayout.LayoutParams) lp).gravity != -1) v = ((FrameLayout.LayoutParams) lp).gravity & Gravity.VERTICAL_GRAVITY_MASK;
        setTranslationY(v == Gravity.BOTTOM ? id(EXTRA_Y) : v == Gravity.CENTER_VERTICAL ? 0 : -id(EXTRA_Y));
        int s = side();
        setTranslationX(s > 0 ? id(EXTRA_X) : s < 0 ? -id(EXTRA_X) : 0);
    }

    /** One unlock: its picture (null: the emblem stands in), its name, what it took, its gamerscore. Several in a row queue up. */
    void show(String name, String text, String game, int score, Bitmap picture) {
        Entry e = new Entry();
        e.name = name == null ? "" : name; e.text = text == null ? "" : text; e.game = game == null ? "" : game; e.score = Math.max(0, score); e.picture = picture;
        // One card on screen and one waiting is the most: anything after that is counted on a last card.
        Entry tail = waiting.peekLast();
        if (since >= 0 && tail != null) {
            if (tail.more > 0) { tail.more++; tail.score += e.score; return; }
            if (waiting.size() >= 1) { e.more = 1; e.picture = null; }
        }
        waiting.add(e);
        if (since < 0) next();
    }

    void show(Achievements.Item it, Games.Game g) {
        Bitmap pic = it.icon != null ? BitmapFactory.decodeFile(it.icon.getPath()) : null;
        show(it.label, it.text, g == null ? "" : g.title, it.score, pic);
    }

    /** Called each time a card starts (the lower screen uses it to wake itself). */
    Runnable onShow;
    /** No sound: the copy on the lower screen beside a game whose own card (over the game) already rings. */
    boolean silent;
    /** This card is on a second screen beside the game: the host then shows none over the game (one card per unlock). */
    boolean lower;
    private static java.lang.ref.WeakReference<UnlockCard> sink;

    /** The card that shows unlocks arriving from a running game (one at a time; the newest registration wins). */
    static void listen(UnlockCard card) { sink = card == null ? null : new java.lang.ref.WeakReference<>(card); }

    /**
     * The game has just handed over its unlock list. Whatever is unlocked now and was not the last time is
     * new: it is remembered, and shown if a card is listening. The first list ever seen is only remembered.
     */
    static void arrived(Context c, Games.Game g) {
        Achievements.Set s = Achievements.load(c, g);
        if (s == null) return;
        android.content.SharedPreferences sp = Prefs.get(c);
        String key = "unlocksSeen_" + g.id, seen = sp.getString(key, null);
        StringBuilder all = new StringBuilder(",");
        java.util.ArrayList<Achievements.Item> fresh = new java.util.ArrayList<>();
        // The first list ever seen for a game is only remembered, except unlocks from the last two minutes: those are
        // new right now (the first unlock of a game's first session came only as that first list, so the lower screen
        // stayed quiet and the card showed over the game instead; owner, 2026-12-04, Gears 2).
        long recent = System.currentTimeMillis() - 2 * 60 * 1000L;
        for (Achievements.Item it : s.items) {
            if (it.at == 0) continue;
            all.append(it.id).append(",");
            if (seen != null ? !seen.contains("," + it.id + ",") : it.at > recent) fresh.add(it);
        }
        sp.edit().putString(key, all.toString()).apply();
        UnlockCard card = sink == null ? null : sink.get();
        if (card == null || !card.isAttachedToWindow() || fresh.isEmpty()) return;
        for (Achievements.Item it : fresh) card.show(it, g);
        // Shown on the lower screen: tell the game's host, which holds back its own card over the game for a moment
        // waiting for exactly this (GameHostActivity.UNLOCK_SHOWN). Without it (no lower screen, the launcher gone) the
        // host shows the card over the game as before.
        if (card.lower) c.sendBroadcast(new android.content.Intent("org.emergencenative.host.UNLOCK_SHOWN").setPackage(c.getPackageName()).putExtra("game", g.id));
    }

    /** The overlay's test button: a sample unlock on the listening card, announced like a real one. */
    static void sample(Context c, Games.Game g) {
        UnlockCard card = sink == null ? null : sink.get();
        if (card == null || !card.isAttachedToWindow()) return;
        Achievements.Set s = Achievements.orPlaceholder(c, g);
        if (s == null || s.items.isEmpty()) card.show(T.t("Brothers to the End"), T.t("Finish what was started"), g.title, 50, null);
        else card.show(s.items.get(0), g);
        if (card.lower) c.sendBroadcast(new android.content.Intent("org.emergencenative.host.UNLOCK_SHOWN").setPackage(c.getPackageName()).putExtra("game", g.id));
    }

    private void next() {
        now = waiting.poll();
        if (now == null) { since = -1; return; }
        if (onShow != null) onShow.run();
        String name = now.more > 0 ? "+" + now.more + T.t(" more") : now.name;
        head = (now.more > 0 ? T.t("Achievements unlocked") : T.t("Achievement unlocked")).toUpperCase(java.util.Locale.getDefault());
        // The display face has letters and digits only. A name with an apostrophe or a comma in it is set in
        // the plain bold face instead, so nothing the game wrote goes missing.
        boolean plain = !name.matches("[A-Za-z0-9 ]*") || !Ui.locust;
        title.setTypeface(plain ? Ui.MEDIUM : Ui.DISPLAY);
        title.setTextSize(d(plain ? 23f : 19.5f));
        title.setLetterSpacing(plain ? 0.01f : 0.03f);
        title.setColor(Ui.TEXT);
        shown = plain ? name : name.toUpperCase(java.util.Locale.ROOT);
        score = now.score > 0 ? "+" + now.score + " G" : "";
        for (int i = 0; i <= COUNTS; i++) counts[i] = "+" + Math.round(now.score * i / (float) COUNTS) + " G";
        float text = Math.max(Math.min(title.measureText(shown), d(360)), eyebrow.measureText(head));
        String what = now.more > 0 ? "" : now.text.trim().replaceAll("\\s+", " ");
        float side = d(104) + d(now.score > 0 ? 112 : 28);
        if (!what.isEmpty()) text = Math.max(text, Math.min(about.measureText(what), d(592) - side));
        width = Math.max(d(420), Math.min(d(592), side + text));
        aboutLines = what.isEmpty() ? new String[0] : lines(what, width - side);
        float nameRoom = width - d(102) - d(now.score > 0 ? 106 : 22), nameSize = title.getTextSize(), least = nameSize * NAME_SMALLEST;
        // The whole name at a glance is worth more than large letters: smaller first, and it slides only if that is
        // not enough (owner, 2026-12-26: of a long name he saw only its first part before he looked away).
        while (title.measureText(shown) > nameRoom && nameSize > least) { nameSize = Math.max(least, nameSize - d(0.5f)); title.setTextSize(nameSize); }
        nameOver = Math.max(0f, title.measureText(shown) - nameRoom);
        hold = HOLD_END;
        if (nameOver > 0f) hold = Math.max(hold, NAME_AT + (long) (nameOver / d(NAME_SPEED)) + READ);
        if (aboutLines.length > 2) hold = Math.max(hold, LINES_AT + (aboutLines.length - 2) * LINE_MS + READ);
        since = SystemClock.uptimeMillis();
        rang = own = false;
        lastT = 0; smokeAt = 0; smokeN = 0; ringDone = popDone = lockDone = plateOut = footDone = false;
        for (int i = 0; i < PUFFS; i++) pfMax[i] = 0f;
        for (int i = 0; i < FLECKS; i++) skMax[i] = 0f;
        announceForAccessibility(now.more > 0 ? T.t("Achievements unlocked") + ", " + name
                : T.t("Achievement unlocked, ") + now.name + ". " + now.text + (now.score > 0 ? ", " + now.score + T.t(" gamerscore") : ""));
        invalidate();
    }

    /** The description broken at spaces into as many lines as it needs; the card shows two at a time. */
    private String[] lines(String s, float room) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        while (!s.isEmpty()) {
            if (about.measureText(s) <= room) { out.add(s); break; }
            if (out.size() == LINES_MAX - 1) { out.add(TextUtils.ellipsize(s, about, room, TextUtils.TruncateAt.END).toString()); break; }
            int cut = Math.max(1, about.breakText(s, true, room, null));
            int space = s.lastIndexOf(' ', cut);
            if (space > cut / 3) cut = space;
            out.add(s.substring(0, cut).trim());
            s = s.substring(cut).trim();
        }
        return out.toArray(new String[0]);
    }

    /** How many lines the description has climbed at this moment. */
    private float climbed(long t, boolean still) {
        int over = aboutLines.length - 2;
        if (over <= 0 || t < LINES_AT) return 0f;
        int step = (int) ((t - LINES_AT) / LINE_MS);
        float into = still ? 1f : ease((t - LINES_AT - step * LINE_MS) / 380f);
        return Math.min(over, step + into);
    }

    /** Half the plate's height: taller for each line of description. */
    private float half() { return d(aboutLines.length == 0 ? 48 : aboutLines.length == 1 ? 64 : 80); }

    /**
     * The card's scale. 1 is the design size; the 360's own notice took about 9% of the picture's height and a
     * third of its width, and this card keeps to that (its lettering a little larger, to stay readable on a
     * handheld's screen).
     */
    /** Size against the 360's notice: 0.5 matches it on the main screen; the lower screen's copy is a little larger (a small screen). */
    private final float K;
    private float d(float v) { return Ui.dpf(v) * K; }
    private int id(float v) { return Math.round(d(v)); }

    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }
    private static float ease(float v) { return Ui.OUT.getInterpolation(clamp(v)); }
    private static int mix(int a, int b, float k) {
        k = clamp(k);
        int r = 0;
        for (int s = 0; s < 32; s += 8) {
            int x = (a >>> s) & 0xFF, y = (b >>> s) & 0xFF;
            r |= Math.round(x + (y - x) * k) << s;
        }
        return r;
    }

    /** Which side the card is anchored to, from where its parent placed it: 1 right, -1 left, 0 centred. */
    private int side() {
        ViewGroup.LayoutParams lp = getLayoutParams();
        if (!(lp instanceof FrameLayout.LayoutParams)) return 1;
        int g = ((FrameLayout.LayoutParams) lp).gravity;
        if (g == -1) return -1;
        g = Gravity.getAbsoluteGravity(g, getLayoutDirection()) & Gravity.HORIZONTAL_GRAVITY_MASK;
        return g == Gravity.RIGHT ? 1 : g == Gravity.LEFT ? -1 : 0;
    }

    private static float backOut(float v, float k) { v = clamp(v) - 1f; return 1f + (k + 1f) * v * v * v + k * v * v; }

    private float rand() { rnd = rnd * 1103515245 + 12345; return ((rnd >>> 8) & 0xFFFF) / 65535f; }

    /** Smoke from a place: n puffs with a drift (dp per frame at 60), across a width, of about a size (all in card dp). */
    private void smoke(float x, float y, int n, float vx, float vy, float spread, float size, float strength, boolean back) {
        for (int i = 0; i < PUFFS && n > 0; i++) {
            if (pfLife[i] < pfMax[i]) continue;
            pfX[i] = x + (rand() - 0.5f) * spread; pfY[i] = y + (rand() - 0.5f) * d(4);
            pfVx[i] = d(vx + (rand() - 0.5f) * 0.9f); pfVy[i] = d(vy - rand() * 0.7f);
            pfR[i] = size * (0.5f + rand() * rand() * 1.5f); pfLife[i] = 0f; pfMax[i] = (back ? 1100f : 620f) + rand() * (back ? 1100f : 520f);
            pfA[i] = strength; pfBack[i] = back;
            n--;
        }
    }

    /** Sparks struck from a point: n of them, thrown about so hard, with a lift. */
    private void sparks(float x, float y, int n, float power, float lift) {
        for (int i = 0; i < FLECKS && n > 0; i++) {
            if (skLife[i] < skMax[i]) continue;
            double a = rand() * Math.PI * 2;
            float v = d(power) * (0.3f + rand() * 1.1f);
            skX[i] = x; skY[i] = y; skVx[i] = (float) Math.cos(a) * v; skVy[i] = (float) Math.sin(a) * v - d(lift);
            skLife[i] = 0f; skMax[i] = 460f + rand() * 680f; skHot[i] = rand();
            n--;
        }
    }

    /** A soft hot light added to whatever is under it: radius r, strength a. */
    private void glow(Canvas c, float x, float y, float rx, float ry, float a) {
        if (a <= 0.01f) return;
        dst.set(x - rx, y - ry, x + rx, y + ry);
        p.setXfermode(ADD); p.setAlpha(Math.round(255 * clamp(a)));
        c.drawBitmap(light, null, dst, p);
        p.setXfermode(null); p.setAlpha(255);
    }

    /** The moment something lands: a white-hot core, a bloom of light, and two rings of light that run out. k from 0 to 1. */
    private void hit(Canvas c, float x, float y, float k, float big) {
        if (k <= 0f || k >= 1f) return;
        float q = 1f - k, rr = big * (0.3f + 1.6f * ease(k));
        glow(c, x, y, big * (0.7f + 0.9f * k), big * (0.7f + 0.9f * k), q * 1.2f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.alpha(0xFFFFFFFF, 0.95f * q * q * q)); c.drawCircle(x, y, big * (0.22f + 0.3f * k), p);
        p.setStyle(Paint.Style.STROKE);
        // a dark line under the ring of light, so it shows on a bright picture too
        p.setStrokeWidth(d(9f) * q + d(2f)); p.setColor(Ui.alpha(0xFF000000, 0.3f * q)); c.drawCircle(x, y, rr, p);
        p.setStrokeWidth(d(5.5f) * q + d(1f)); p.setColor(Ui.alpha(HOT, 0.95f * q)); c.drawCircle(x, y, rr, p);
        p.setStrokeWidth(d(2f) * q + d(0.6f)); p.setColor(Ui.alpha(0xFFFFFFFF, 0.9f * q)); c.drawCircle(x, y, rr, p);
        float k2 = (k - 0.22f) / 0.78f;
        if (k2 > 0f) { p.setStrokeWidth(d(2.4f) * (1f - k2) + d(0.6f)); p.setColor(Ui.alpha(Ui.BLOOD_HOT, 0.8f * (1f - k2))); c.drawCircle(x, y, big * (0.3f + 1.25f * ease(k2)), p); }
        p.setStyle(Paint.Style.FILL);
    }

    @Override protected void onDraw(Canvas c) {
        if (since < 0 || now == null) return;
        long t = SystemClock.uptimeMillis() - since;
        final long end = hold + (END - HOLD_END);
        if (t >= end + GAP) { next(); return; }
        if (t >= end) { postInvalidateDelayed(end + GAP - t); return; }
        boolean still = Ui.still(), leaving = t > hold;
        float o = leaving ? (t - hold) / (float) (END - HOLD_END) : 0f;
        float dt = Math.max(0f, Math.min(50f, t - lastT));
        lastT = t;

        int side = side();
        float pad = d(16) + id(EXTRA_X), l, r;
        if (side > 0) { r = getWidth() - pad; l = r - width; }
        else if (side < 0) { l = pad; r = l + width; }
        else { l = (getWidth() - width) / 2f; r = l + width; }
        // The ring is nearly as tall as the smallest plate and stands a little over its left edge.
        float cy = getHeight() / 2f;
        float half = half(), top = cy - half, bottom = cy + half, base = bottom + d(4);
        float medalR = Math.max(d(46), Math.min(d(62), half * 0.78f)), pw = d(92) - medalR;
        float mx = l + pw, mid = (l + r) / 2f;

        // Every phase as a number from 0 to 1.
        float crack, gather, up, eyeK, nameK, textA;
        if (still) {
            crack = 0f; gather = up = eyeK = nameK = 1f;
            textA = t < 220 ? t / 220f : leaving ? 1f - clamp(o / 0.55f) : 1f;
        } else if (!leaving) {
            // A hairline creeps open under the swell, then the ground splits on the shatter.
            crack = t < BREAK ? 0.22f * ease((t - SWELL) / (float) (BREAK - SWELL)) : 0.22f + 0.78f * ease((t - BREAK) / 90f);
            gather = ease(t / (float) RING);
            up = ease((t - RING) / (float) (THUD - RING));      // up out of the ground on the hit, landed on the thud
            eyeK = ease((t - THUD) / 160f);
            nameK = ease((t - SHARD_1) / 200f);
            textA = 1f;
        } else {
            eyeK = nameK = 1f;
            textA = 1f - ease(o / 0.25f);
            up = 1f - ease((o - 0.1f) / 0.5f);
            gather = 1f - clamp((o - 0.3f) / 0.5f);
            crack = 1f - ease((o - 0.55f) / 0.45f);
        }
        // The build's own sound starts with the card and the card follows it. A build without it (no sound pack)
        // makes its own, which is written to strike 140 ms after it starts.
        if (!rang && !still && !leaving && t >= SOUND_AT) { rang = true; own = !silent && !UiFeedback.unlocked(getContext()); }
        if (own && !leaving && t >= RING - 140) { own = false; Sound.play(getContext()); }
        if (!still && !leaving) {
            if (!ringDone && t >= RING) { ringDone = true; sparks(mx, cy, 90, 9f, 2.2f); smoke(mx, cy, 10, 0f, -0.4f, medalR * 2.4f, d(34), 1f, true); }
            if (!plateOut && t >= RING + 40) { plateOut = true; smoke(mid, base, 16, 0f, -1.3f, width * 0.9f, d(36), 0.9f, false); }
            // the plate has landed: smoke is pushed out round both ends of its foot
            if (!footDone && t >= THUD) {
                footDone = true;
                sparks(mid, base, 40, 7f, 1.6f);   // the thud: grit thrown from under the plate
                smoke(l - d(4), base - d(8), 7, -1.9f, -0.5f, d(26), d(30), 1f, false);
                smoke(r + d(4), base - d(8), 7, 1.9f, -0.5f, d(26), d(30), 1f, false);
            }
            if (now.score > 0 && !popDone && t >= SCORE_POP) { popDone = true; sparks(r - d(50), cy, 34, 6.5f, 2f); }
        }

        if (still) c.saveLayerAlpha(l - d(16), top - d(16), r + d(16), base + d(16), Math.round(255 * clamp(textA)));
        p.setShader(null); p.setStyle(Paint.Style.FILL);



        // The crack: a jagged line of light at the card's foot, wider than the card, that never quite lies still.
        if (crack > 0.01f) {
            float reach = width * 0.57f * crack, live = still ? 1f : 0.86f + 0.14f * (float) Math.sin(t * 0.021);
            if (!still) {
                // soot round it first, then its light on the ground
                dst.set(mid - reach * 1.1f, base - d(40), mid + reach * 1.1f, base + d(46));
                p.setAlpha(Math.round(255 * 0.85f * crack)); c.drawBitmap(soot, null, dst, p); p.setAlpha(255);
                glow(c, mid, base, reach * 1.05f, d(40), 0.8f * crack * live);
            }
            crackLine.rewind();
            for (int i = 0; i <= 14; i++) {
                float jag = (seed[i * 2] - 0.5f) * d(20) + (still ? 0f : (float) Math.sin(t * 0.017 + i * 2.3) * d(2.4f) + (float) Math.sin(t * 0.043 + i * 1.1) * d(1.2f));
                float x = mid - reach + reach * 2f * i / 14f, y = base + jag * crack * (i == 0 || i == 14 ? 0f : 1f);
                if (i == 0) crackLine.moveTo(x, y); else crackLine.lineTo(x, y);
            }
            p.setStyle(Paint.Style.STROKE); p.setStrokeJoin(Paint.Join.MITER);
            p.setStrokeWidth(d(34f) * crack); p.setColor(Ui.alpha(Ui.BLOOD_HOT, 0.2f * crack * live)); c.drawPath(crackLine, p);
            p.setStrokeWidth(d(20f) * crack); p.setColor(Ui.alpha(Ui.BLOOD_HOT, 0.42f * crack * live)); c.drawPath(crackLine, p);
            p.setStrokeWidth(d(11f) * crack); p.setColor(Ui.alpha(0xFFFF4A3C, 0.9f * crack)); c.drawPath(crackLine, p);
            p.setStrokeWidth(d(5.4f)); p.setColor(Ui.alpha(HOT, crack)); c.drawPath(crackLine, p);
            p.setStrokeWidth(d(2f)); p.setColor(Ui.alpha(0xFFFFFFFF, 0.9f * crack * live)); c.drawPath(crackLine, p);
            p.setStyle(Paint.Style.FILL);
            // Smoke keeps coming up through it: thick while the plate rises; while it holds, a bank behind the
            // plate's foot along the whole crack and a curl up round each end.
            boolean rising = up < 1f;
            if (!still && crack > 0.3f && t - smokeAt > (rising ? 40 : 62) && (!leaving || o < 0.7f)) {
                smokeAt = t; smokeN++;
                float sx = mid + (rand() - 0.5f) * width * 1.1f;
                if (rising) smoke(sx, base, 2, 0f, -1.3f, d(30), d(34), 1f, t > 800 || (smokeN & 1) == 0);
                else {
                    // behind the plate: a bank under its foot, and now and then one that clears its top
                    if ((smokeN & 1) == 0) smoke(sx, base + d(12), 1, 0f, -0.3f, d(26), d(42), 1f, true);
                    else smoke(sx, top + d(14), 1, 0f, -0.95f, d(26), d(30), 0.9f, true);
                    if ((smokeN & 1) == 0) { boolean left = (smokeN & 2) == 0; smoke(left ? l - d(12) : r + d(12), base - d(4), 1, left ? -0.5f : 0.5f, -1.2f, d(12), d(30), 1f, false); }
                }
            }
        }

        // Smoke behind the plate, over the crack it comes out of.
        if (!still) puffs(c, dt, true);

        // The plate and everything on it: risen out of the ground, cut off at the crack.
        if (up > 0.001f) {
            float rise = (1f - up) * (half * 2f + d(26));
            c.save();
            c.clipRect(0, 0, getWidth(), base);
            c.translate(0, rise);
            float cut = d(13);
            Plate.outline(slab, l, top, r, bottom, cut);
            p.setStyle(Paint.Style.STROKE);
            for (int k = 4; k >= 1; k--) { p.setStrokeWidth(d(3f) * k); p.setColor(Ui.alpha(0xFF000000, 0.11f)); c.drawPath(slab, p); }
            p.setStyle(Paint.Style.FILL); p.setColor(BACK);
            c.drawPath(slab, p);
            c.save();
            c.clipPath(slab);
            if (pocket == null) pocket = new LinearGradient(0, 0, d(150), 0, new int[]{0xFF3E1519, 0xFF24100F, BACK}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
            c.save(); c.translate(l, 0); p.setShader(pocket); c.drawRect(0, top, d(150), bottom, p); p.setShader(null); c.restore();
            // The score's end of the plate: a darker panel behind a slanted red line, hatched like a hazard strip.
            float sl = r - d(now.score > 0 ? 98 : 46);
            notch.rewind();
            notch.moveTo(sl + d(12), top); notch.lineTo(r, top); notch.lineTo(r, bottom); notch.lineTo(sl, bottom); notch.close();
            p.setColor(SCORE_PLATE); c.drawPath(notch, p);
            c.save(); c.clipPath(notch);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(d(3.4f)); p.setColor(Ui.alpha(Ui.BLOOD, 0.3f));
            for (float x = sl - half * 2f; x < r; x += d(10)) c.drawLine(x, bottom, x + half * 2f, top, p);
            c.restore();
            p.setStrokeWidth(d(1.4f)); p.setColor(Ui.alpha(Ui.BLOOD, 0.9f));
            c.drawLine(sl + d(12), top, sl, bottom, p);
            p.setStyle(Paint.Style.FILL);
            // One run of light across the iron once it is up.
            if (sheen == null) sheen = new LinearGradient(0, 0, d(130), 0, new int[]{0, 0x40FFE0B0, 0}, null, Shader.TileMode.CLAMP);
            if (!still && !leaving && t > SHARD_2 && t < SHARD_2 + 320) {
                float q = ease((t - SHARD_2) / 320f);
                float sx = l - d(130) + (width + d(260)) * q;
                c.save(); c.translate(sx, 0); c.skew(-0.35f, 0);
                p.setShader(sheen); p.setColor(0xFFFFFFFF);
                c.drawRect(0, top - d(60), d(130), bottom + d(60), p);
                p.setShader(null); c.restore();
            }
            p.setColor(Ui.alpha(Ui.BLOOD, 0.95f)); c.drawRect(l, bottom - d(2), r, bottom, p);
            p.setColor(Ui.alpha(0xFFFFFFFF, 0.09f)); c.drawRect(l, top, r, top + d(1), p);
            c.restore();
            // The outline runs hot as the plate comes up, then cools to iron.
            float heat = still || leaving ? 0f : (float) Math.exp(-Math.max(0, t - THUD) / 260.0) * clamp((t - RING) / 120f);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(d(1.5f)); p.setColor(mix(IRON, HOT, heat * 0.8f));
            c.drawPath(slab, p);
            p.setStyle(Paint.Style.FILL);

            // The words, burned in from the picture outward.
            if (up > 0.85f && textA > 0.01f) {
                float tx = l + d(102), textRight = r - d(now.score > 0 ? 106 : 22);
                eyebrow.setAlpha(Math.round(255 * (still ? 1f : textA)));
                title.setAlpha(Math.round(255 * (still ? 1f : textA)));
                int n = Math.min(2, aboutLines.length);
                float eb = cy - d(n == 0 ? 12 : n == 1 ? 30 : 45), nb = eb + d(31);
                words(c, head, eyebrow, tx, eb, textRight, eyeK, eb - d(18), eb + d(6));
                float slid = nameOver <= 0f ? 0f : Math.min(nameOver, Math.max(0f, t - NAME_AT) * d(NAME_SPEED));
                c.save(); c.clipRect(tx - d(2), 0, textRight, getHeight());   // a long name never runs over the score
                if (slid <= 0f) words(c, shown, title, tx, nb, textRight, nameK, nb - d(25), nb + d(n == 0 ? 11 : 7));
                else c.drawText(shown, tx - slid, nb, title);
                c.restore();
                if (n > 0) {
                    about.setAlpha(Math.round(255 * (still ? 1f : textA)));
                    float climb = climbed(t, still);
                    if (climb > 0f) {
                        c.save(); c.clipRect(tx - d(2), nb + d(11), textRight, nb + d(33 + 26 + 8));
                        for (int i = (int) climb; i < aboutLines.length && i <= climb + 2; i++) c.drawText(aboutLines[i], tx, nb + d(33 + 26 * (i - climb)), about);
                        c.restore();
                    } else for (int i = 0; i < n; i++) {
                        float ab = nb + d(33 + 26 * i);
                        words(c, aboutLines[i], about, tx, ab, textRight, still || leaving ? 1f : ease((t - SHARD_2 - 90 * i) / 260f), ab - d(22), ab + d(7));
                    }
                }
                // The gamerscore: counts up, then pops white-hot on the sound's two tones and cools to ember.
                if (now.score > 0 && (still || leaving || t >= SCORE)) {
                    boolean landed = still || leaving || t >= SCORE_POP;
                    int step = landed ? COUNTS : Math.round(COUNTS * ease((t - SCORE) / (float) (SCORE_POP - SCORE)));
                    float q = landed && !still && !leaving ? (t - SCORE_POP) / 320f : 3f;
                    float punch = q < 1f ? 1f + 0.55f * (float) Math.sin(Math.PI * q) : 1f;
                    float sx = r - d(50);
                    if (q < 3f) {
                        // a light behind the number as it lands, and short rays thrown out from it
                        glow(c, sx, cy, d(66), d(66), 1.1f * (1f - q / 3f));
                        if (q < 1.2f) {
                            float u = q / 1.2f, r0 = d(30) + ease(u) * d(44);
                            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(d(2.6f) * (1f - u) + d(0.6f)); p.setColor(Ui.alpha(HOT, 1f - u));
                            for (int i = 0; i < 10; i++) {
                                float ca = (float) Math.cos(i * 0.6283f + 0.3f), sa = (float) Math.sin(i * 0.6283f + 0.3f);
                                c.drawLine(sx + ca * r0, cy + sa * r0, sx + ca * (r0 + d(15)), cy + sa * (r0 + d(15)), p);
                            }
                            p.setStrokeCap(Paint.Cap.BUTT); p.setStyle(Paint.Style.FILL);
                        }
                    }
                    points.setColor(still || leaving ? Ui.EMBER : landed ? mix(0xFFFFFFFF, Ui.EMBER, (t - SCORE_POP) / 520f) : Ui.TEXT);
                    points.setAlpha(Math.round(255 * (still ? 1f : textA)));
                    c.save(); c.scale(punch, punch, sx, cy);
                    c.drawText(landed ? score : counts[step], sx, cy + d(8), points);
                    c.restore();
                }
                // The active reload along the foot: sweep, lock in the bright part, then the clock runs down.
                if (!still && t >= RELOAD) {
                    float bx = tx, bw = textRight - d(6) - tx, bh = d(11), by = bottom - d(18), zone0 = 0.62f, zone1 = 0.78f, lockAt = (zone0 + zone1) / 2f;
                    boolean locked = t >= RELOAD_LOCK;
                    float at = locked ? lockAt : ease((t - RELOAD) / (float) (RELOAD_LOCK - RELOAD)) * lockAt;
                    p.setColor(Ui.alpha(0xFF000000, 0.62f * textA)); c.drawRect(bx - d(1.5f), by - d(1.5f), bx + bw + d(1.5f), by + bh + d(1.5f), p);
                    p.setColor(Ui.alpha(Ui.TEXT, 0.22f * textA)); c.drawRect(bx, by + d(4), bx + bw, by + d(7), p);
                    p.setColor(Ui.alpha(Ui.TEXT, 0.55f * textA)); c.drawRect(bx + bw * zone0, by, bx + bw * zone1, by + bh, p);
                    p.setColor(Ui.alpha(Ui.TEXT, textA)); c.drawRect(bx + bw * (zone0 + 0.065f), by - d(2.5f), bx + bw * (zone0 + 0.095f), by + bh + d(2.5f), p);
                    if (!locked) {
                        // the sweep: the bar fills white behind the marker, brightest just behind it
                        float ax = bx + bw * at;
                        p.setColor(Ui.alpha(0xFFFFFFFF, 0.3f * textA)); c.drawRect(bx, by, ax, by + bh, p);
                        p.setColor(Ui.alpha(0xFFFFFFFF, 0.4f * textA)); c.drawRect(Math.max(bx, ax - bw * 0.1f), by, ax, by + bh, p);
                    } else {
                        float left = leaving ? 0f : 1f - clamp((t - RELOAD_LOCK - 380) / (float) Math.max(1, hold - 200 - RELOAD_LOCK - 380));
                        p.setColor(Ui.alpha(Ui.BLOOD_HOT, textA)); c.drawRect(bx, by + d(3.5f), bx + bw * lockAt * left, by + d(7.5f), p);
                        if (!lockDone && !leaving) { lockDone = true; sparks(bx + bw * lockAt, by + bh / 2f + rise, 40, 6f, 2.4f); }
                        float lk = (t - RELOAD_LOCK) / 460f;
                        if (lk < 1f && !leaving) {
                            // the whole bar flashes, the bright part white-hot
                            p.setColor(Ui.alpha(0xFFFFFFFF, 0.75f * (1f - lk) * (1f - lk))); c.drawRect(bx, by, bx + bw, by + bh, p);
                            p.setColor(Ui.alpha(0xFFFFFFFF, 1f - lk)); c.drawRect(bx + bw * zone0 - d(2), by - d(3), bx + bw * zone1 + d(2), by + bh + d(3), p);
                        }
                        hit(c, bx + bw * lockAt, by + bh / 2f, lk, d(46));
                    }
                    glow(c, bx + bw * at, by + bh / 2f, d(20), d(20), (locked ? 0.5f : 0.9f) * textA);
                    p.setColor(Ui.alpha(0xFFFFFFFF, textA)); c.drawRect(bx + bw * at - d(2.2f), by - d(5.5f), bx + bw * at + d(2.2f), by + bh + d(5.5f), p);
                }
            }
            c.restore();
        }

        // Embers lifting off the plate's red edge while it holds.
        if (!still && up > 0.9f && textA > 0.01f) {
            p.setXfermode(ADD);
            for (int i = 0; i < EMBERS; i++) {
                float ph = (t * (0.00030f + 0.00016f * seed[i * 3 + 2]) + seed[i * 3]) % 1f, sz = d(4.6f + 4.4f * seed[i * 3 + 2]) * (1f - 0.5f * ph);
                float ex = l + pw + seed[i * 3 + 1] * (width - pw - d(28)) + (float) Math.sin(t * 0.0026 + i) * d(7) * ph, ey = bottom - d(3) - ph * d(60 + 70 * seed[i * 3 + 2]);
                p.setColor(Ui.alpha(i % 3 == 0 ? HOT : i % 3 == 1 ? Ui.EMBER : 0xFFFF6A3A, (float) Math.sin(Math.min(1f, ph * 8f) * Math.PI / 2) * (1f - ph) * textA));
                c.drawRect(ex, ey, ex + sz, ey + sz, p);
            }
            p.setXfermode(null);
        }

        // The ring closing: light behind the picture, running out past the card.
        long ru = t - RING;
        if (!still && !leaving && ru >= 0) hit(c, mx, cy, ru / 560f, medalR * 2.15f);

        // The picture in the emblem's ring of stones. The stones come in from far out, faster and faster, slam a
        // little too far shut as the ring closes and spring back to rest; they leave the way they came.
        if (gather > 0.01f) {
            float heat = still || leaving || ru < 0 ? 0f : (float) Math.exp(-ru / 300.0), burst, swell = 1f;
            if (still) burst = 0f;
            else if (leaving) burst = (1f - ease(gather)) * 7f;
            else if (ru < 0) { float g = clamp(t / (float) RING); burst = 10f - 10.9f * g * g; }
            else { burst = -0.9f * (float) (Math.exp(-ru / 130.0) * Math.cos(ru / 58.0)); swell = 1f + 0.12f * (float) Math.exp(-ru / 150.0); }
            if (!still && !leaving) {
                // soot behind the ring, so the stones and the flash stand on something dark
                float sr = medalR * 1.9f;
                dst.set(mx - sr, cy - sr, mx + sr, cy + sr);
                p.setAlpha(Math.round(255 * 0.7f * clamp(gather * 1.5f))); c.drawBitmap(soot, null, dst, p); p.setAlpha(255);
            }
            ring(c, mx, cy, medalR * swell, still ? 1f : clamp(gather * 2.2f), heat, burst);
            // white-hot over the whole ring for a moment as it closes
            if (!still && !leaving && ru >= 0 && ru < 300) {
                float q = 1f - ru / 300f;
                p.setStyle(Paint.Style.FILL); p.setColor(Ui.alpha(0xFFFFFFFF, 0.95f * q * q)); c.drawCircle(mx, cy, medalR * (1.02f + 0.25f * (1f - q)), p);
                glow(c, mx, cy, medalR * 3.2f, medalR * 3.2f, 1.2f * q);
            }
        }

        if (!still) { puffs(c, dt, false); flecks(c, dt); }

        if (still) {
            c.restore();
            if (t < 220 || leaving) postInvalidateOnAnimation();
            else postInvalidateDelayed(nameOver > 0f ? 16 : aboutLines.length > 2 ? 100 : hold - t + 1);   // a sliding name needs every frame
            return;
        }
        postInvalidateOnAnimation();
    }

    /** Moves the smoke of one layer on by dt ms and draws it: soot first, wider, then the pale smoke on it. */
    private void puffs(Canvas c, float dt, boolean back) {
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < PUFFS; i++) {
                if (pfBack[i] != back || pfLife[i] >= pfMax[i]) continue;
                if (pass == 0) {
                    pfLife[i] += dt;
                    if (pfLife[i] >= pfMax[i]) continue;
                    pfX[i] += (pfVx[i] + (float) Math.sin(pfLife[i] * 0.0042 + i) * d(0.32f)) * dt * 0.06f; pfY[i] += pfVy[i] * dt * 0.06f;
                    pfVx[i] *= 0.985f; pfVy[i] *= 0.991f; pfR[i] += d(0.027f) * dt;
                }
                float k = pfLife[i] / pfMax[i];
                float a = (float) Math.sin(Math.min(1f, k * 4f) * Math.PI / 2) * (1f - k) * pfA[i];
                float rr = pfR[i] * (pass == 0 ? 1.35f : 1f);
                dst.set(pfX[i] - rr * 1.25f, pfY[i] - rr * 0.88f, pfX[i] + rr * 1.25f, pfY[i] + rr * 0.88f);
                p.setAlpha(Math.round(255 * Math.min(1f, a * (pass == 0 ? 0.85f : 0.9f))));
                c.drawBitmap(pass == 0 ? soot : puff, null, dst, p);
            }
        }
        p.setAlpha(255);
    }

    /** Moves the sparks on by dt ms and draws each as a streak along its flight: a dark line under it, the hot one on top. */
    private void flecks(Canvas c, float dt) {
        p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < FLECKS; i++) {
                if (skLife[i] >= skMax[i]) continue;
                if (pass == 0) {
                    skLife[i] += dt;
                    if (skLife[i] >= skMax[i]) continue;
                    skVy[i] += d(0.012f) * dt;
                    skX[i] += skVx[i] * dt * 0.06f; skY[i] += skVy[i] * dt * 0.06f; skVx[i] *= 0.986f; skVy[i] *= 0.994f;
                }
                float k = 1f - skLife[i] / skMax[i];
                float tail = Math.min(3.4f, skLife[i] * 0.06f) * (0.5f + 0.5f * k);
                if (pass == 0) { p.setColor(Ui.alpha(0xFF000000, 0.42f * k)); p.setStrokeWidth(d(4.6f) + d(3.6f) * k); }
                else { p.setColor(Ui.alpha(skHot[i] > 0.7f ? 0xFFFFFFFF : skHot[i] > 0.3f ? HOT : 0xFFFF7A3C, Math.min(1f, k * 1.6f))); p.setStrokeWidth(d(1.8f) + d(3.4f) * k); }
                c.drawLine(skX[i] - skVx[i] * tail, skY[i] - skVy[i] * tail, skX[i], skY[i], p);
            }
        }
        p.setStrokeCap(Paint.Cap.BUTT); p.setStyle(Paint.Style.FILL);
    }

    /**
     * The achievement's picture in the ring of the app's own emblem (Art.seal's six stones); the emblem's heart when
     * the game gave no picture. burst: 0 with the ring closed, more with the stones thrown out and turned.
     */
    private void ring(Canvas c, float x, float y, float rad, float a, float heat, float burst) {
        float in = rad * 0.66f, shut = clamp(1f - burst / 2f);
        p.setStyle(Paint.Style.FILL); p.setShader(null);
        p.setColor(Ui.alpha(0xFF000000, 0.55f * a * shut)); c.drawCircle(x, y + rad * 0.1f, rad * 1.02f, p);
        p.setColor(Ui.alpha(0xFF1A0E0C, a * shut)); c.drawCircle(x, y, in + d(2), p);
        if (shut > 0.01f) {
            if (now.picture != null && !now.picture.isRecycled()) {
                c.save();
                cog.rewind(); cog.addCircle(x, y, in, Path.Direction.CW);
                c.clipPath(cog);
                dst.set(x - in, y - in, x + in, y + in);
                p.setAlpha(Math.round(255 * a * shut));
                c.drawBitmap(now.picture, (Rect) null, dst, p);
                p.setAlpha(255);
                c.restore();
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(d(1.6f)); p.setColor(Ui.alpha(mix(Ui.BLOOD_HOT, HOT, heat), a * shut));
            c.drawCircle(x, y, in + d(1), p);
            p.setStyle(Paint.Style.FILL);
        }
        // The stones: bone, white-hot for a moment as the ring closes, each with a little depth under it.
        // With no picture from the game the emblem's own heart rises into the ring.
        Art.seal(c, p, x, y, rad / 30f, Art.TALONS, Ui.alpha(mix(0xFFD9CFBD, 0xFFFFFFFF, heat * 0.8f), a),
                now.picture != null && !now.picture.isRecycled() ? 0 : Ui.alpha(Ui.BLOOD_HOT, a * shut), burst, shut, 1.6f,
                heat > 0.05f ? Ui.alpha(HOT, heat * a) : 0);
        p.setStyle(Paint.Style.FILL); p.setShader(null);
    }

    private void words(Canvas c, String s, TextPaint paint, float x, float baseline, float limit, float k, float clipTop, float clipBottom) {
        if (k <= 0.01f) return;
        float w = Math.min(paint.measureText(s), limit - x), edge = x + (w + d(6)) * k;
        c.save();
        c.clipRect(x - d(2), clipTop, edge, clipBottom);
        c.drawText(s, x, baseline, paint);
        c.restore();
        if (k < 0.995f) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.alpha(Ui.EMBER, 0.35f)); c.drawRect(edge - d(8), clipTop + d(3), edge, clipBottom - d(3), p);
            p.setColor(Ui.alpha(0xFFFFFFFF, 0.9f)); c.drawRect(edge - d(1.5f), clipTop + d(3), edge, clipBottom - d(3), p);
        }
    }

    /**
     * The unlock sound, computed once and started 140 ms before the ring closes. Made for the card as it is now
     * (owner, 2026-12-26: heavier and punchier): a rising intake that stops dead; on the close a hard hit, with a
     * click, a low thud, a body knock a phone's speaker can carry, grit, and struck iron ringing on after it; a
     * sizzle with quick ticks while the score counts; on the score's pop a second, smaller hit and four bright
     * metal tones, a fifth and its octave; and a two-part clack as the reload bar locks. About 2.4 seconds.
     */
    static final class Sound {
        private static short[] pcm;
        private static final int RATE = 44100;
        /** Seconds into the sound: the ring closes, the score starts to count, the score pops, the reload bar locks. */
        private static final double STRIKE = 0.14, COUNT = (SCORE - RING) / 1000.0 + STRIKE, TONES = (SCORE_POP - RING) / 1000.0 + STRIKE,
                LOCK = (RELOAD_LOCK - RING) / 1000.0 + STRIKE;

        private static synchronized short[] make() {
            if (pcm != null) return pcm;
            int n = (int) (RATE * 2.6);
            double[] mix = new double[n];
            java.util.Random noise = new java.util.Random(7);
            // {start, pitch, strength, decay}: the pop's tones, and the iron that rings after the hit (uneven partials).
            double[][] tones = {{TONES, 293.66, 0.40, 4.2}, {TONES, 440.00, 0.34, 4.4}, {TONES + 0.085, 587.33, 0.36, 4.0}, {TONES + 0.085, 880.00, 0.26, 4.6}};
            double[][] iron = {{523.0, 0.15, 5.5}, {1187.0, 0.12, 8.0}, {1789.0, 0.09, 11.0}, {2633.0, 0.06, 15.0}, {3410.0, 0.04, 20.0}};
            double lp = 0, hp = 0, phase = 0, peak = 0;
            for (int i = 0; i < n; i++) {
                double t = i / (double) RATE, v = 0, white = noise.nextDouble() * 2 - 1;
                lp += 0.12 * (white - lp);            // dull air
                hp += 0.55 * (white - hp);            // what is left over it is the hiss
                double hiss = white - hp;
                // The intake: air and a whine that swell and stop dead at the strike.
                if (t < STRIKE + 0.012) {
                    double swell = Math.pow(Math.min(1, t / STRIKE), 2.4) * (t > STRIKE ? Math.max(0, 1 - (t - STRIKE) / 0.012) : 1);
                    phase += 2 * Math.PI * (140 + 620 * Math.pow(t / STRIKE, 2)) / RATE;
                    v += swell * (0.62 * lp + 0.16 * Math.sin(phase) + 0.10 * hiss);
                }
                // The hit.
                double u = t - STRIKE;
                if (u >= 0) {
                    v += 1.10 * Math.exp(-u * 11) * Math.sin(2 * Math.PI * (74 - 26 * Math.min(u, 0.5)) * u);     // the low thud
                    v += 0.70 * Math.exp(-u * 20) * Math.sin(2 * Math.PI * (168 - 60 * Math.min(u, 0.4)) * u);    // the knock small speakers carry
                    v += 0.55 * Math.exp(-u * 240) * white;                                                       // the click
                    v += 0.30 * Math.exp(-u * 34) * lp * 3;                                                       // grit
                    for (double[] k : iron) v += k[1] * Math.min(1, u * 900) * Math.exp(-u * k[2]) * Math.sin(2 * Math.PI * k[0] * u);
                }
                // The score counting: a sizzle that grows, with a tick every 40 ms, cut off by the pop.
                if (t >= COUNT && t < TONES) {
                    double q = (t - COUNT) / (TONES - COUNT), w = (t - COUNT) % 0.040;
                    v += (0.05 + 0.13 * q) * hiss;
                    v += (0.10 + 0.10 * q) * Math.exp(-w * 420) * Math.sin(2 * Math.PI * (1500 + 900 * q) * w);
                }
                // The pop: a smaller hit under four tones of struck metal.
                double s = t - TONES;
                if (s >= 0) {
                    v += 0.62 * Math.exp(-s * 24) * Math.sin(2 * Math.PI * (150 - 50 * Math.min(s, 0.3)) * s);
                    v += 0.34 * Math.exp(-s * 160) * white;
                    v += 0.16 * Math.exp(-s * 26) * hiss;
                }
                for (double[] k : tones) {
                    double w = t - k[0];
                    if (w < 0) continue;
                    double env = Math.min(1, w * 420) * Math.exp(-w * k[3]);
                    v += k[2] * env * (Math.sin(2 * Math.PI * k[1] * w) + 0.38 * Math.sin(2 * Math.PI * k[1] * 2.76 * w) * Math.exp(-w * 8)
                            + 0.22 * Math.sin(2 * Math.PI * k[1] * 5.4 * w) * Math.exp(-w * 14));
                }
                // The reload bar locking: clack, and a shorter clack 38 ms after it.
                for (int c = 0; c < 2; c++) {
                    double w = t - LOCK - c * 0.038;
                    if (w < 0) continue;
                    double g = c == 0 ? 1.0 : 0.7;
                    v += g * (0.30 * Math.exp(-w * 300) * white + 0.26 * Math.exp(-w * 70) * Math.sin(2 * Math.PI * (c == 0 ? 1850 : 2450) * w)
                            + 0.30 * Math.exp(-w * 46) * Math.sin(2 * Math.PI * (c == 0 ? 210 : 320) * w));
                }
                mix[i] = v;
                peak = Math.max(peak, Math.abs(v));
            }
            // Pressed against a soft ceiling so the hits are loud without the tail being quiet, then a short fade.
            short[] out = new short[n];
            double drive = 1.9 / Math.max(1e-6, peak);
            for (int i = 0; i < n; i++) {
                double fade = Math.min(1, (n - i) / (RATE * 0.12));
                out[i] = (short) Math.round(Math.tanh(mix[i] * drive) / Math.tanh(1.9) * fade * 31000);
            }
            return pcm = out;
        }

        static void play(Context c) {
            new Thread(() -> {
                try {
                    short[] s = make();
                    final AudioTrack tr = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(s.length * 2).build();
                    tr.write(s, 0, s.length);
                    tr.setVolume(0.8f);
                    tr.play();
                    Thread.sleep(2900);
                    tr.release();
                } catch (RuntimeException | InterruptedException ignored) { /* no sound is not worth a crash */ }
            }, "unlock-sound").start();
        }
    }
}
