package dev.teamvoice;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;

/** Bounded, disposable Android cache. Only decoded, resized images are written. */
final class ImageCache {
    static final long REFRESH = 6 * 60 * 60 * 1000L;
    private static final long LIMIT = 48L * 1024 * 1024;
    private final File folder;

    ImageCache(Context context) { folder = new File(context.getCacheDir(), "media"); }

    File file(String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return new File(folder, java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hash));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    Bitmap read(String key, boolean avatar) {
        try (FileInputStream in = new FileInputStream(file(key))) {
            return Artwork.decode(in, 5 * 1024 * 1024, avatar);
        } catch (IOException | RuntimeException e) { return null; }
    }

    void write(String key, Bitmap image) {
        if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) return;
        File tmp = null;
        try {
            tmp = File.createTempFile("tmp", ".part", folder);
            try (FileOutputStream stream = new FileOutputStream(tmp)) {
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, stream)) return;
            }
            Files.move(tmp.toPath(), file(key).toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            File[] files = folder.listFiles(f -> !f.getName().endsWith(".part"));
            if (files == null) return;
            Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            long size = 0;
            for (File f : files) {
                size += f.length();
                if (size > LIMIT) Files.deleteIfExists(f.toPath());
            }
        } catch (IOException | RuntimeException ignored) {
            // Eviction and low storage must not interrupt a call.
        } finally {
            if (tmp != null && tmp.exists()) tmp.delete();
        }
    }
}
