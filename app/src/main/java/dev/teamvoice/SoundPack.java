package dev.teamvoice;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Settings and private copies of short, user-selected audio clips. No storage permissions needed. */
final class SoundPack {
    static final String VOLUME = "events.volume", MALE = "events.male";
    static final String IN_SILENT_MODE = "events.inSilentMode";
    private static final String DEFAULT = "notifications/default/", OTHER = "notifications/default_male/";
    private static final String CUSTOM = "custom";
    private final Context context;
    final SharedPreferences prefs;
    private final Set<String> standard, male;

    SoundPack(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences("voice", Context.MODE_PRIVATE);
        standard = files(context.getAssets(), DEFAULT);
        male = files(context.getAssets(), OTHER);
    }

    private static Set<String> files(AssetManager assets, String folder) {
        try {
            var names = assets.list(folder.substring(0, folder.length() - 1));
            if (names != null) return new HashSet<>(Arrays.asList(names));
        } catch (IOException ignored) { }
        return java.util.Collections.emptySet();
    }

    boolean hasVoices() { return !male.isEmpty() && !standard.isEmpty(); }
    int volume() { return prefs.getInt(VOLUME, 65); }
    boolean master() { return prefs.getBoolean(SessionEvents.SOUND, true); }
    boolean inSilentMode() { return prefs.getBoolean(IN_SILENT_MODE, true); }

    // TeamVoice plays local feedback on the communication stream. A silent ringtone
    // doesn't mute that stream. Only a known active DND filter is a system veto.
    String muteReason() {
        if (!master()) return "Автоматические звуки выключены.";
        if (volume() == 0) return "Громкость событий установлена на ноль.";
        int filter = context.getSystemService(NotificationManager.class).getCurrentInterruptionFilter();
        if (filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
                filter == NotificationManager.INTERRUPTION_FILTER_ALARMS ||
                filter == NotificationManager.INTERRUPTION_FILTER_NONE)
            return "Звуки событий приостановлены. В Android включён режим «Не беспокоить».";
        if (!inSilentMode() && context.getSystemService(AudioManager.class).getRingerMode()
                != AudioManager.RINGER_MODE_NORMAL)
            return "Звуки событий приостановлены, пока звонок телефона выключен.";
        return null;
    }

    boolean enabled(SoundEvent event) {
        return prefs.getBoolean("cue.on." + event.name(),
                event != SoundEvent.SERVER_IN && event != SoundEvent.SERVER_OUT);
    }

    void enable(SoundEvent event, boolean enabled) {
        prefs.edit().putBoolean("cue.on." + event.name(), enabled).apply();
    }

    private String source(SoundEvent event) { return prefs.getString("cue.file." + event.name(), ""); }
    boolean changed(SoundEvent event) { return !source(event).isEmpty(); }
    boolean custom(SoundEvent event) { return CUSTOM.equals(source(event)); }

    SoundEvent mapped(SoundEvent event) {
        String name = source(event);
        return name.isEmpty() || CUSTOM.equals(name) ? event : SoundEvent.valueOf(name);
    }

    String asset(SoundEvent event) {
        String filename = event.file;
        if (prefs.getBoolean(MALE, false) && male.contains(filename)) return OTHER + filename;
        return standard.contains(filename) ? DEFAULT + filename : null;
    }

    String label(SoundEvent event) {
        if (custom(event)) return prefs.getString("cue.title." + event.name(), "Свой файл");
        if (changed(event)) return mapped(event).label;
        return asset(event) == null ? "Сигнал Android" : "TeamSpeak";
    }

    File clip(SoundEvent event) {
        return new File(context.getFilesDir(), "cue-" + event.name() + ".audio");
    }

    void assign(SoundEvent event, SoundEvent sample) {
        var edit = prefs.edit().remove("cue.title." + event.name());
        if (event == sample) edit.remove("cue.file." + event.name());
        else edit.putString("cue.file." + event.name(), sample.name());
        edit.apply();
        clip(event).delete();
    }

    private String title(Uri uri) {
        try (var cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        } catch (RuntimeException ignored) { }
        return "Свой файл";
    }

    static void copy(InputStream input, File output) throws IOException {
        try (var out = new FileOutputStream(output)) {
            byte[] buf = new byte[16384];
            int total = 0;
            for (int n; (n = input.read(buf)) > 0;) {
                total += n;
                if (total > 5 * 1024 * 1024) throw new IOException("File too large");
                out.write(buf, 0, n);
            }
            if (total == 0) throw new IOException("Empty audio");
        }
    }

    // Run off the main thread. A broken or oversized selection must keep the previous clip intact.
    void importClip(SoundEvent event, Uri uri) throws IOException {
        if (!"content".equals(uri.getScheme())) throw new IOException("Select a document");
        String title = title(uri);
        File tmp = new File(context.getFilesDir(), "import-" + UUID.randomUUID());
        try {
            try (var input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Unavailable document");
                copy(input, tmp);
            }
            var meta = new MediaMetadataRetriever();
            try {
                meta.setDataSource(tmp.getPath());
                long duration = Long.parseLong(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                if (duration <= 0 || duration > 10000 ||
                        !"yes".equals(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)) ||
                        "yes".equals(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)))
                    throw new IOException("Expected a short audio clip");
            } finally { meta.release(); }
            if (!tmp.renameTo(clip(event))) throw new IOException("Cannot save sound");
            prefs.edit().putString("cue.file." + event.name(), CUSTOM)
                    .putString("cue.title." + event.name(), title).apply();
        } finally { tmp.delete(); }
    }
}
