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
    // Strip boundaries in the bundled panorama atlas, excluding separator pixels.
    private static final int[] TOP = {0, 182, 355, 526, 690, 845};
    private static final int[] BOTTOM = {179, 352, 523, 687, 842, 1024};
    static final int COUNT = TOP.length;
    private static final int MAX_REMOTE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_LOCAL_BYTES = 20 * 1024 * 1024;
    private static final ExecutorService FETCH = Executors.newFixedThreadPool(2);
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap b) { return b.getAllocationByteCount(); }
    };
    private static final Map<String, List<WeakReference<Banner>>> WAITING = new HashMap<>();
    private static final LruCache<String, Long> FAILED = new LruCache<>(80);
    private static Bitmap atlas;
    private final Context context;
    private final SharedPreferences prefs;
    private final float scale;

    Artwork(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences("artwork", Context.MODE_PRIVATE);
        scale = context.getResources().getDisplayMetrics().density;
        if (atlas == null) atlas = BitmapFactory.decodeResource(context.getResources(), R.drawable.landscapes);
    }

    Banner builtIn(int strip, int radius) { return new Banner(strip, radius * scale, false); }

    Banner forRoom(String scope, String url, int fallback, boolean selected, int radius) {
        String choice = prefs.getString(scope, "");
        if (choice.startsWith("theme:")) {
            return new Banner(Integer.parseInt(choice.substring(6)), radius * scale, selected);
        }
        Banner banner = new Banner(fallback, radius * scale, selected);
        boolean local = choice.startsWith("photo-");
        String key = local ? choice : url;
        if (!local && !isHttps(url)) return banner;
        Bitmap loaded = CACHE.get(key);
        if (loaded != null) {
            banner.setImage(loaded);
            return banner;
        }
        Long last = FAILED.get(key);
        if (last != null && android.os.SystemClock.elapsedRealtime() - last < 60000) return banner;
        List<WeakReference<Banner>> pending = WAITING.get(key);
        if (pending != null) {
            pending.removeIf(ref -> ref.get() == null);
            pending.add(new WeakReference<>(banner));
            return banner;
        }
        if (WAITING.size() >= 48) return banner;
        List<WeakReference<Banner>> listeners = new ArrayList<>();
        listeners.add(new WeakReference<>(banner));
        WAITING.put(key, listeners);
        (local ? FILES : FETCH).execute(() -> {
            Bitmap image = null;
            try {
                if (local) {
                    try (InputStream in = context.openFileInput(key)) {
                        image = decode(in, MAX_LOCAL_BYTES);
                    }
                } else image = fetch(key);
            } catch (IOException | RuntimeException ignored) {
                // Keep the offline image when the URL is broken or access has expired.
            }
            Bitmap result = image;
            MAIN.post(() -> {
                WAITING.remove(key);
                if (result == null) {
                    FAILED.put(key, android.os.SystemClock.elapsedRealtime());
                    return;
                }
                CACHE.put(key, result);
                for (WeakReference<Banner> ref : listeners) {
                    Banner target = ref.get();
                    if (target != null) target.setImage(result);
                }
            });
        });
        return banner;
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
        // Keep only the center strip used by the wide header and channel rows.
        int width = decoded.getWidth();
        int height = Math.min(decoded.getHeight(), Math.max(1, width / 3));
        Bitmap strip = Bitmap.createBitmap(decoded, 0, (decoded.getHeight() - height) / 2, width, height);
        if (width <= 1440) return strip;
        return Bitmap.createScaledBitmap(strip, 1440, Math.max(1, height * 1440 / width), true);
    }

    void choose(String scope, int strip) {
        replace(scope, strip < 0 ? "" : "theme:" + strip);
    }

    private void replace(String scope, String key) {
        String previous = prefs.getString(scope, "");
        prefs.edit().putString(scope, key).apply();
        if (previous.startsWith("photo-") && !previous.equals(key)) {
            CACHE.remove(previous);
            FILES.execute(() -> context.deleteFile(previous));
        }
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
                    replace(scope, name);
                    done.accept(true);
                });
            } catch (IOException | RuntimeException e) {
                context.deleteFile(name);
                MAIN.post(() -> done.accept(false));
            }
        });
    }

    static final class Banner extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Path clip = new Path();
        private final Rect source;
        private final RectF dest = new RectF();
        private final float radius;
        private final boolean selected;
        private Bitmap image = atlas;
        private Shader shade;

        Banner(int strip, float radius, boolean selected) {
            this.radius = radius;
            this.selected = selected;
            source = new Rect(0, TOP[strip], atlas.getWidth(), BOTTOM[strip]);
        }

        void setImage(Bitmap bitmap) {
            image = bitmap;
            source.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
            layoutImage(getBounds());
            invalidateSelf();
        }

        private void layoutImage(Rect bounds) {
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
            paint.setColor(0xff172037);
            canvas.drawRect(getBounds(), paint);
            canvas.drawBitmap(image, source, dest, paint);
            paint.setShader(shade);
            canvas.drawRect(getBounds(), paint);
            paint.setShader(null);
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
