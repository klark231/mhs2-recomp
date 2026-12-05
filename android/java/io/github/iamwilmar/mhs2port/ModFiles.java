package io.github.iamwilmar.mhs2port;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

// The mods folder, as Eden lays out a game's add-ons (as the MH Rise port's): <data>/mods/<name>/romfs/... (files that
// replace the game's, runtime/src/nnsdk/fs.cpp) and <data>/mods/<name>/cheats/<build id>.txt (Atmosphere cheats,
// cheats.cpp). A folder whose name starts with '#' is turned off. MH Stories 2 is an MT Framework game: its files are
// .arc archives (and a few loose ones) under nativeNXx64/ in the romfs, so a Switch mod is that tree with the .arc files
// it replaces. A PC mod is the same kind of tree under nativeDX11x64/ (or nativePC/, for Stracker's bootleg-nativepc,
// which layers .arc files over the PC game's by the same relative paths): it's taken onto nativeNXx64/ as well. Its data
// (tables, text, models) is the same format; its textures are the PC's, so a texture mod may not show right.
final class ModFiles {
    private ModFiles() {}

    static final String NATIVE = "nativeNXx64";

    static final class Mod {
        String name;      // without the '#'
        File dir;
        boolean on;
        boolean romfs, cheats;
    }

    static final class Cheat {
        String name;
        boolean master;
        String key;  // its switch in mhs2.ini (cheat_<hash>), the same one cheats.cpp reads
    }

    static File modsDir(File data) {
        return new File(data, "mods");
    }

    static List<Mod> list(File data) {
        List<Mod> out = new ArrayList<>();
        File[] dirs = modsDir(data).listFiles(File::isDirectory);
        if (dirs == null) return out;
        Arrays.sort(dirs, (a, b) -> bare(a.getName()).compareToIgnoreCase(bare(b.getName())));
        for (File d : dirs) {
            if (d.getName().startsWith(".")) continue;
            Mod m = new Mod();
            m.dir = d;
            m.on = !d.getName().startsWith("#");
            m.name = bare(d.getName());
            m.romfs = new File(d, "romfs").isDirectory();
            m.cheats = new File(d, "cheats").isDirectory();
            out.add(m);
        }
        return out;
    }

    private static String bare(String name) {
        return name.startsWith("#") ? name.substring(1) : name;
    }

    // On or off: the folder gets or loses its '#'
    static synchronized boolean setOn(Mod m, boolean on) {
        File to = new File(m.dir.getParentFile(), (on ? "" : "#") + m.name);
        if (to.equals(m.dir)) return true;
        if (to.exists() || !m.dir.renameTo(to)) return false;
        m.dir = to;
        m.on = on;
        return true;
    }

    static synchronized boolean delete(Mod m) {
        return deleteTree(m.dir);
    }

    private static boolean deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null)
            for (File k : kids) deleteTree(k);
        return f.delete();
    }

    // main's build ID (the first 8 bytes of the module ID in its NSO header, +0x40), the name cheat files go by.
    // null if the game's exefs isn't where rutas.txt says.
    static String buildId(File data) {
        File main = new File(exefs(data), "main");
        try (RandomAccessFile f = new RandomAccessFile(main, "r")) {
            byte[] id = new byte[8];
            f.seek(0x40);
            f.readFully(id);
            StringBuilder b = new StringBuilder();
            for (byte x : id) b.append(String.format(Locale.ROOT, "%02X", x & 0xFF));
            return b.toString();
        } catch (IOException e) {
            return null;
        }
    }

    // The exefs folder: rutas.txt's exefs= line (the start screen writes it), else <data>/exefs
    private static File exefs(File data) {
        try {
            for (String line : Files.readAllLines(new File(data, "rutas.txt").toPath(), StandardCharsets.UTF_8)) {
                String l = line.trim();
                if (l.startsWith("exefs=")) return new File(l.substring(6).trim());
            }
        } catch (IOException ignored) {
            // (no rutas.txt: the default place)
        }
        return new File(data, "exefs");
    }

    // The cheat files of a mod for this build (the others are for another game version and don't run)
    static List<File> cheatFiles(Mod m, String buildId) {
        List<File> out = new ArrayList<>();
        File[] files = new File(m.dir, "cheats").listFiles();
        if (files == null || buildId == null) return out;
        Arrays.sort(files);
        for (File f : files) {
            String n = f.getName();
            if (n.toLowerCase(Locale.ROOT).endsWith(".txt") && n.length() >= 20 && n.substring(0, 16).equalsIgnoreCase(buildId))
                out.add(f);
        }
        return out;
    }

    // The mod's cheat files that are for another build
    static int otherBuilds(Mod m, String buildId) {
        File[] files = new File(m.dir, "cheats").listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".txt"));
        return files == null ? 0 : files.length - cheatFiles(m, buildId).size();
    }

    static List<Cheat> cheats(Mod m, File file) {
        List<Cheat> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                String l = line.trim();
                if (l.isEmpty() || (l.charAt(0) != '[' && l.charAt(0) != '{')) continue;
                int end = l.indexOf(l.charAt(0) == '[' ? ']' : '}');
                Cheat c = new Cheat();
                c.name = (end < 0 ? l.substring(1) : l.substring(1, end)).trim();
                c.master = l.charAt(0) == '{';
                c.key = key(m.name, c.name);
                out.add(c);
            }
        } catch (IOException ignored) {
            // (unreadable: no cheats)
        }
        return out;
    }

    // FNV-1a of "mod/name" in UTF-8, as cheats.cpp does
    static String key(String mod, String cheat) {
        int h = 0x811c9dc5;
        for (byte b : (mod + "/" + cheat).getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xFF;
            h *= 0x01000193;
        }
        return String.format(Locale.ROOT, "cheat_%08x", h);
    }

    // ---- importing ------------------------------------------------------------------------------------------------------

    static String displayName(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (RuntimeException ignored) {
            // (no name: the caller makes one up)
        }
        return null;
    }

    private static String folderName(String file, String fallback) {
        String n = file != null ? file : fallback;
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        n = n.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        while (n.startsWith("#") || n.startsWith(".")) n = n.substring(1);
        return n.isEmpty() ? fallback : n;
    }

    private static File freeDir(File data, String name) {
        File d = new File(modsDir(data), name);
        for (int i = 2; d.exists() || new File(modsDir(data), "#" + d.getName()).exists(); i++)
            d = new File(modsDir(data), name + " (" + i + ")");
        return d;
    }

    // A mod from a .zip, as Eden takes it: whatever is under a romfs/ folder (at any depth: the archive may wrap the mod
    // in a folder of its own, or a title ID folder), a nativeNXx64/ tree on its own (put under romfs/), and cheats/*.txt.
    // Returns what was added; the folder made is in lastImported.
    static volatile File lastImported;

    static synchronized String importZip(ContentResolver cr, Uri uri, File data) throws IOException {
        String filename = displayName(cr, uri);
        if (filename != null && !filename.toLowerCase(Locale.ROOT).endsWith(".zip"))
            throw new IOException("only .zip archives for now (unpack a 7z or RAR and zip it, or copy its folder into mods/)");
        File mods = modsDir(data);
        Files.createDirectories(mods.toPath());
        File work = Files.createTempDirectory(mods.toPath(), ".import-").toFile();
        int files = 0, cheats = 0;
        boolean pc = false;
        try {
            try (InputStream s = cr.openInputStream(uri)) {
                if (s == null) throw new IOException("can't open it");
                try (ZipInputStream z = new ZipInputStream(s)) {
                    for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                        if (e.isDirectory()) continue;
                        String path = e.getName().replace('\\', '/');
                        if (path.contains("../")) throw new IOException("the archive has a path that leaves its folder");
                        String target = place(path);
                        if (target == null) continue;
                        String low = path.toLowerCase(Locale.ROOT);
                        pc |= low.contains("nativepc/") || low.contains("nativedx11x64/");
                        File out = new File(work, target);
                        Files.createDirectories(out.getParentFile().toPath());
                        Files.copy(z, out.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        if (target.startsWith("cheats/")) cheats++;
                        else files++;
                    }
                }
            }
            if (files + cheats == 0)
                throw new IOException("nothing for the game in it (no romfs/, " + NATIVE + "/, nativePC/, nativeDX11x64/ or "
                        + "cheats/ folder)");
            File dest = freeDir(data, folderName(filename, "Mod"));
            if (!work.renameTo(dest)) throw new IOException("can't make " + dest.getName());
            work = null;
            lastImported = dest;
            StringBuilder m = new StringBuilder(dest.getName()).append(": ");
            if (files > 0) m.append(files).append(" game file(s)");
            if (cheats > 0) m.append(files > 0 ? ", " : "").append(cheats).append(" cheat file(s)");
            if (pc) m.append(" (a PC mod, put on the Switch game's paths: its data works the same, its textures may not)");
            return m.toString();
        } finally {
            if (work != null) deleteTree(work);
        }
    }

    // Where an archive's file goes in the mod's folder; null if it isn't something the Switch game uses
    private static String place(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        int r = lower.indexOf("romfs/");
        if (r >= 0 && (r == 0 || lower.charAt(r - 1) == '/')) return "romfs/" + path.substring(r + 6);
        int n = lower.indexOf(NATIVE.toLowerCase(Locale.ROOT) + "/");
        if (n >= 0 && (n == 0 || lower.charAt(n - 1) == '/')) return "romfs/" + NATIVE + path.substring(n + NATIVE.length());
        for (String pc : new String[] {"nativepc/", "nativedx11x64/"}) {
            int p = lower.indexOf(pc);
            if (p >= 0 && (p == 0 || lower.charAt(p - 1) == '/')) return "romfs/" + NATIVE + "/" + path.substring(p + pc.length());
        }
        int c = lower.indexOf("cheats/");
        if (c >= 0 && (c == 0 || lower.charAt(c - 1) == '/') && lower.endsWith(".txt")) return "cheats/" + path.substring(c + 7);
        return null;
    }

    // One cheat file (.txt), into a mod of its own name: mods/<name>/cheats/<build id>.txt. A file named after another
    // build ID is for another version of the game, and isn't taken.
    static String importCheats(ContentResolver cr, Uri uri, File data) throws IOException {
        String id = buildId(data);
        if (id == null) throw new IOException("can't read the game's build ID");
        String filename = displayName(cr, uri);
        String base = filename != null ? filename.replaceAll("(?i)\\.txt$", "") : "Cheats";
        if (base.matches("(?i)[0-9a-f]{16}") && !base.equalsIgnoreCase(id))
            throw new IOException("it's for build " + base.toUpperCase(Locale.ROOT) + ", and this game is " + id);
        byte[] bytes;
        try (InputStream s = cr.openInputStream(uri)) {
            if (s == null) throw new IOException("can't open it");
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[1 << 14];
            for (int n; (n = s.read(buf)) > 0; ) b.write(buf, 0, n);
            bytes = b.toByteArray();
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!text.contains("[")) throw new IOException("no cheats in it ([name] lines)");
        File dest = freeDir(data, base.matches("(?i)[0-9a-f]{16}") ? "Cheats" : folderName(base, "Cheats"));
        File dir = new File(dest, "cheats");
        Files.createDirectories(dir.toPath());
        Files.write(new File(dir, id + ".txt").toPath(), bytes);
        return dest.getName();
    }

    // A cheat file written in the menu's editor: mods/<mod>/cheats/<build id>.txt, created with its folder if needed
    static File cheatFile(File data, String mod) {
        String id = buildId(data);
        return id == null ? null : new File(new File(new File(modsDir(data), mod), "cheats"), id + ".txt");
    }
}
