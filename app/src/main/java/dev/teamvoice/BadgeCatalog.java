package dev.teamvoice;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;

import com.caverock.androidsvg.SVG;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/** Only resolve UUIDs against TeamSpeak's own HTTPS catalog, never a URL supplied by a peer. */
final class BadgeCatalog {
    private static final String BASE = "https://badges-content.teamspeak.com/";
    static final Pattern UUID = Pattern.compile("(?i)[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    // The catalog is protobuf. Each image URL is a length-delimited field followed by field 4.
    private static final Pattern URL_FIELD = Pattern.compile(Pattern.quote(BASE) +
            "(" + UUID.pattern() + ")/([a-zA-Z0-9_,!-]{1,128})\"");
    private static Map<String,String> index = new HashMap<>();
    private static long nextRefresh;

    static Map<String,String> parse(byte[] bytes) {
        var entries = new HashMap<String,String>();
        var matches = URL_FIELD.matcher(new String(bytes, StandardCharsets.ISO_8859_1));
        while (matches.find()) entries.put(matches.group(1), matches.group(2));
        return entries;
    }

    private static synchronized String resolve(String uuid) throws IOException {
        long now = SystemClock.elapsedRealtime();
        if (now >= nextRefresh) {
            nextRefresh = now + 60_000;
            index = parse(read("list"));
            nextRefresh = now + ImageCache.REFRESH;
        }
        return index.get(uuid);
    }

    private static byte[] read(String path) throws IOException {
        var request = (HttpsURLConnection) new URL(BASE + path).openConnection();
        request.setInstanceFollowRedirects(false);
        request.setConnectTimeout(5000);
        request.setReadTimeout(6000);
        try {
            if (request.getResponseCode() != 200) throw new IOException("Badge unavailable");
            try (var in = request.getInputStream()) {
                var out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > 512 * 1024) throw new IOException("Badge too large");
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } finally { request.disconnect(); }
    }

    static Bitmap render(byte[] file) throws com.caverock.androidsvg.SVGParseException {
        String svg = new String(file, StandardCharsets.UTF_8);
        if (svg.contains("<!ENTITY")) return null;
        var image = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
        SVG.getFromString(svg).renderToCanvas(new Canvas(image));
        return image;
    }

    static Bitmap load(String uuid) {
        try {
            String name = resolve(uuid);
            if (name != null) return render(read(uuid + "/" + name + ".svg"));
        } catch (Exception ignored) {
            // Third-party artwork is optional and must never disrupt voice or chats.
        }
        return null;
    }
}
