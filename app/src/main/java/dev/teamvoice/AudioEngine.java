package dev.teamvoice;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Process;

import java.util.function.Consumer;
import java.util.function.Supplier;

final class AudioEngine {
    static final class Route {
        final int peer;
        final long context;
        final boolean allowed, deaf, held;

        Route(int peer, long context, boolean allowed, boolean deaf, boolean held) {
            this.peer = peer;
            this.context = context;
            this.allowed = allowed;
            this.deaf = deaf;
            this.held = held;
        }
    }

    private static final int RATE = 48000, FRAME = 960, PCM = AudioFormat.ENCODING_PCM_16BIT;
    private static final AudioAttributes CALL = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();

    private final long handle;
    private final AudioManager manager;
    private final AudioFocusRequest focus;
    private final Consumer<String> failure;
    private final boolean previousSpeaker;
    private final int previousMode;
    private volatile SoundSettings settings;
    private volatile boolean running, hasFocus;
    volatile Route route = new Route(0, 0, false, true, false);
    volatile boolean sending;
    private volatile long speechUntil;

    boolean speechDetected() {
        return android.os.SystemClock.elapsedRealtime() < speechUntil;
    }

    AudioEngine(Context context, long handle, Consumer<String> failure) {
        this.handle = handle;
        this.failure = failure;
        manager = context.getSystemService(AudioManager.class);
        previousMode = manager.getMode();
        previousSpeaker = manager.isSpeakerphoneOn();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(CALL)
                .setOnAudioFocusChangeListener(change -> {
                    hasFocus = change == AudioManager.AUDIOFOCUS_GAIN;
                    if (change == AudioManager.AUDIOFOCUS_LOSS && running) {
                        failure.accept("Другое приложение заняло аудиоустройство");
                    }
                }).build();
    }

    void start(SoundSettings config) {
        hasFocus = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        if (!hasFocus) throw new IllegalStateException("Аудиоустройство занято");
        manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
        configure(config);
        running = true;
        new Thread(this::record, "Voice capture").start();
        new Thread(this::play, "Voice playback").start();
    }

    void configure(SoundSettings config) {
        boolean change = settings == null || settings.speaker != config.speaker;
        settings = config;
        if (!change) return;
        if (Build.VERSION.SDK_INT >= 31) {
            if (!config.speaker) {
                manager.clearCommunicationDevice();
                return;
            }
            for (AudioDeviceInfo device : manager.getAvailableCommunicationDevices()) {
                if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    manager.setCommunicationDevice(device);
                    break;
                }
            }
        } else {
            manager.setSpeakerphoneOn(config.speaker);
        }
    }

    void stop() {
        running = false;
        manager.abandonAudioFocusRequest(focus);
        if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice();
        else manager.setSpeakerphoneOn(previousSpeaker);
        manager.setMode(previousMode);
    }

    private static AudioEffect effect(Supplier<AudioEffect> factory) {
        try { return factory.get(); } catch (RuntimeException e) { return null; }
    }

    private static void enable(AudioEffect effect, boolean on) {
        if (effect != null) {
            try { effect.setEnabled(on); } catch (RuntimeException ignored) {
                // Vendor DSP may be fixed to a hardware profile.
            }
        }
    }

    @SuppressLint("MissingPermission") // The foreground service starts after RECORD_AUDIO is granted.
    private void record() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        AudioRecord input = null;
        AudioEffect echo = null, noise = null, gain = null;
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, PCM);
            input = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, PCM, Math.max(min, FRAME * 8));
            int id = input.getAudioSessionId();
            echo = effect(() -> AcousticEchoCanceler.create(id));
            noise = effect(() -> NoiseSuppressor.create(id));
            gain = effect(() -> AutomaticGainControl.create(id));
            VoiceGate gate = new VoiceGate();
            short[] pcm = new short[FRAME];
            SoundSettings previous = null;
            while (running) {
                if (!hasFocus || !route.allowed) {
                    if (input.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        input.stop();
                        gate = new VoiceGate();
                        speechUntil = 0;
                        if (sending) Bridge.capture(handle, pcm, -1, 0);
                        sending = false;
                    }
                    android.os.SystemClock.sleep(40);
                    continue;
                }
                if (input.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    input.startRecording();
                    if (input.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                        throw new IllegalStateException();
                    }
                }
                SoundSettings config = settings;
                if (previous != config) {
                    enable(echo, config.echo);
                    enable(noise, config.noise);
                    enable(gain, config.agc);
                    previous = config;
                }
                Route before = route;
                int offset = 0;
                while (running && offset < FRAME) {
                    int count = input.read(pcm, offset, FRAME - offset, AudioRecord.READ_BLOCKING);
                    if (count <= 0) throw new IllegalStateException();
                    offset += count;
                }
                if (!running) break;
                Route target = route;
                boolean stable = before.peer == target.peer && before.context == target.context;
                boolean open = gate.accept(pcm, config.gain / 100f, config.mode, config.threshold,
                        hasFocus && stable && before.allowed && target.allowed && !target.deaf,
                        target.peer != 0, before.held && target.held);
                if (gate.level >= config.threshold)
                    speechUntil = android.os.SystemClock.elapsedRealtime() + 300;
                if (open || sending) {
                    Bridge.capture(handle, pcm, open ? target.peer : -1, target.context);
                }
                sending = open;
            }
        } catch (RuntimeException e) {
            if (running) failure.accept("Не удалось открыть микрофон. Проверьте доступ к нему.");
        } finally {
            if (echo != null) echo.release();
            if (noise != null) noise.release();
            if (gain != null) gain.release();
            if (input != null) input.release();
        }
    }

    private void play() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        AudioTrack output = null;
        try {
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, PCM);
            output = new AudioTrack.Builder().setAudioAttributes(CALL)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(PCM).build())
                    .setBufferSizeInBytes(Math.max(min, FRAME * 8))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            short[] stereo = new short[FRAME * 2];
            output.play();
            while (running) {
                if (!Bridge.play(handle, stereo)) throw new IllegalStateException();
                output.setVolume(route.deaf || !hasFocus ? 0f : settings.volume / 100f);
                int offset = 0;
                while (running && offset < stereo.length) {
                    int written = output.write(stereo, offset, stereo.length - offset, AudioTrack.WRITE_BLOCKING);
                    if (written <= 0) throw new IllegalStateException();
                    offset += written;
                }
            }
        } catch (RuntimeException e) {
            if (running) failure.accept("Сбой воспроизведения звука");
        } finally {
            if (output != null) output.release();
        }
    }
}
