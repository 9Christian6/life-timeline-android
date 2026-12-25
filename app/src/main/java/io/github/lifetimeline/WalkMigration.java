package io.github.lifetimeline;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.ZipFile;

final class WalkMigration {
    static final String PENDING = "location-tracker-migration.zip";
    static final String RECEIPT = "location-tracker-migration-receipt.json";
    private static final long FILE_LIMIT = 16L * 1024 * 1024;

    private WalkMigration() {}

    static boolean importBackup(Context context, Path external) throws IOException, JSONException {
        if (external == null) return false;
        Path receipt = external.resolve(RECEIPT);
        if (Files.isRegularFile(receipt)) makeUsbReadable(receipt);
        Path source = external.resolve(PENDING);
        if (!Files.isRegularFile(source)) return false;
        Path walks = context.getFilesDir().toPath().resolve("walks");
        Files.createDirectories(walks);
        JSONObject verified = new JSONObject();

        try (ZipFile zip = new ZipFile(source.toFile())) {
            JSONObject manifest = readJson(zip, "manifest.json");
            JSONObject settings = readJson(zip, "settings.json");
            if (manifest.length() == 0) throw new IOException("The walk backup is empty");

            for (var names = manifest.keys(); names.hasNext();) {
                String filename = names.next();
                if (!TrackStore.validName(filename)) throw new IOException("Invalid recording filename");
                String expected = manifest.getString(filename);
                Path destination = walks.resolve(filename);
                if (!Files.exists(destination)) copyRecording(zip, filename, expected, destination);
                if (!expected.equals(digest(destination))) throw new IOException("Existing recording differs from backup");
                verified.put(filename, expected);
            }

            restorePreferences(context, settings, "walk_merges");
            restorePreferences(context, settings, "walk_settings");
            restorePreferences(context, settings, "calendar_export");
            restorePreferences(context, settings, "calendar_exported_walks");
        }

        Path pendingReceipt = Files.createTempFile(external, ".walk-migration-", ".json");
        try {
            Files.write(pendingReceipt, verified.toString().getBytes(StandardCharsets.UTF_8));
            makeUsbReadable(pendingReceipt);
            Files.move(pendingReceipt, receipt, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            Files.delete(source);
        } finally {
            Files.deleteIfExists(pendingReceipt);
        }
        return true;
    }

    static void makeUsbReadable(Path file) throws IOException {
        Files.setPosixFilePermissions(file, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.GROUP_READ));
    }

    private static JSONObject readJson(ZipFile zip, String filename) throws IOException, JSONException {
        var entry = zip.getEntry(filename);
        if (entry == null || entry.isDirectory()) throw new IOException("Backup is missing settings or checksums");
        try (var input = zip.getInputStream(entry); var output = new ByteArrayOutputStream()) {
            copy(input, output);
            return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private static void copyRecording(ZipFile zip, String filename, String expected, Path destination)
            throws IOException {
        var entry = zip.getEntry("walks/" + filename);
        if (entry == null || entry.isDirectory()) throw new IOException("Backup is missing a recording");
        Path staged = Files.createTempFile(destination.getParent(), ".walk-migration-", ".tmp");
        try {
            try (var input = zip.getInputStream(entry); var output = Files.newOutputStream(staged)) {
                copy(input, output);
            }
            if (!expected.equals(digest(staged))) throw new IOException("Recording checksum does not match");
            Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void copy(InputStream input, java.io.OutputStream output) throws IOException {
        byte[] buffer = new byte[16384];
        long total = 0;
        for (int count; (count = input.read(buffer)) != -1;) {
            total += count;
            if (total > FILE_LIMIT) throw new IOException("A migration entry exceeds the import limit");
            output.write(buffer, 0, count);
        }
    }

    private static String digest(Path file) throws IOException {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(file)) {
                byte[] buffer = new byte[16384];
                for (int count; (count = input.read(buffer)) != -1;) hash.update(buffer, 0, count);
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : hash.digest()) {
                hex.append(Character.forDigit((value >> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void restorePreferences(Context context, JSONObject settings, String name)
            throws IOException, JSONException {
        JSONObject source = settings.optJSONObject(name);
        if (source == null) return;
        SharedPreferences target = context.getSharedPreferences(name, Context.MODE_PRIVATE);
        if (name.equals("calendar_export") && !target.getAll().isEmpty()) return;
        SharedPreferences.Editor editor = target.edit();
        for (var keys = source.keys(); keys.hasNext();) {
            String key = keys.next();
            if (target.contains(key)) continue;
            Object value = source.get(key);
            switch (name) {
                case "walk_merges" -> {
                    if (TrackStore.validName(key) && value instanceof String group) editor.putString(key, group);
                }
                case "walk_settings" -> {
                    if (key.equals("detection_requested") && value instanceof Boolean enabled) editor.putBoolean(key, enabled);
                }
                case "calendar_exported_walks" -> {
                    if (TrackStore.validName(key) && Boolean.TRUE.equals(value)) editor.putBoolean(key, true);
                }
                case "calendar_export" -> {
                    switch (key) {
                        case "id", "since" -> {
                            if (value instanceof Number number) editor.putLong(key, number.longValue());
                        }
                        case "account", "type", "name", "caldav_url", "caldav_user" -> {
                            if (value instanceof String text) editor.putString(key, text);
                        }
                    }
                }
            }
        }
        if (!editor.commit()) throw new IOException("Could not save migrated settings");
    }
}
