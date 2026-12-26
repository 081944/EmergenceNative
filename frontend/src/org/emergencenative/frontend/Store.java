// SPDX-License-Identifier: GPL-3.0-only
package org.emergencenative.frontend;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Where everything this app keeps lives, in one folder the player can see and copy: shared storage,
 * {@code Games/GearsOfWar3/} on the device (a local build; the layout each other port on this handheld uses).
 *
 * <pre>
 * Games/GearsOfWar3/
 *   gow1/ gow2/ gow3/ gowj/   each game's working copy: game/, update/, user/, achievements/, cache/, logs/, saves-in/
 *   saves/&lt;game&gt;/{current,inbox}
 *   import/&lt;game&gt;             files the player picked, waiting for an install or a start
 *   addon-*.unpacking         an add-on being unpacked
 *   logs/launcher.log         the launcher's own diary (Journal, report details)
 *   files/                    pictures taken from the games (art/), the splash, crash traces, the music note
 *   settings/launcher.json    every launcher setting, written as it changes (the app's own SharedPreferences
 *                             stay the live copy; this file makes them survive "clear data" and reinstall)
 * </pre>
 *
 * Shared storage needs "All files access" (MANAGE_EXTERNAL_STORAGE), which the launcher declares and asks for
 * once. Until the player grants it the app's own external folder stands in, so nothing crashes; the launcher
 * says so and opens the Android page that grants it (MainActivity).
 *
 * Two things deliberately stay in the app's private storage: the downloaded game packs and a custom graphics
 * driver. Both are shared libraries the linker maps, and Android does not execute code from shared storage.
 */
final class Store {
    /** Under Environment.getExternalStorageDirectory(). The name is the handheld's own convention (Halo4, MGS4, ...). */
    static final String FOLDER = "Games/GearsOfWar3";

    private static File root;
    private static boolean watching;

    private Store() {}

    /** True once the player has granted all-files access (Android 11 and later) or the Android in use needs none. */
    static boolean granted(Context c) {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    /** The Android page that grants all-files access to this app. */
    static android.content.Intent grantIntent(Context c) {
        return new android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                android.net.Uri.parse("package:" + c.getPackageName()));
    }

    /** Forgets the folder that was worked out (after the player grants access, and on a storage change). */
    static synchronized void refresh() {
        root = null;
    }

    /**
     * The one root: shared storage's Games/GearsOfWar3 once access is granted, the app's own external folder until
     * then. Never null: the last resort is the app's internal files folder, so a screen always has somewhere to write.
     */
    static synchronized File root(Context c) {
        if (root != null) return root;
        File got = null;
        if (granted(c) && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            File shared = new File(Environment.getExternalStorageDirectory(), FOLDER);
            if (shared.isDirectory() || shared.mkdirs()) got = shared;
        }
        if (got == null) got = c.getExternalFilesDir(null);
        if (got == null) got = c.getFilesDir();
        if (got != null && !got.isDirectory()) got.mkdirs();
        root = got;
        return got;
    }

    /** A named folder inside the root, made if it is not there (logs/, files/, ...). */
    static File dir(Context c, String name) {
        File r = root(c);
        File f = r == null ? null : new File(r, name);
        if (f != null && !f.isDirectory()) f.mkdirs();
        return f;
    }

    /** What used to be the app's private files folder: pictures, splash, crash traces, the music note, imports. */
    static File files(Context c) {
        return dir(c, "files");
    }

    /** The launcher's diary (Journal) and the logs a report carries. */
    static File logs(Context c) {
        return dir(c, "logs");
    }

    /** The settings file that outlives the app's own data. */
    static File settingsFile(Context c) {
        return new File(dir(c, "settings"), "launcher.json");
    }

    /** The developer reset (Prefs.firstRunAgainIfAsked): the settings file goes too, or it would undo the reset. */
    static void settingsForget(Context c) {
        settingsFile(c).delete();
    }

    // ---- Settings, kept in the Games folder ----

    /**
     * Puts the settings kept in settings/launcher.json back into the live preferences. Called before any screen
     * reads one, so a reinstall (or "clear data") comes back with the same name, language, graphics and so on.
     * Missing keys are left alone; a damaged file is ignored rather than half applied.
     */
    static void settingsIn(Context c) {
        File f = settingsFile(c);
        if (!f.isFile() || f.length() > (256 << 10)) return;
        try {
            JSONObject settings = new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8)).optJSONObject("settings");
            if (settings == null) return;
            SharedPreferences.Editor e = Prefs.get(c).edit();
            Map<String, ?> now = Prefs.get(c).getAll();
            for (java.util.Iterator<String> it = settings.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = settings.get(k);
                // A long small enough for an int (a game's saved size, say) reads back as an Integer, and a setting
                // the app reads with getLong would then throw. The file keeps such a value as {"long": n} (see
                // writeSettings); the plain number is still taken as a long when that is what the app has now.
                if (v instanceof JSONObject) {
                    JSONObject w = (JSONObject) v;
                    if (w.has("long")) e.putLong(k, w.optLong("long"));
                    else if (w.has("float")) e.putFloat(k, (float) w.optDouble("float"));
                    continue;
                }
                if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
                else if (v instanceof Integer)
                    if (now.get(k) instanceof Long) e.putLong(k, ((Integer) v).longValue());
                    else e.putInt(k, (Integer) v);
                else if (v instanceof Long) e.putLong(k, (Long) v);
                else if (v instanceof Number) e.putFloat(k, ((Number) v).floatValue());
                else if (v instanceof String) e.putString(k, (String) v);
            }
            e.commit();
        } catch (java.io.IOException | JSONException | RuntimeException ignored) {}   // start with what the app has
    }

    /** The application context the settings file is written with (set by {@link #watchSettings}). */
    private static Context app;

    /** Writes every setting to settings/launcher.json as it changes (off the interface thread, a second at most). */
    static synchronized void watchSettings(final Context c) {
        if (watching) return;
        watching = true;
        app = c.getApplicationContext();
        Prefs.get(app).registerOnSharedPreferenceChangeListener((p, key) -> new android.os.Handler(
                android.os.Looper.getMainLooper()).postDelayed(Store::writeSettingsSoon, 900));
    }

    private static boolean writing;

    private static synchronized void writeSettingsSoon() {
        final Context c = app;
        if (writing || c == null) return;
        writing = true;
        new Thread(() -> {
            try { writeSettings(c); }
            catch (RuntimeException ignored) {}
            finally { synchronized (Store.class) { writing = false; } }
        }, "settings-file").start();
    }

    private static void writeSettings(Context c) {
        if (c == null) return;
        JSONObject o = new JSONObject();
        try {
            o.put("format", 2);
            o.put("saved", new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
                    .format(new java.util.Date()));
            JSONObject s = new JSONObject();
            for (Map.Entry<String, ?> e : Prefs.get(c).getAll().entrySet()) {
                Object v = e.getValue();
                if (v instanceof Long) s.put(e.getKey(), new JSONObject().put("long", ((Long) v).longValue()));
                else if (v instanceof Float) s.put(e.getKey(), new JSONObject().put("float", ((Float) v).doubleValue()));
                else if (v instanceof Boolean || v instanceof Integer || v instanceof String) s.put(e.getKey(), v);
            }
            o.put("settings", s);
        } catch (JSONException e) { return; }
        File f = settingsFile(c);
        File part = new File(f.getParentFile(), f.getName() + ".part");
        try {
            java.nio.file.Files.write(part.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
            if (!part.renameTo(f)) { f.delete(); if (!part.renameTo(f)) part.delete(); }
        } catch (java.io.IOException ignored) {}
    }
}
