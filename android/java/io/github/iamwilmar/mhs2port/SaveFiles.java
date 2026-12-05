package io.github.iamwilmar.mhs2port;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

// Settings → Saves (as the MH Rise port's): the game's save folder (<data>/save, runtime/src/nnsdk/fs.cpp), exported as a
// zip, replaced by one from a zip or a folder (backed up first), and backups restored. The port keeps the Switch's files
// (mhr_sys.sav, which says which slots are in use, and one .sav per slot), so a save from the Switch (JKSV, Checkpoint),
// Eden or Yuzu goes in as it is. A Steam slot (SteamSave) is found by its size, decrypted with whichever of the 755 keys
// opens it (no Steam ID needed) and converted; the port's own mhr_sys.sav stays, so a slot shows in the game once it has
// been saved on in the port. Exporting for Steam encrypts each slot for the Steam ID the player gives (kept in mhs2.ini).
final class SaveFiles {
    private static final int KEEP_BACKUPS = 10;
    static final String STEAM_ID = "steam_id";  // (mhs2.ini)

    private SaveFiles() {}

    static final class Zip {
        final String name;
        final byte[] bytes;
        final String message;

        Zip(String name, byte[] bytes, String message) {
            this.name = name;
            this.bytes = bytes;
            this.message = message;
        }
    }

    static File saveDir(File data) {
        return new File(data, "save");
    }

    static File backupsDir(File data) {
        return new File(data, "save_backups");
    }

    // ---- reading what was picked ----------------------------------------------------------------------------------------

    // The files of a save: by name (the last part of the path; a zip or folder with the save one or two levels down is fine)
    static final class Incoming {
        final Map<String, byte[]> files = new LinkedHashMap<>();

        void offer(String path, byte[] bytes) {
            String name = path.substring(path.lastIndexOf('/') + 1);
            if (!name.toLowerCase(Locale.ROOT).endsWith(".sav")) return;
            files.put(name, bytes);
        }
    }

    static Incoming readZip(ContentResolver cr, Uri uri) throws IOException {
        Incoming in = new Incoming();
        try (InputStream s = cr.openInputStream(uri)) {
            if (s == null) throw new IOException("can't open it");
            try (ZipInputStream z = new ZipInputStream(s)) {
                for (ZipEntry e; (e = z.getNextEntry()) != null; )
                    if (!e.isDirectory()) in.offer(e.getName().replace('\\', '/'), readAll(z));
            }
        }
        if (in.files.isEmpty()) throw new IOException("no .sav files in it");
        return in;
    }

    static Incoming readFolder(ContentResolver cr, Uri tree) throws IOException {
        Incoming in = new Incoming();
        walk(cr, tree, DocumentsContract.getTreeDocumentId(tree), 0, in);
        if (in.files.isEmpty()) throw new IOException("no .sav files in that folder");
        return in;
    }

    private static void walk(ContentResolver cr, Uri tree, String doc, int depth, Incoming in) throws IOException {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc);
        List<String[]> found = new ArrayList<>();
        try (Cursor c = cr.query(kids, new String[] {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (c != null && c.moveToNext()) found.add(new String[] {c.getString(0), c.getString(1), c.getString(2)});
        } catch (RuntimeException e) {
            throw new IOException("can't read that folder");
        }
        for (String[] k : found) {
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(k[2])) {
                if (depth < 4) walk(cr, tree, k[0], depth + 1, in);
            } else if (k[1] != null && k[1].toLowerCase(Locale.ROOT).endsWith(".sav")) {
                try (InputStream s = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, k[0]))) {
                    if (s != null) in.offer(k[1], readAll(s));
                }
            }
        }
    }

    // ---- import ---------------------------------------------------------------------------------------------------------

    // The picked save in place of this one (backed up first). Steam slots are decrypted and converted on the way.
    static String install(File data, Incoming in) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        int steam = 0, nsw = 0;
        boolean fromSteam = false;
        for (Map.Entry<String, byte[]> f : in.files.entrySet()) {
            byte[] b = f.getValue();
            if (b.length == SteamSave.PC_SIZE) {
                out.put(f.getKey(), SteamSave.toSwitch(SteamSave.decrypt(b)));
                steam++;
                fromSteam = true;
            } else if (b.length == SteamSave.SWITCH_SIZE) {
                out.put(f.getKey(), b);
                nsw++;
            }
        }
        if (!fromSteam) {  // a Switch save (or Eden's, Yuzu's, another port's): every file as it is
            out.clear();
            out.putAll(in.files);
            nsw = in.files.size() - (in.files.containsKey("mhr_sys.sav") ? 1 : 0);
        }
        if (out.isEmpty()) throw new IOException("no MH Stories 2 save in it");
        // mhr_sys.sav (which slots are in use): a Switch one comes along; with a Steam save, the port's own stays
        File here = new File(saveDir(data), "mhr_sys.sav");
        boolean keptSys = false;
        if (fromSteam) {
            out.remove("mhr_sys.sav");
            keptSys = here.isFile();
        }
        String before = backup(data);
        File dir = saveDir(data);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't write " + dir);
        for (Map.Entry<String, byte[]> f : out.entrySet()) writeFile(new File(dir, f.getKey()), f.getValue());
        clearPending(data);
        StringBuilder m = new StringBuilder();
        m.append(steam > 0 ? steam + " Steam slot(s) decrypted and converted" : nsw + " slot(s) imported");
        if (steam > 0 && nsw > 0) m.append(", ").append(nsw).append(" Switch slot(s)");
        m.append('.');
        if (fromSteam)
            m.append(keptSys ? " This save's slot list was kept: a converted slot shows if it has been saved on here."
                             : " There was no save here yet: save once on each slot in the game, then import again.");
        if (before != null) m.append(" The save before is backed up as ").append(before).append('.');
        return m.toString();
    }

    // ---- export ---------------------------------------------------------------------------------------------------------

    static Zip exportSwitch(File data) throws IOException {
        Map<String, byte[]> files = current(data);
        return new Zip("mhs2-save " + stamp() + ".zip", zip(files, "save/"),
                "Save exported (" + files.size() + " files): for the Switch (JKSV, Checkpoint), Eden or Yuzu as it is.");
    }

    // Each slot encrypted for the Steam account; mhr_sys.sav isn't converted (the Steam game keeps its own)
    static Zip exportSteam(File data, long steamId64) throws IOException {
        Map<String, byte[]> files = current(data), out = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> f : files.entrySet())
            if (f.getValue().length == SteamSave.SWITCH_SIZE) out.put(f.getKey(), SteamSave.fromSwitch(f.getValue(), steamId64));
        if (out.isEmpty()) throw new IOException("no save slot here yet");
        return new Zip("mhs2-steam-save " + stamp() + ".zip", zip(out, "remote/"),
                out.size() + " slot(s) encrypted for Steam ID " + steamId64 + ". Put them in Steam's userdata\\<id>\\1277400\\remote "
                        + "(close the game and turn off Steam Cloud for it first); keep that folder's own mhr_sys.sav, and "
                        + "save once on each slot there first.");
    }

    private static Map<String, byte[]> current(File data) throws IOException {
        File[] files = saveDir(data).listFiles(File::isFile);
        if (files == null || files.length == 0) throw new IOException("no save here yet");
        Map<String, byte[]> out = new LinkedHashMap<>();
        Arrays.sort(files);
        for (File f : files) if (!f.getName().endsWith(".tmp")) out.put(f.getName(), Files.readAllBytes(f.toPath()));
        return out;
    }

    // ---- backups --------------------------------------------------------------------------------------------------------

    static List<File> backups(File data) {
        List<File> out = new ArrayList<>();
        File[] dirs = backupsDir(data).listFiles(File::isDirectory);
        if (dirs == null) return out;
        Arrays.sort(dirs, (a, b) -> b.getName().compareTo(a.getName()));  // (newest first: the names are dates)
        out.addAll(Arrays.asList(dirs));
        return out;
    }

    // The save as it is now into a folder of its own; null if there's none. Only the last few are kept.
    static String backup(File data) throws IOException {
        File[] files = saveDir(data).listFiles(File::isFile);
        if (files == null || files.length == 0) return null;
        String name = stamp();
        File dir = new File(backupsDir(data), name);
        for (int i = 2; dir.exists(); i++) dir = new File(backupsDir(data), name + " (" + i + ")");
        if (!dir.mkdirs()) throw new IOException("can't write " + dir);
        for (File f : files) Files.copy(f.toPath(), new File(dir, f.getName()).toPath());
        List<File> all = backups(data);
        for (int i = KEEP_BACKUPS; i < all.size(); i++) Drivers.deleteTree(all.get(i));
        return dir.getName();
    }

    static String restore(File data, File backup) throws IOException {
        File[] files = backup.listFiles(File::isFile);
        if (files == null || files.length == 0) throw new IOException("that backup is empty");
        String before = backup(data);
        File dir = saveDir(data);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't write " + dir);
        for (File f : files) writeFile(new File(dir, f.getName()), Files.readAllBytes(f.toPath()));
        clearPending(data);
        return "Save from " + backup.getName() + " restored." + (before != null ? " The one before is backed up as " + before + "." : "");
    }

    // The runtime keeps the last committed files in save.bak while the game writes (fs.cpp); a mark left there would make
    // it put those back over the save just put in place
    private static void clearPending(File data) {
        new File(new File(data, "save.bak"), ".pendiente").delete();
    }

    // What the menu says about the save that's here
    static String describe(File data, boolean chinese) {
        File[] files = saveDir(data).listFiles(File::isFile);
        if (files == null || files.length == 0) return chinese ? "还没有存档。" : "No save here yet.";
        long newest = 0;
        int slots = 0;
        for (File f : files) {
            newest = Math.max(newest, f.lastModified());
            if (f.length() == SteamSave.SWITCH_SIZE) slots++;
        }
        String date = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(newest));
        return chinese ? "共有 " + slots + " 个存档栏位，上次写入于 " + date + "。"
                : "Save: " + slots + " slot(s), last written " + date + ".";
    }

    // What an import or restore said, for the next start (the game closes right after it, see GameActivity.saveOver)
    static File pendingMessage(File data) {
        return new File(data, "save_imported.txt");
    }

    // ---- files ----------------------------------------------------------------------------------------------------------

    static void write(ContentResolver cr, Uri uri, byte[] bytes) throws IOException {
        try (OutputStream o = cr.openOutputStream(uri, "wt")) {
            if (o == null) throw new IOException("can't write there");
            o.write(bytes);
        }
    }

    // Written aside and renamed: never half a save file
    private static void writeFile(File f, byte[] bytes) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(bytes);
            o.getFD().sync();
        }
        if (!tmp.renameTo(f)) {
            tmp.delete();
            throw new IOException("can't write " + f.getName());
        }
    }

    private static byte[] zip(Map<String, byte[]> files, String folder) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (Map.Entry<String, byte[]> f : files.entrySet()) {
                z.putNextEntry(new ZipEntry(folder + f.getKey()));
                z.write(f.getValue());
                z.closeEntry();
            }
        }
        return b.toByteArray();
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(new Date());
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return b.toByteArray();
    }
}
