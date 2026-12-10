package io.github.iamwilmar.mhs2port;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

// The whole shader pack made on the phone from the game's own files, as Peanuts Native does at its build (before, only
// with tools/mhs2_shader_pack.py on a PC, whose method this is). MH Stories 2 keeps every shader in one package,
// nativeNXx64/sa/NX_64/root.arc (an MT Framework v7 archive: 8-byte header, 0x90-byte entries with a 128-byte path,
// zlib entries): ~20 000 vertex and pixel shaders. Each is a control section (0x880 bytes, magic 0x98761234, its stage
// at +0x714 and where its code's constants start and end at +0x700 / +0x704) and its code (magic 0x12345678), the code
// being the next one after the control section not taken yet (or else the last one before it); the package keeps them
// 2-byte aligned. A shader's print is FNV-1a over its code up to its constants (a vertex shader in two programs: up to
// +0x704), as the runtime prints it. They go to <data>/mhs2_shaders_game.pack (same format), a file of its own: the
// runtime appends what the game uses to mhs2_shaders.pack while it runs, so two writers never share a file. The warm-up
// reads mhs2_shaders.pack first (what this player has seen), then this one.
//
// Memory: an entry is unpacked to a file next to the pack and read mapped (no copy on the Java heap); only the places of
// the magics are kept (a few hundred KB).
final class ShaderPackBuilder {
    private ShaderPackBuilder() {}

    static final String MARKER = "shader_pack_built.txt";  // what the last build did (and that it ran: once by itself)
    private static final int CONTROL = 0x880, CONTROL_MAGIC = 0x98761234, CODE_MAGIC = 0x12345678,
            COMPUTE_MAGIC = 0x12345679, HEADER = 0x30;

    // What the build is at: a line of text and how far (0..100, by the package's bytes: half unpacking an entry, half
    // finding its shaders); cancelled() stops it (ShaderPackDialog's Skip / Cancel)
    interface Progress {
        void at(String what, int percent);

        default boolean cancelled() {
            return false;
        }
    }

    static final class Cancelled extends IOException {
        Cancelled() {
            super("cancelled");
        }
    }

    // The game's romfs folder, from rutas.txt (the start screen writes it); null if it isn't there
    static File romfs(File data) {
        try {
            for (String line : Files.readAllLines(new File(data, "rutas.txt").toPath(), StandardCharsets.UTF_8))
                if (line.startsWith("romfs=")) {
                    File f = new File(line.substring(6).trim());
                    return f.isDirectory() ? f : null;
                }
        } catch (IOException ignored) {
        }
        File f = new File(data, "romfs");
        return f.isDirectory() ? f : null;
    }

    static File packageFile(File romfs) {
        return new File(romfs, "nativeNXx64/sa/NX_64/root.arc");
    }

    // Once by itself (GameActivity, in the background): when the game files are found and it never ran
    static boolean wanted(File data) {
        File romfs = romfs(data);
        return !new File(data, MARKER).exists() && romfs != null && packageFile(romfs).isFile();
    }

    /** Builds and merges; returns what it did, in words (also written to the marker) */
    static String build(File data, Progress progress) throws IOException {
        File romfs = romfs(data);
        if (romfs == null) throw new IOException("the game files (romfs) aren't set yet");
        File arc = packageFile(romfs);
        if (!arc.isFile()) throw new IOException("no " + arc.getPath() + " in the game files");
        long start = System.currentTimeMillis();
        File work = new File(data, "shader_pack_build.tmp"), pack = new File(data, ShaderPack.GAME + ".build");
        int programs = 0, unique = 0;
        try {
            progress.at("Reading the game's shader package…", 0);
            Set<Long> seen = new HashSet<>();
            int count = 0;
            Entry[] all = entries(arc);
            long total = 0, before = 0;
            for (Entry e : all) total += Math.max(e.packed, 0);
            final long whole = Math.max(total, 1);
            try (RandomAccessFile out = new RandomAccessFile(pack, "rw")) {
                out.setLength(0);
                out.write(new byte[] {'R', 'S', 'P', 'K', 1, 0, 0, 0, 0, 0, 0, 0});
                for (Entry e : all) {
                    if (e.packed <= 0) continue;
                    if (progress.cancelled()) throw new Cancelled();
                    if (data.getUsableSpace() < 3L * e.size + (64L << 20))
                        throw new IOException("not enough free space for the shader package (" + (e.size >> 20) + " MB)");
                    final long base = before;
                    final String name = e.name;
                    unpack(arc, e, work, progress, read -> (int) ((base + read / 2) * 100 / whole), name);
                    before += e.packed;
                    final long half = before - e.packed / 2;
                    try (RandomAccessFile in = new RandomAccessFile(work, "r"); FileChannel ch = in.getChannel()) {
                        long length = ch.size();
                        if (length < CONTROL || length > Integer.MAX_VALUE) continue;
                        MappedByteBuffer m = ch.map(FileChannel.MapMode.READ_ONLY, 0, length);
                        m.order(ByteOrder.LITTLE_ENDIAN);
                        int[] controls = find(m, CONTROL_MAGIC, null);
                        if (controls.length == 0) continue;
                        progress.at(String.format(Locale.ROOT, "Finding shaders in %s (%d)…", e.name, controls.length),
                                (int) (half * 100 / whole));
                        int[] codes = find(m, CODE_MAGIC, find(m, COMPUTE_MAGIC, null));
                        Arrays.sort(codes);
                        boolean[] used = new boolean[codes.length];
                        byte[] control = new byte[CONTROL];
                        for (int k = 0; k < controls.length; k++) {
                            int at = controls[k];
                            if ((k & 255) == 255) {
                                if (progress.cancelled()) throw new Cancelled();
                                progress.at(String.format(Locale.ROOT, "Finding shaders in %s (%d of %d)…", e.name, k + 1,
                                        controls.length), (int) ((half + (e.packed - e.packed / 2) * (k + 1L) / controls.length) * 100 / whole));
                            }
                            if ((long) at + CONTROL > length) continue;
                            int stage = m.getInt(at + 0x714);
                            long size = Math.max(m.getInt(at + 0x700) & 0xFFFFFFFFL, m.getInt(at + 0x704) & 0xFFFFFFFFL);
                            if (stage < 0 || stage > 5 || size == 0 || size > 0x110000) continue;
                            int code = pick(codes, used, at, (int) size, length);
                            if (code < 0) continue;
                            int n = (int) Math.min(size, length - code);
                            programs++;
                            m.position(at);
                            m.get(control);
                            long print = print(control, m, code, n);
                            if (print == 0 || !seen.add(print)) continue;
                            byte[] body = new byte[n];
                            m.position(code);
                            m.get(body);
                            ByteBuffer head = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
                            head.putLong(print).putInt(stage).putInt(n);
                            out.write(head.array());
                            out.write(control);
                            out.write(body);
                            count++;
                        }
                    }
                }
                out.seek(8);
                out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(count).array());
            }
            unique = count;
            if (unique == 0) throw new IOException("no shaders found in " + arc.getName());
            File game = new File(data, ShaderPack.GAME);
            Files.move(pack.toPath(), game.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            String done = String.format(Locale.ROOT, "%d shaders from the game files (%d programs, %.0f MB) in %d s", unique,
                    programs, game.length() / 1048576.0, (System.currentTimeMillis() - start) / 1000);
            writeMarker(data, done);
            progress.at("Done", 100);
            return done;
        } catch (Cancelled e) {
            // (the pack made before, if any, stays; the start screen doesn't ask again: Settings makes it)
            writeMarker(data, "skipped (make it in Settings -> Shader pack)");
            throw e;
        } catch (IOException | RuntimeException e) {
            writeMarker(data, "failed: " + e.getMessage());
            throw e instanceof IOException ? (IOException) e : new IOException(e.toString(), e);
        } finally {
            work.delete();
            pack.delete();
        }
    }

    private static void writeMarker(File data, String text) {
        try {
            Files.write(new File(data, MARKER).toPath(), (text + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    // ---- the archive ----

    static final class Entry {
        String name;
        long packed, size, offset;
    }

    static Entry[] entries(File arc) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(arc, "r")) {
            byte[] head = new byte[8];
            f.readFully(head);
            if (head[0] != 'A' || head[1] != 'R' || head[2] != 'C' || head[3] != 0)
                throw new IOException(arc.getName() + " isn't an MT Framework archive this reads");
            int count = (head[6] & 0xFF) | (head[7] & 0xFF) << 8;
            byte[] table = new byte[count * 0x90];
            f.readFully(table);
            ByteBuffer t = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN);
            Entry[] out = new Entry[count];
            long length = f.length();
            for (int i = 0; i < count; i++) {
                int at = i * 0x90, n = 0;
                while (n < 128 && table[at + n] != 0) n++;
                Entry e = new Entry();
                e.name = new String(table, at, n, StandardCharsets.ISO_8859_1);
                e.packed = t.getInt(at + 132) & 0xFFFFFFFFL;
                e.size = t.getInt(at + 136) & 0x1FFFFFFFL;
                e.offset = t.getInt(at + 140) & 0xFFFFFFFFL;
                if (e.offset + e.packed > length) throw new IOException(arc.getName() + " is cut short");
                out[i] = e;
            }
            return out;
        }
    }

    // The entry into to; progress every MB of the package read (percent from the bytes read so far)
    private static void unpack(File arc, Entry e, File to, Progress progress, java.util.function.LongToIntFunction percent,
                               String name) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(arc, "r"); OutputStream out = new FileOutputStream(to)) {
            f.seek(e.offset);
            InputStream raw = new BufferedInputStream(new InputStream() {
                long left = e.packed;

                @Override
                public int read() throws IOException {
                    if (left <= 0) return -1;
                    left--;
                    return f.read();
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (left <= 0) return -1;
                    int n = f.read(b, off, (int) Math.min(len, left));
                    if (n > 0) left -= n;
                    return n;
                }
            }, 1 << 16);
            raw.mark(2);
            int first = raw.read();
            raw.reset();
            boolean zlib = first == 0x78 || e.packed != e.size;
            InputStream in = zlib ? new InflaterInputStream(raw, new Inflater(), 1 << 16) : raw;
            byte[] buf = new byte[1 << 16];
            long next = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                long read = Math.min(Math.max(f.getFilePointer() - e.offset, 0), e.packed);  // (of the package, read ahead)
                if (read >= next) {
                    next = read + (1 << 20);
                    if (progress.cancelled()) throw new Cancelled();
                    progress.at(String.format(Locale.ROOT, "Unpacking %s (%d of %d MB)…", name, read >> 20, e.packed >> 20),
                            percent.applyAsInt(read));
                }
            }
        }
    }

    // ---- programs ----

    /** Every byte offset the 32-bit word is at (any alignment), with `also`'s offsets added */
    static int[] find(ByteBuffer m, int magic, int[] also) {
        int[] out = also != null ? Arrays.copyOf(also, Math.max(16, also.length * 2)) : new int[1024];
        int n = also != null ? also.length : 0;
        int limit = m.limit() - 3;
        byte b0 = (byte) magic, b1 = (byte) (magic >>> 8), b2 = (byte) (magic >>> 16), b3 = (byte) (magic >>> 24);
        for (int i = 0; i < limit; i++) {
            if (m.get(i) != b0 || m.get(i + 1) != b1 || m.get(i + 2) != b2 || m.get(i + 3) != b3) continue;
            if (n == out.length) out = Arrays.copyOf(out, n * 2);
            out[n++] = i;
        }
        return Arrays.copyOf(out, n);
    }

    /** The code for the control section at `at`: the next code after it not taken yet, or else the last one before it */
    static int pick(int[] codes, boolean[] used, int at, int size, long length) {
        int k = Arrays.binarySearch(codes, at + 1);
        if (k < 0) k = -k - 1;
        while (k < codes.length && (used[k] || (long) codes[k] + size > length)) k++;
        if (k < codes.length) {
            used[k] = true;
            return codes[k];
        }
        k = Arrays.binarySearch(codes, at);
        k = k < 0 ? -k - 2 : k - 1;
        while (k >= 0 && (used[k] || codes[k] + size > at)) k--;
        if (k >= 0) {
            used[k] = true;
            return codes[k];
        }
        return -1;
    }

    private static int u32(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16 | (b[at + 3] & 0xFF) << 24;
    }

    /** How much of the code the print covers (0: none) */
    static long printLength(byte[] control) {
        long stage = u32(control, 0x714) & 0xFFFFFFFFL, first = u32(control, 0x748) & 0xFFFFFFFFL,
                second = u32(control, 0x754) & 0xFFFFFFFFL, secondSize = u32(control, 0x758) & 0xFFFFFFFFL,
                total = u32(control, 0x704) & 0xFFFFFFFFL;
        boolean dual = stage == 0 && first == HEADER && second > first && secondSize != 0 && second + secondSize <= total
                && total <= 0x100000;
        if (dual) return total;
        long begin = u32(control, 0x700) & 0xFFFFFFFFL;
        return begin <= 0x100000 ? begin : 0;
    }

    static long print(byte[] control, ByteBuffer m, int code, int available) {
        long n = printLength(control);
        if (n == 0 || n > available) return 0;
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < n; i++) h = (h ^ (m.get(code + i) & 0xFF)) * 0x100000001b3L;
        return h;
    }
}
