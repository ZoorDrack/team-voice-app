package dev.teamvoice;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import static android.media.AudioDeviceInfo.*;

/** A communication route is a pair. An explicit recording preference can override its source. */
final class AudioDevices extends AudioDeviceCallback {
    private final Context context;
    private final AudioManager manager;
    private final boolean originalSpeaker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AudioTrack track;
    private AudioRecord record;
    private AudioDeviceInfo legacySink, mic;
    private boolean sco, listening;
    private String selected = "", selectedInput = "";

    AudioDevices(Context context) {
        this.context = context;
        manager = context.getSystemService(AudioManager.class);
        originalSpeaker = manager.isSpeakerphoneOn();
    }

    static List<AudioDeviceInfo> available(AudioManager manager, boolean input) {
        if (!input && Build.VERSION.SDK_INT >= 31) return manager.getAvailableCommunicationDevices();
        List<AudioDeviceInfo> result = new ArrayList<>();
        int flag = input ? AudioManager.GET_DEVICES_INPUTS : AudioManager.GET_DEVICES_OUTPUTS;
        for (AudioDeviceInfo d : manager.getDevices(flag)) {
            int type = d.getType();
            if (input && type == TYPE_BUILTIN_MIC && find(result, "mic") != null) continue;
            if ((input ? type == TYPE_BUILTIN_MIC : type == TYPE_BUILTIN_SPEAKER
                    || type == TYPE_BUILTIN_EARPIECE || type == TYPE_WIRED_HEADPHONES)
                    || type == TYPE_WIRED_HEADSET || type == TYPE_USB_HEADSET || type == TYPE_USB_DEVICE
                    || bluetooth(d)) result.add(d);
        }
        return result;
    }

    private static boolean bluetooth(AudioDeviceInfo d) {
        return d != null && (d.getType() == TYPE_BLUETOOTH_SCO
                || Build.VERSION.SDK_INT >= 31 && d.getType() == TYPE_BLE_HEADSET);
    }

    static String key(AudioDeviceInfo d) {
        if (d == null) return "";
        if (d.getType() == TYPE_BUILTIN_SPEAKER) return "speaker";
        if (d.getType() == TYPE_BUILTIN_EARPIECE) return "phone";
        if (d.getType() == TYPE_BUILTIN_MIC) return "mic";
        return d.getType() + "/" + d.getId() + "/" + d.getProductName();
    }

    static String label(AudioDeviceInfo d) {
        if (d.getType() == TYPE_BUILTIN_SPEAKER) return "Динамик";
        if (d.getType() == TYPE_BUILTIN_EARPIECE) return "Телефон";
        if (d.getType() == TYPE_BUILTIN_MIC) return "Микрофон телефона";
        if (d.getType() == TYPE_WIRED_HEADSET) return "Проводная гарнитура";
        if (d.getType() == TYPE_WIRED_HEADPHONES) return "Проводные наушники";
        String name = d.getProductName().toString().trim();
        if (!name.isEmpty()) return name;
        return bluetooth(d) ? "Bluetooth" : "USB";
    }

    static int icon(int type) {
        return switch (type) {
            case TYPE_BUILTIN_SPEAKER -> R.drawable.room;
            case TYPE_BUILTIN_EARPIECE -> R.drawable.phone;
            case TYPE_BUILTIN_MIC -> R.drawable.mic;
            case TYPE_BLUETOOTH_SCO, TYPE_BLE_HEADSET, TYPE_BLE_SPEAKER, TYPE_HEARING_AID -> R.drawable.bluetooth;
            default -> R.drawable.headset;
        };
    }

    static AudioDeviceInfo find(List<AudioDeviceInfo> devices, String key) {
        for (var device : devices) if (key(device).equals(key)) return device;
        return null;
    }

    private static AudioDeviceInfo counterpart(AudioDeviceInfo d, List<AudioDeviceInfo> devices) {
        if (d == null) return null;
        AudioDeviceInfo candidate = null;
        int matches = 0;
        for (var other : devices) {
            if (d.getType() != other.getType()) continue;
            if (Build.VERSION.SDK_INT >= 28 && !d.getAddress().isEmpty()
                    && d.getAddress().equals(other.getAddress())) return other;
            if (d.getProductName().toString().equals(other.getProductName().toString())) {
                candidate = other;
                matches++;
            }
        }
        return matches == 1 ? candidate : null;
    }

    static void choose(SharedPreferences prefs, AudioManager manager, boolean input, AudioDeviceInfo device) {
        var edit = prefs.edit();
        if (input) {
            edit.putString("input", key(device));
            if (bluetooth(device)) {
                var out = counterpart(device, available(manager, false));
                if (out != null) edit.putString("output", key(out)).remove("speaker");
            }
        } else {
            edit.putString("output", key(device)).remove("speaker");
            var previous = find(available(manager, true), prefs.getString("input", ""));
            if (bluetooth(device) || bluetooth(previous)) edit.remove("input");
        }
        edit.apply();
    }

    synchronized void playback(AudioTrack output) {
        track = output;
        if (track != null && legacySink != null) track.setPreferredDevice(legacySink);
    }

    synchronized void capture(AudioRecord input) {
        record = input;
        if (record != null && mic != null && !prefer(mic)) {
            AudioDeviceInfo rejected = mic;
            main.post(() -> {
                if (listening && mic == rejected) resetInput();
            });
        }
    }

    synchronized AudioDeviceInfo routed(boolean input) {
        if (input) return record == null ? null : record.getRoutedDevice();
        return track == null ? null : track.getRoutedDevice();
    }

    private synchronized boolean prefer(AudioDeviceInfo device) {
        try {
            return record == null || record.setPreferredDevice(device);
        } catch (IllegalArgumentException | SecurityException ignored) { return false; }
    }

    void select(SoundSettings settings) {
        boolean initial = !listening;
        if (initial) {
            manager.registerAudioDeviceCallback(this, main);
            listening = true;
        }
        String choice = settings.output;
        if (initial || !choice.equals(selected)) {
            var next = find(available(manager, false), choice);
            boolean accepted;
            try { accepted = apply(next); }
            catch (IllegalArgumentException | SecurityException e) { accepted = false; }
            if (!accepted || next == null && !choice.isEmpty()) {
                if (!accepted) apply(null);
                prefs().edit().remove("output").remove("speaker").apply();
                Toast.makeText(context, "Выход недоступен. Устройство выберет Android.", Toast.LENGTH_SHORT).show();
                choice = "";
            }
            selected = choice;
        }
        selectInput(settings.input);
    }

    private synchronized void selectInput(String choice) {
        var inputs = available(manager, true);
        var next = find(inputs, choice);
        if (!choice.isEmpty() && next == null) {
            resetInput();
            return;
        }
        // Android 12+ automatically pairs the input with setCommunicationDevice.
        // On older devices help the platform find the matching SCO or wired microphone.
        if (choice.isEmpty() && Build.VERSION.SDK_INT < 31) next = counterpart(legacySink, inputs);
        if (!prefer(next)) { resetInput(); return; }
        selectedInput = choice;
        mic = next;
    }

    private synchronized void resetInput() {
        mic = null;
        selectedInput = "";
        prefer(null);
        prefs().edit().remove("input").apply();
        Toast.makeText(context, "Микрофон недоступен. Вход выберет Android.", Toast.LENGTH_SHORT).show();
    }

    @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
        if (!listening) return;
        boolean changed = false;
        for (var d : removed) {
            if (key(d).equals(selected)) {
                prefs().edit().remove("output").remove("speaker").apply();
                changed = true;
            }
            if (key(d).equals(selectedInput)) {
                prefs().edit().remove("input").apply();
                changed = true;
            }
        }
        if (changed) select(new SoundSettings(prefs()));
    }

    @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
        if (listening && Build.VERSION.SDK_INT < 31 && selectedInput.isEmpty()) selectInput("");
    }

    private synchronized boolean apply(AudioDeviceInfo device) {
        if (Build.VERSION.SDK_INT >= 31) {
            if (device != null) return manager.setCommunicationDevice(device);
            manager.clearCommunicationDevice();
            return true;
        }
        int type = device == null ? TYPE_UNKNOWN : device.getType();
        if (sco && type != TYPE_BLUETOOTH_SCO) {
            manager.setBluetoothScoOn(false);
            manager.stopBluetoothSco();
            sco = false;
        }
        manager.setSpeakerphoneOn(type == TYPE_BUILTIN_SPEAKER);
        if (!sco && type == TYPE_BLUETOOTH_SCO) {
            manager.startBluetoothSco();
            sco = true;
            manager.setBluetoothScoOn(true);
        }
        legacySink = device;
        return track == null || track.setPreferredDevice(device);
    }

    synchronized void close() {
        if (!listening) return;
        listening = false;
        manager.unregisterAudioDeviceCallback(this);
        mic = null;
        prefer(null);
        apply(null);
        if (Build.VERSION.SDK_INT < 31) manager.setSpeakerphoneOn(originalSpeaker);
    }

    private SharedPreferences prefs() { return context.getSharedPreferences("voice", Context.MODE_PRIVATE); }
}
