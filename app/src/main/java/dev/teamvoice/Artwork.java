package dev.teamvoice;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import javax.net.ssl.HttpsURLConnection;

/** Server banners and device-only overrides. No image I/O runs on the voice thread. */
final class Artwork {
    private static final int MAX_REMOTE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_LOCAL_BYTES = 20 * 1024 * 1024;
    private static final ExecutorService FETCH = Executors.newFixedThreadPool(2);
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap b) { return b.getAllocationByteCount(); }
    };
    interface Target { void setImage(Bitmap image); }
    private static final Map<String, List<WeakReference<Target>>> WAITING = new HashMap<>();
    private static final LruCache<String, Long> FAILED = new LruCache<>(128);
    // A visible row can still hold an image that no longer fits in the LRU.
    private static final LruCache<String, WeakReference<Bitmap>> LIVE = new LruCache<>(256);
    private final Context context;
    private final ImageCache disk;
    private final SharedPreferences prefs;
    private final float scale;

    Artwork(Context context) {
        this.context = context.getApplicationContext();
        disk = new ImageCache(this.context);
        prefs = this.context.getSharedPreferences("artwork", Context.MODE_PRIVATE);
        scale = context.getResources().getDisplayMetrics().density;
    }

    static String serverScope(String uid) { return "header:" + uid; }

    // Listing bookmarks must not contact every server's image host. Reuse a connected
    // header (including a pending fetch), or read its last successful download offline.
    Banner forBookmark(ServerBook.Profile profile, int radius) {
        Banner banner = new Banner(radius * scale, false);
        if (profile.uid.isEmpty() || localPhoto(serverScope(profile.uid), banner)) return banner;
        String key = profile.bannerId;
        if (key.isEmpty() || bindExisting(key, banner)) return banner;
        // Rebuilding the list during sign-in can reuse this preview. A cache miss or
        // stale preview must never suppress a real download when the server opens.
        String preview = "bookmark:" + key;
        if (waitFor(preview, banner)) FILES.execute(() -> complete(preview, disk.savedBanner(key)));
        return banner;
    }

    private boolean localPhoto(String scope, Banner banner) {
        String choice = prefs.getString(scope, "");
        if (!choice.startsWith("photo-")) return false;
        if (waitFor(choice, banner)) {
            FILES.execute(() -> {
                Bitmap photo = null;
                try (InputStream in = context.openFileInput(choice)) {
                    photo = decode(in, MAX_LOCAL_BYTES);
                } catch (IOException | RuntimeException ignored) {}
                complete(choice, photo);
            });
        }
        return true;
    }

    Banner forRoom(String scope, String url, boolean selected, int radius) {
        Banner banner = new Banner(radius * scale, selected);
        if (localPhoto(scope, banner) || !isHttps(url)) return banner;
        String key = ImageCache.id(url);
        if (waitFor(key, banner)) {
            FILES.execute(() -> {
                Bitmap cached = disk.read(url, false);
                if (cached != null) {
                    complete(key, cached);
                    if (System.currentTimeMillis() - disk.file(url).lastModified() < ImageCache.REFRESH) return;
                }
                FETCH.execute(() -> {
                    Bitmap image = null;
                    try { image = fetch(url); }
                    catch (IOException | RuntimeException ignored) {}
                    if (image != null) {
                        Bitmap fresh = image;
                        FILES.execute(() -> disk.write(url, fresh));
                    }
                    if (image != null || cached == null) complete(key, image);
                });
            });
        }
        return banner;
    }

    private static boolean bindExisting(String key, Target target) {
        Bitmap loaded = CACHE.get(key);
        WeakReference<Bitmap> visible = LIVE.get(key);
        if (loaded == null && visible != null) loaded = visible.get();
        if (loaded != null) {
            target.setImage(loaded);
            return true;
        }
        List<WeakReference<Target>> pending = WAITING.get(key);
        if (pending != null) {
            pending.removeIf(ref -> ref.get() == null);
            pending.add(new WeakReference<>(target));
            return true;
        }
        return false;
    }

    private static boolean waitFor(String key, Target target) {
        if (bindExisting(key, target)) return false;
        Long last = FAILED.get(key);
        if (last != null && android.os.SystemClock.elapsedRealtime() - last < 60000) return false;
        if (WAITING.size() >= 96) return false;
        List<WeakReference<Target>> listeners = new ArrayList<>();
        listeners.add(new WeakReference<>(target));
        WAITING.put(key, listeners);
        return true;
    }

    private static void complete(String key, Bitmap image) {
        MAIN.post(() -> {
            List<WeakReference<Target>> listeners = WAITING.remove(key);
            if (image == null) {
                FAILED.put(key, android.os.SystemClock.elapsedRealtime());
                return;
            }
            FAILED.remove(key);
            CACHE.put(key, image);
            LIVE.put(key, new WeakReference<>(image));
            if (listeners == null) return;
            for (WeakReference<Target> ref : listeners) {
                Target target = ref.get();
                if (target != null) target.setImage(image);
            }
        });
    }

    void badge(String uuid, Target target) {
        String key = "ts-badge:" + uuid;
        if (!waitFor(key, target)) return;
        FILES.execute(() -> {
            Bitmap cached = disk.read(key, true);
            if (cached != null) complete(key, cached);
            else FETCH.execute(() -> {
                Bitmap image = BadgeCatalog.load(uuid);
                complete(key, image);
                if (image != null) FILES.execute(() -> disk.write(key, image));
            });
        });
    }

    void avatar(VoiceService service, String name, Target target) {
        if (name.isEmpty() || service.rooms == null) return;
        String server = service.rooms.uid;
        String key = "avatar:" + server + ":" + name;
        if (!waitFor(key, target)) return;
        List<WeakReference<Target>> request = WAITING.get(key);
        FILES.execute(() -> {
            Bitmap cached = disk.read(key, true);
            if (cached != null) complete(key, cached);
            else MAIN.post(() -> {
                if (WAITING.get(key) != request) return;
                if (service.rooms == null || !server.equals(service.rooms.uid)
                        || !service.requestAvatar(name)) {
                    WAITING.remove(key);
                    return;
                }
                MAIN.postDelayed(() -> {
                    if (WAITING.get(key) == request) complete(key, null);
                }, 75_000);
            });
        });
    }

    static void cancelAvatars(String server) {
        String prefix = "avatar:" + server + ":";
        WAITING.keySet().removeIf(key -> key.startsWith(prefix));
    }

    static void receivedAvatar(Context context, String server, String name, byte[] bytes) {
        String key = "avatar:" + server + ":" + name;
        FILES.execute(() -> {
            Bitmap image = null;
            if (bytes != null) try {
                image = decode(new java.io.ByteArrayInputStream(bytes), 1024 * 1024, true);
            } catch (IOException | RuntimeException ignored) {}
            complete(key, image);
            if (image != null) new ImageCache(context).write(key, image);
        });
    }

    static boolean isHttps(String value) {
        if (value == null || value.length() > 4096 || !value.startsWith("https://")) return false;
        try {
            URL url = new URL(value);
            return !url.getHost().isEmpty() && url.getUserInfo() == null;
        } catch (IOException invalid) { return false; }
    }

    private static Bitmap fetch(String key) throws IOException {
        URL url = new URL(key);
        for (int redirects = 0; redirects <= 3 && isHttps(url.toString()); redirects++) {
            HttpsURLConnection http = (HttpsURLConnection) url.openConnection();
            try {
                http.setInstanceFollowRedirects(false);
                http.setConnectTimeout(5000);
                http.setReadTimeout(6000);
                http.setRequestProperty("Accept", "image/*");
                int status = http.getResponseCode();
                if (status >= 300 && status < 400 && http.getHeaderField("Location") != null) {
                    url = new URL(url, http.getHeaderField("Location"));
                    continue;
                }
                if (status != 200 || http.getContentLengthLong() > MAX_REMOTE_BYTES) return null;
                try (InputStream in = http.getInputStream()) {
                    return decode(in, MAX_REMOTE_BYTES);
                }
            } finally { http.disconnect(); }
        }
        return null;
    }

    private static final class ImageBytes extends ByteArrayOutputStream {
        Bitmap decode(BitmapFactory.Options options) {
            return BitmapFactory.decodeByteArray(buf, 0, count, options);
        }
    }

    static Bitmap decode(InputStream input, int limit) throws IOException {
        return decode(input, limit, false);
    }

    static Bitmap decode(InputStream input, int limit, boolean avatar) throws IOException {
        ImageBytes buffer = new ImageBytes();
        byte[] block = new byte[16384];
        int n;
        while ((n = input.read(block)) != -1) {
            if (buffer.size() + n > limit) throw new IOException("Image exceeds size limit");
            buffer.write(block, 0, n);
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        buffer.decode(options);
        int w = options.outWidth, h = options.outHeight;
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384) throw new IOException("Invalid image");
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (w / options.inSampleSize > 2048 || h / options.inSampleSize > 1536 ||
                (long) (w / options.inSampleSize) * (h / options.inSampleSize) > 1600000) {
            options.inSampleSize *= 2;
        }
        Bitmap decoded = buffer.decode(options);
        if (decoded == null) throw new IOException("Unsupported image");
        if (avatar) {
            int side = Math.min(decoded.getWidth(), decoded.getHeight());
            Bitmap square = Bitmap.createBitmap(decoded, (decoded.getWidth()-side)/2, (decoded.getHeight()-side)/2, side, side);
            return side <= 192 ? square : Bitmap.createScaledBitmap(square, 192, 192, true);
        }
        // Keep only the center strip used by the wide header and channel rows.
        int width = decoded.getWidth();
        int height = Math.min(decoded.getHeight(), Math.max(1, width / 3));
        Bitmap strip = Bitmap.createBitmap(decoded, 0, (decoded.getHeight() - height) / 2, width, height);
        if (width <= 1440) return strip;
        return Bitmap.createScaledBitmap(strip, 1440, Math.max(1, height * 1440 / width), true);
    }

    void reset(String scope) { replace(scope, ""); }

    private void replace(String scope, String key) {
        String previous = prefs.getString(scope, "");
        prefs.edit().putString(scope, key).apply();
        if (previous.startsWith("photo-") && !previous.equals(key)) {
            CACHE.remove(previous);
            LIVE.remove(previous);
            FILES.execute(() -> context.deleteFile(previous));
        }
    }

    static byte[] profileImage(InputStream input) throws IOException {
        Bitmap square = decode(input, MAX_LOCAL_BYTES, true);
        int size = Math.min(128, square.getWidth());
        Bitmap avatar = Bitmap.createScaledBitmap(square, size, size, true);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int quality = 90; quality >= 30; quality -= 15) {
            bytes.reset();
            if (avatar.compress(Bitmap.CompressFormat.JPEG, quality, bytes) && bytes.size() <= 16 * 1024)
                return bytes.toByteArray();
        }
        throw new IOException("Avatar too large");
    }

    void importPhoto(String scope, Uri uri, Consumer<Boolean> done) {
        FILES.execute(() -> {
            String name = "photo-" + UUID.randomUUID();
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                Bitmap decoded = decode(input, MAX_LOCAL_BYTES);
                try (FileOutputStream out = context.openFileOutput(name, Context.MODE_PRIVATE)) {
                    if (!decoded.compress(Bitmap.CompressFormat.JPEG, 92, out)) throw new IOException();
                }
                MAIN.post(() -> {
                    CACHE.put(name, decoded);
                    LIVE.put(name, new WeakReference<>(decoded));
                    replace(scope, name);
                    done.accept(true);
                });
            } catch (IOException | RuntimeException e) {
                context.deleteFile(name);
                MAIN.post(() -> done.accept(false));
            }
        });
    }

    static final class Banner extends Drawable implements Target {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Path clip = new Path();
        private final Rect source;
        private final RectF dest = new RectF();
        private final float radius;
        private final boolean selected;
        private Bitmap image;
        private Shader shade;

        Banner(float radius, boolean selected) {
            this.radius = radius;
            this.selected = selected;
            source = new Rect();
        }

        @Override public void setImage(Bitmap bitmap) {
            image = bitmap;
            source.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
            layoutImage(getBounds());
            invalidateSelf();
        }

        private void layoutImage(Rect bounds) {
            if (image == null) return;
            float factor = Math.max((float) bounds.width() / source.width(),
                    (float) bounds.height() / source.height());
            float x = source.width() * factor / 2, y = source.height() * factor / 2;
            dest.set(bounds.exactCenterX() - x, bounds.exactCenterY() - y,
                    bounds.exactCenterX() + x, bounds.exactCenterY() + y);
        }

        @Override protected void onBoundsChange(Rect b) {
            layoutImage(b);
            clip.reset();
            clip.addRoundRect(b.left, b.top, b.right, b.bottom, radius, radius, Path.Direction.CW);
            shade = new LinearGradient(b.left, 0, b.right, 0,
                    new int[]{0xe810192c, 0x9a10192c, 0x1110192c, 0x3510192c, 0xd9182032},
                    new float[]{0, .33f, .57f, .75f, 1}, Shader.TileMode.CLAMP);
        }

        @Override public void draw(Canvas canvas) {
            int count = canvas.save();
            canvas.clipPath(clip);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(selected ? 0xff1a426c : 0xff1e283e);
            canvas.drawRect(getBounds(), paint);
            if (image != null) {
                canvas.drawBitmap(image, source, dest, paint);
                paint.setShader(shade);
                canvas.drawRect(getBounds(), paint);
                paint.setShader(null);
            }
            if (selected) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(radius * .28f);
                paint.setColor(0xff50a7ff);
                canvas.drawPath(clip, paint);
            }
            canvas.restoreToCount(count);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
