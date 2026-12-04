package io.github.iamwilmar.mhs2port;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// <data>/mhs2.ini: the app's own choices (how the touch controls are drawn, the cutout...), one "name = value" per line.
// The game's switches stay what the runtime has always read: an empty file with the switch's name in the data folder
// (runtime/src/nnsdk/nvn/flags.h, checked once a second), so the settings menu writes those as files (Switches below).
final class Ini {
    static final String NAME = "mhs2.ini";
    private static final String HEADER = "# MH Stories 2 port settings, written by the settings menu. name = value; 1 is on.";

    private final File folder;
    private final LinkedHashMap<String, String> values = new LinkedHashMap<>();

    Ini(File folder) {
        this.folder = folder;
        load();
    }

    // Again before each change, in case something else edited the file.
    private void load() {
        values.clear();
        if (folder == null) return;
        try {
            for (String line : Files.readAllLines(new File(folder, NAME).toPath(), StandardCharsets.UTF_8)) {
                String l = line.trim();
                int eq = l.indexOf('=');
                if (l.isEmpty() || l.startsWith("#") || l.startsWith(";") || l.startsWith("[") || eq <= 0) continue;
                values.put(l.substring(0, eq).trim(), l.substring(eq + 1).trim());
            }
        } catch (IOException ignored) {
            // (not there yet)
        }
    }

    String get(String name) {
        return values.get(name);
    }

    // On in the ini, or (when the ini doesn't name it) an empty file of that name is there.
    boolean on(String name) {
        String v = values.get(name);
        if (v == null) return folder != null && new File(folder, name).exists();
        if (v.equals("on") || v.equals("true") || v.equals("yes")) return true;
        try {
            return Float.parseFloat(v) != 0f;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // null or empty removes the line.
    void set(String name, String value) {
        load();
        if (value == null || value.isEmpty()) values.remove(name);
        else values.put(name, value);
        save();
    }

    void setOn(String name, boolean on) {
        set(name, on ? "1" : null);
    }

    // Everything back to the defaults: the ini goes, and so do the given switch files.
    void reset(String[] switches) {
        values.clear();
        if (folder == null) return;
        new File(folder, NAME).delete();
        for (String name : switches) new File(folder, name).delete();
    }

    private void save() {
        if (folder == null) return;
        StringBuilder out = new StringBuilder(HEADER).append('\n');
        for (Map.Entry<String, String> e : values.entrySet()) out.append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
        File tmp = new File(folder, NAME + ".tmp");
        try {
            Files.write(tmp.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), new File(folder, NAME).toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
            // (storage refused: the row shows the old value next time)
            tmp.delete();
        }
    }

    // ---- the game's switches: empty files in the data folder -------------------------------------------------------

    static boolean fileOn(File folder, String name) {
        return folder != null && name != null && new File(folder, name).exists();
    }

    static void setFile(File folder, String name, boolean on) {
        if (folder == null || name == null) return;
        File f = new File(folder, name);
        try {
            if (on) {
                if (!f.exists()) f.createNewFile();
            } else {
                f.delete();
            }
        } catch (IOException ignored) {
            // (storage refused: the row shows the old value next time)
        }
    }

    // The driver's environment ("env.NAME = value" lines, set before the GPU driver loads: runtime/src/nnsdk/nvn/vk.cpp)
    List<String> env() {
        load();
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : values.entrySet())
            if (e.getKey().startsWith("env.")) out.add(e.getKey().substring(4) + "=" + e.getValue());
        return out;
    }

    void setEnv(List<String> list) {
        load();
        values.keySet().removeIf(k -> k.startsWith("env."));
        for (String l : list) {
            int eq = l.indexOf('=');
            if (eq > 0) values.put("env." + l.substring(0, eq).trim(), l.substring(eq + 1).trim());
        }
        save();
    }
}
