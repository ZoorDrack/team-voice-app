package dev.teamvoice;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayDeque;

/** Serial, bounded playback on the communication route. Only local audio goes to this player. */
final class EventPlayer {
    private final Context context;
    private final SoundPack pack;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<SoundEvent> pending = new ArrayDeque<>();
    private final Runnable timeout = this::finish;
    private SoundEvent current;
    private MediaPlayer player;
    private ToneGenerator tone;
    private boolean preview;

    EventPlayer(Context context, SoundPack pack) {
        this.context = context.getApplicationContext();
        this.pack = pack;
    }

    private boolean allowed(SoundEvent event) {
        return pack.master() && pack.enabled(event) && pack.volume() > 0
                && context.getSystemService(AudioManager.class).getRingerMode() == AudioManager.RINGER_MODE_NORMAL
                && context.getSystemService(NotificationManager.class).getCurrentInterruptionFilter()
                    == NotificationManager.INTERRUPTION_FILTER_ALL;
    }

    void play(SoundEvent event) {
        if (!allowed(event)) return;
        if (current == null) start(event, false);
        else if (current != event && pending.size() < 4 && !pending.contains(event)) pending.addLast(event);
    }

    void preview(SoundEvent event) {
        stop();
        start(event, true);
    }

    private void start(SoundEvent event, boolean listen) {
        current = event;
        preview = listen;
        var sample = pack.mapped(event);
        String asset = pack.asset(sample);
        if (!pack.custom(event) && asset == null) {
            fallback(sample);
            return;
        }
        try {
            var mp = player = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            if (pack.custom(event)) {
                try (var in = new FileInputStream(pack.clip(event))) { mp.setDataSource(in.getFD()); }
            } else {
                try (var fd = context.getAssets().openFd(asset)) {
                    mp.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
                }
            }
            mp.setOnCompletionListener(p -> { if (p == player) finish(); });
            mp.setOnErrorListener((p, what, extra) -> {
                if (p == player) failed(sample);
                return true;
            });
            mp.setOnPreparedListener(p -> {
                if (p != player) return;
                if (!preview && !allowed(event)) { finish(); return; }
                float gain = pack.volume() / 100f;
                try {
                    p.setVolume(gain, gain);
                    p.start();
                    main.removeCallbacks(timeout);
                    main.postDelayed(timeout, 10500);
                } catch (RuntimeException ex) { failed(sample); }
            });
            main.postDelayed(timeout, 4000);
            mp.prepareAsync();
        } catch (RuntimeException | IOException e) {
            failed(sample);
        }
    }

    private void failed(SoundEvent sample) {
        release();
        if (preview) Toast.makeText(context, "Не удалось воспроизвести файл", Toast.LENGTH_SHORT).show();
        fallback(sample);
    }

    // The public source build works without any proprietary voice files.
    private void fallback(SoundEvent event) {
        int type = switch (event) {
            case FAILED, LOST, DISCONNECTED, ROOM_OUT, SERVER_OUT, MOVED_OUT, MIC_OFF, DEAF,
                    GROUP_REMOVED, RECORD_STOP, AWAY -> ToneGenerator.TONE_PROP_NACK;
            case POKE, WHISPER -> ToneGenerator.TONE_PROP_BEEP2;
            case SERVER_MESSAGE, PRIVATE_MESSAGE, ROOM_MESSAGE, SENT -> ToneGenerator.TONE_PROP_BEEP;
            default -> ToneGenerator.TONE_PROP_ACK;
        };
        try {
            tone = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, pack.volume());
            tone.startTone(type, 200);
            main.postDelayed(timeout, 260);
        } catch (RuntimeException ex) { finish(); }
    }

    private void release() {
        main.removeCallbacks(timeout);
        if (player != null) { player.release(); player = null; }
        if (tone != null) { tone.release(); tone = null; }
    }

    private void finish() {
        release();
        current = null;
        while (!pending.isEmpty()) {
            var next = pending.removeFirst();
            if (allowed(next)) { start(next, false); break; }
        }
    }

    void stop() {
        pending.clear();
        finish();
    }
}
