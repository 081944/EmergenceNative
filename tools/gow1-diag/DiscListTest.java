package org.emergencenative.host;

import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Desktop check of the Gears of War install's comparison with the disc's own file list, on the developer's own
 * extracted disc. The source is only read; damage is put in on the way through. No game data is printed.
 *
 *   javac -d <classes> InstallSink.java InstallProblem.java PageCache.java Stfs.java AchievementCatalog.java XexLzx.java
 *     Gow1InstallCore.java DiscListTest.java
 *   java -cp <classes> org.emergencenative.host.DiscListTest <extracted disc> <empty work folder> [quick]
 *
 * PageCache names android.* classes, so an android.jar is needed to compile (not to run). The work folder needs 7 GB.
 */
public final class DiscListTest {
    static final String SMALL = "WarGame/CookedXenon/Core.xxx", LANGUAGE = "WarGame/Localization/Coalesced.int", LIST = "WarGame/Xbox360TOC.txt";

    /** BYTE and CUT damage a file the game checks itself, LANGUAGE one that belongs to one language, OTHER and MANY one and seven it does not check. MIXED: LANGUAGE and OTHER. */
    enum Fault { NONE, BYTE, LANGUAGE, MIXED, OTHER, MANY, CUT_OTHER, CUT, FILE_GONE, LIST_GONE, LIST_BROKEN, LIST_UNREADABLE }

    /** Small listed files the game does not check itself, found in the player's own disc. */
    static final List<String> others = new ArrayList<>();

    static void findOthers(File disc) throws IOException {
        Set<String> own = Gow1InstallCore.startFiles(java.nio.file.Files.readAllBytes(new File(disc, "default.xex").toPath()));
        System.out.println(own.size() + " files the game checks itself; " + SMALL + " among them: " + own.contains(SMALL.toLowerCase(Locale.ROOT)));
        String list = new String(java.nio.file.Files.readAllBytes(new File(disc, LIST).toPath()), StandardCharsets.ISO_8859_1).replace('\\', '/').toLowerCase(Locale.ROOT);
        for (Gow1InstallCore.Entry e : new Gow1InstallCore.FolderTree(disc).list())
            if (others.size() < 7 && e.size > 2000 && e.size < 4 << 20 && list.contains("../" + e.path.toLowerCase(Locale.ROOT) + " ") && !own.contains(e.path.toLowerCase(Locale.ROOT)))
                others.add(e.path);
        Set<String> language = Gow1InstallCore.languageFiles(own);
        System.out.println(language.size() + " of them belong to one language; " + LANGUAGE + ": " + language.contains(LANGUAGE.toLowerCase(Locale.ROOT)) + ", " + SMALL + ": "
                + language.contains(SMALL.toLowerCase(Locale.ROOT)));
        if (language.size() != 19 || !language.contains(LANGUAGE.toLowerCase(Locale.ROOT)) || language.contains(SMALL.toLowerCase(Locale.ROOT)) || own.size() != 38 || !own.contains(SMALL.toLowerCase(Locale.ROOT)) || others.size() != 7) throw new IOException("the test's own files are not as expected");
    }

    /** The leaf name of whichever of the two the install meets first. */
    static String first(File disc, String a, String b) throws IOException {
        for (Gow1InstallCore.Entry e : new Damaged(disc, Fault.NONE).list()) if (e.path.equals(a) || e.path.equals(b)) return e.path.substring(e.path.lastIndexOf('/') + 1);
        return "";
    }

    static boolean hit(Fault fault, String path) {
        return fault == Fault.BYTE ? path.equals(SMALL) : fault == Fault.LANGUAGE ? path.equals(LANGUAGE) : fault == Fault.MIXED ? path.equals(LANGUAGE) || path.equals(others.get(0))
                : fault == Fault.OTHER ? path.equals(others.get(0)) : fault == Fault.MANY && others.contains(path);
    }

    static final class Damaged implements Gow1InstallCore.Tree {
        final Gow1InstallCore.Tree under;
        final Fault fault;
        Damaged(File disc, Fault fault) { under = new Gow1InstallCore.FolderTree(disc); this.fault = fault; }

        @Override public List<Gow1InstallCore.Entry> list() throws IOException {
            List<Gow1InstallCore.Entry> out = new ArrayList<>();
            for (Gow1InstallCore.Entry e : under.list()) {
                if (fault == Fault.FILE_GONE && e.path.equals(SMALL) || fault == Fault.LIST_GONE && e.path.equals(LIST)) continue;
                // The damaged file comes first, so that this case does not copy the whole disc.
                boolean cut = fault == Fault.CUT && e.path.equals(SMALL) || fault == Fault.CUT_OTHER && e.path.equals(others.get(0));
                Gow1InstallCore.Entry mine = cut ? new Gow1InstallCore.Entry(e.path, e.size - 1, e.handle) : e;
                if (e.path.equals(SMALL)) out.add(0, mine); else out.add(mine);
            }
            return out;
        }

        @Override public InputStream open(Gow1InstallCore.Entry e) throws IOException {
            boolean list = e.path.equals(LIST);
            if (list && fault == Fault.LIST_UNREADABLE && ++opened == 1) throw new IOException("test");
            InputStream in = under.open(e);
            if (!hit(fault, e.path) && !(list && fault == Fault.LIST_BROKEN)) return in;
            return new FilterInputStream(in) {
                long at;
                @Override public int read(byte[] b, int off, int len) throws IOException {
                    int n = super.read(b, off, len);
                    if (n <= 0) return n;
                    if (fault == Fault.LIST_BROKEN) java.util.Arrays.fill(b, off, off + n, (byte) '?');
                    else if (at <= 1000 && at + n > 1000) b[off + (int) (1000 - at)] ^= 1;
                    at += n;
                    return n;
                }
            };
        }
        int opened;
    }

    static int bad;

    /** Runs one install. "stop at" ends the long copies early where only their start matters. */
    static void check(File disc, File work, Fault fault, String wantCode, String wantNote, String wantWarning, boolean full) throws Exception {
        File root = new File(work, fault.name().toLowerCase(Locale.ROOT));
        root.mkdirs();
        StringBuilder notes = new StringBuilder(), warned = new StringBuilder();
        boolean[] stopped = {false};
        InstallSink sink = new InstallSink() {
            @Override public void report(int stage, long done, long total, int files, int filesTotal, String item) {
                if (!full && done > 200L << 20) stopped[0] = true;
            }
            @Override public boolean cancelled() { return stopped[0]; }
            @Override public void note(String what, String detail) { notes.append(what).append(": ").append(detail).append('\n'); }
            @Override public void warn(String code, String message, String... values) { warned.append(code).append(' ').append(String.join("|", values)).append('\n'); }
        };
        String got = "";
        long start = System.nanoTime();
        try { Gow1InstallCore.run(new Damaged(disc, fault), null, root, sink); }
        catch (InstallProblem p) { got = p.code() + " " + String.join("|", p.values()); }
        double seconds = (System.nanoTime() - start) / 1e9;
        boolean installed = new File(root, "game/default.xex").isFile();
        boolean left = new File(root, "game.installing").exists() || new File(root, "update.installing").exists();
        boolean ok = got.equals(wantCode) && (wantNote.isEmpty() ? notes.length() == 0 : notes.toString().startsWith(wantNote) && notes.indexOf("\n") == notes.length() - 1)
                && warned.toString().trim().equals(wantWarning) && installed == (full && wantCode.isEmpty()) && !left;
        if (!ok) bad++;
        System.out.printf(Locale.ROOT, "%s %-15s %6.1f s  problem [%s]  installed %b  left over %b  journal [%s]  warning [%s]%n", ok ? "PASS" : "FAIL", fault, seconds, got,
                installed, left, notes.toString().trim(), warned.toString().trim());
        Gow1InstallCore.wipe(root);
    }

    public static void main(String[] a) throws Exception {
        File disc = new File(a[0]), work = new File(a[1]);
        boolean full = a.length < 3;
        String leaf = SMALL.substring(SMALL.lastIndexOf('/') + 1);
        findOthers(disc);
        List<String> names = new ArrayList<>();
        for (Gow1InstallCore.Entry e : new Damaged(disc, Fault.MANY).list()) if (others.contains(e.path)) names.add(e.path.substring(e.path.lastIndexOf('/') + 1));
        String other = names.get(names.indexOf(others.get(0).substring(others.get(0).lastIndexOf('/') + 1)));
        check(disc, work, Fault.BYTE, "disc_file_bad " + leaf, "disc file bad: gow1: " + leaf + ", contents", "", full);
        check(disc, work, Fault.CUT, "disc_file_bad " + leaf, "disc file bad: gow1: " + leaf + ", ", "", full);
        check(disc, work, Fault.CUT_OTHER, "disc_file_bad " + other, "disc file bad: gow1: " + other + ", ", "", full);
        check(disc, work, Fault.LIST_BROKEN, "", "install unchecked: ", "", false);
        check(disc, work, Fault.LIST_UNREADABLE, "", "install unchecked: ", "", false);
        if (full) {
            check(disc, work, Fault.LANGUAGE, "", "disc files differ: gow1: 1: Coalesced.int\n", "disc_language_differs Coalesced.int|1", true);
            check(disc, work, Fault.MIXED, "", "disc files differ: gow1: 2: ", "disc_files_differ " + (first(disc, others.get(0), LANGUAGE)) + "|2", true);
            check(disc, work, Fault.OTHER, "", "disc files differ: gow1: 1: " + other + "\n", "disc_files_differ " + other + "|1", true);
            check(disc, work, Fault.MANY, "", "disc files differ: gow1: 7: " + String.join(", ", names.subList(0, 5)) + "\n", "disc_files_differ " + names.get(0) + "|7", true);
            check(disc, work, Fault.FILE_GONE, "", "", "", true);
            check(disc, work, Fault.LIST_GONE, "", "install unchecked: ", "", true);
            check(disc, work, Fault.NONE, "", "", "", true);
        }
        System.out.println(bad == 0 ? "ALL PASS" : bad + " FAILED");
        System.exit(bad == 0 ? 0 : 1);
    }
}
