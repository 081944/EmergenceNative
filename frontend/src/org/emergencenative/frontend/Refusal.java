// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.frontend;

import android.content.Context;

import java.io.File;
import java.nio.charset.StandardCharsets;

/**
 * A start the engine refused: the graphics chip lacks something the games need, or the graphics driver did not come up.
 * That is no crash to Android (the game's activity closes in order), so the player was simply back in the library with
 * no reason given. The engine writes one line into the game's log (SDK 0273, "EN refused: ..."); engines up to 0.7.3
 * wrote only a warning per missing feature and "Couldn't choose a compatible Vulkan physical device".
 */
final class Refusal {
    private Refusal() {}

    /** The start (game and time) whose refusal the player has been told of, or that was looked at and had none. */
    private static final String SEEN = "refusalSeen";

    /** The game whose start was refused. */
    final static class Found {
        Games.Game game;
        /** What the chip lacks, by the graphics interface's own names, or "" when it is not known. */
        String missing = "";
        /** True when the driver failed rather than the chip. */
        boolean driver;
        /** The start it belongs to: game id and start time. */
        String key;
    }

    /**
     * The last start, if the engine refused it and the player has not been told yet; else null. Reads one file, so
     * it is called off the main thread. One start is looked at until it has an answer or is half a minute old;
     * after that a resume costs one comparison. {@link #told} marks it once the player has seen it.
     */
    static Found last(Context c) {
        String starts = Prefs.get(c).getString(Prefs.GAME_STARTS, "");
        int colon = starts.indexOf(':');
        if (colon <= 0) return null;
        String id = starts.substring(colon + 1);
        int semi = id.indexOf(';');
        if (semi >= 0) id = id.substring(0, semi);
        long at;
        try { at = Long.parseLong(starts.substring(0, colon)); } catch (NumberFormatException e) { return null; }
        final String game = id, key = game + ":" + at;
        if (key.equals(Prefs.get(c).getString(SEEN, ""))) return null;
        Games.Game known = null;
        for (Games.Game g : Games.ALL) if (g.id.equals(game)) known = g;
        if (known == null) return null;   // never another game's name on it
        File base = Games.base(c);
        File[] logs = base == null ? null : new File(new File(base, game), "logs").listFiles((d, n) -> n.startsWith(game + "_") && n.endsWith(".log"));
        if (logs == null) return null;
        File best = null;
        for (File f : logs) if (best == null || f.lastModified() > best.lastModified()) best = f;
        // Only a log of this very start: a game process left over from before can end at once without writing a new one.
        byte[] head = best == null || best.lastModified() < at ? null : PlayerReport.head(best, 256 << 10);
        Found f = head == null ? null : read(new String(head, StandardCharsets.UTF_8));
        if (f == null) {
            // A refusal is written in the first second of a start: this one has none.
            if (System.currentTimeMillis() - at > 30000) Prefs.get(c).edit().putString(SEEN, key).apply();
            return null;
        }
        f.game = known;
        f.key = key;
        return f;
    }

    /** The player has seen it: not shown again for this start. */
    static void told(Context c, Found f) { Prefs.get(c).edit().putString(SEEN, f.key).apply(); }

    /** What a log's text says about a refusal, or null. */
    static Found read(String log) {
        Found f = new Found();
        int i = log.indexOf("EN refused: ");
        if (i >= 0) {
            int end = log.indexOf('\n', i);
            String line = end < 0 ? log.substring(i) : log.substring(i, end);
            f.driver = line.contains("the graphics driver did not start");
            int open = line.lastIndexOf('('), close = line.lastIndexOf(')');
            if (open > 0 && close > open) f.missing = line.substring(open + 1, close).trim();
            return f;
        }
        if (!log.contains("Couldn't choose a compatible Vulkan physical device")) return null;
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("doesn't support ([A-Za-z]{4,60})").matcher(log);
        while (m.find()) names.add(m.group(1));
        f.missing = String.join(", ", names);
        return f;
    }

    static String title(Found f) { return T.t("{0} could not start").replace("{0}", f.game.title.replace(":", "")); }

    static String about(Context c, Found f) {
        String gpu = Device.info(c).gpu;
        if (gpu.isEmpty()) gpu = T.t("an unknown graphics chip");
        if (f.driver) return T.t("The graphics driver did not start. Choose another one under Settings > Graphics driver and try again. Your game files and saves are fine.");
        return T.t("With the graphics driver in use, {0} cannot do something the games need. Your game files and saves are fine.").replace("{0}", gpu)
                + (f.missing.isEmpty() ? "" : "\n\n" + T.t("Missing: {0}").replace("{0}", f.missing));
    }
}