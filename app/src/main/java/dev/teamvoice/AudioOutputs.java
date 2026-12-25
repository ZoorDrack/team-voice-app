package dev.teamvoice;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static android.media.AudioDeviceInfo.*;
import static dev.teamvoice.Ui.*;

/** Communication devices only. A media-only Bluetooth sink cannot carry a voice call. */
final class AudioOutputs extends AudioDeviceCallback {
    private final Context context;
    private final AudioManager manager;
    private final boolean originalSpeaker;
    private AudioTrack track;
    private AudioDeviceInfo preferred;
    private boolean sco, listening;
    private String selected = "";

    AudioOutputs(Context context) {
        this.context = context;
        manager = context.getSystemService(AudioManager.class);
        originalSpeaker = manager.isSpeakerphoneOn();
    }

    private static List<AudioDeviceInfo> available(AudioManager manager) {
        if (Build.VERSION.SDK_INT >= 31) return manager.getAvailableCommunicationDevices();
        List<AudioDeviceInfo> result = new ArrayList<>();
        for (AudioDeviceInfo d : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = d.getType();
            if (type == TYPE_BUILTIN_SPEAKER || type == TYPE_BUILTIN_EARPIECE
                    || type == TYPE_WIRED_HEADSET || type == TYPE_WIRED_HEADPHONES
                    || type == TYPE_USB_HEADSET || type == TYPE_USB_DEVICE
                    || type == TYPE_BLUETOOTH_SCO) result.add(d);
        }
        return result;
    }

    private static String key(AudioDeviceInfo d) {
        if (d.getType() == TYPE_BUILTIN_SPEAKER) return "speaker";
        if (d.getType() == TYPE_BUILTIN_EARPIECE) return "phone";
        return d.getType() + "/" + d.getId() + "/" + d.getProductName();
    }

    private static String label(AudioDeviceInfo d) {
        if (d.getType() == TYPE_BUILTIN_SPEAKER) return "Динамик";
        if (d.getType() == TYPE_BUILTIN_EARPIECE) return "Телефон";
        if (d.getType() == TYPE_WIRED_HEADSET || d.getType() == TYPE_WIRED_HEADPHONES)
            return "Проводные наушники";
        return d.getProductName().toString();
    }

    private static int icon(int type) {
        return switch (type) {
            case TYPE_BUILTIN_SPEAKER -> R.drawable.room;
            case TYPE_BUILTIN_EARPIECE -> R.drawable.phone;
            case TYPE_BLUETOOTH_SCO, TYPE_BLE_HEADSET, TYPE_BLE_SPEAKER, TYPE_HEARING_AID -> R.drawable.bluetooth;
            default -> R.drawable.headset;
        };
    }

    synchronized void playback(AudioTrack output) {
        track = output;
        if (track != null && preferred != null) track.setPreferredDevice(preferred);
    }

    void select(String choice) {
        if (!listening) {
            manager.registerAudioDeviceCallback(this, null);
            listening = true;
        } else if (choice.equals(selected)) return;
        AudioDeviceInfo next = null;
        for (var device : available(manager)) if (key(device).equals(choice)) next = device;
        boolean accepted;
        try {
            accepted = apply(next);
        } catch (IllegalArgumentException | SecurityException e) {
            accepted = false;
        }
        if (!accepted || next == null && !choice.isEmpty()) {
            if (!accepted) apply(null);
            save(context, "");
            Toast.makeText(context, "Устройство недоступно. Звук переключён на автоматический выбор.", Toast.LENGTH_SHORT).show();
            choice = "";
        }
        selected = choice;
    }

    @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
        if (listening && Arrays.stream(removed).anyMatch(d -> key(d).equals(selected))) {
            select("");
            save(context, "");
        }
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
        preferred = device;
        return track == null || track.setPreferredDevice(device);
    }

    void close() {
        if (!listening) return;
        listening = false;
        manager.unregisterAudioDeviceCallback(this);
        apply(null);
        if (Build.VERSION.SDK_INT < 31) manager.setSpeakerphoneOn(originalSpeaker);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("voice", Context.MODE_PRIVATE);
    }

    private static void save(Context context, String value) {
        prefs(context).edit().putString("output", value).remove("speaker").apply();
    }

    static void show(Ui ui, Runnable apply) {
        var manager = ui.activity.getSystemService(AudioManager.class);
        Dialog dialog = new Dialog(ui.activity);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        ScrollView scroll = new ScrollView(ui.activity);
        LinearLayout body = ui.line(true);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setBackground(ui.box(PANEL, 26, 0));
        ui.pad(body, 14, 14);
        var handle = new View(ui.activity);
        handle.setBackground(ui.box(LINE, 3, 0));
        body.addView(handle, ui.dp(44), ui.dp(4));
        ui.gap(body, 12);
        var title = ui.line(false);
        var close = ui.action(R.drawable.close, "Закрыть", SUB, v -> dialog.dismiss());
        close.setBackground(ui.touch(TILE, 24));
        title.addView(close, ui.dp(46), ui.dp(46));
        ui.fill(title, ui.centeredTitle("Устройство вывода", 18));
        ui.gap(title, 46);
        ui.add(body, title, 0);
        ui.gap(body, 12);
        LinearLayout rows = ui.line(true);
        ui.add(body, rows, 0);
        class Choices extends AudioDeviceCallback {
            void refresh() {
                rows.removeAllViews();
                var devices = available(manager);
                String choice = new SoundSettings(prefs(ui.activity)).output;
                boolean automatic = devices.stream().noneMatch(d -> key(d).equals(choice));
                add("", "Автоматически", R.drawable.wave, automatic);
                for (var d : devices) add(key(d), label(d), icon(d.getType()), key(d).equals(choice));
            }

            void add(String value, String name, int icon, boolean selected) {
                var row = ui.line(false);
                ui.pad(row, 10, 4);
                row.setBackground(ui.touch(selected ? ACTIVE : PANEL, 18));
                row.addView(ui.image(icon, TEXT, 25), ui.dp(25), ui.dp(25));
                ui.gap(row, 14);
                ui.fill(row, ui.oneLine(name, 16, TEXT, false));
                RadioButton check = new RadioButton(ui.activity);
                check.setChecked(selected);
                check.setClickable(false);
                check.setFocusable(false);
                check.setButtonTintList(ColorStateList.valueOf(selected ? 0xff46e5a1 : SUB));
                row.addView(check);
                row.setFocusable(true);
                row.setOnClickListener(v -> {
                    save(ui.activity, value);
                    apply.run();
                    dialog.dismiss();
                });
                ui.add(rows, row, 60);
            }
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { refresh(); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { refresh(); }
        }
        Choices choices = new Choices();
        choices.refresh();
        scroll.addView(body);
        dialog.setContentView(scroll);
        dialog.setOnDismissListener(d -> manager.unregisterAudioDeviceCallback(choices));
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM);
        dialog.show();
        window.setLayout(Math.min(ui.dp(560), ui.activity.getResources().getDisplayMetrics().widthPixels), -2);
        manager.registerAudioDeviceCallback(choices, null);
    }
}
