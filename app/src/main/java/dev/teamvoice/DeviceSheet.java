package dev.teamvoice;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import static dev.teamvoice.Ui.*;

final class DeviceSheet extends AudioDeviceCallback {
    private final Ui ui;
    private final AudioEngine audio;
    private final Runnable apply;
    private final AudioManager manager;
    private final Dialog dialog;
    private final LinearLayout rows;
    private final TextView actual;

    static void show(Ui ui, AudioEngine audio, Runnable apply) {
        new DeviceSheet(ui, audio, apply).open();
    }

    private DeviceSheet(Ui ui, AudioEngine audio, Runnable apply) {
        this.ui = ui;
        this.audio = audio;
        this.apply = apply;
        manager = ui.activity.getSystemService(AudioManager.class);
        dialog = new Dialog(ui.activity);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        rows = ui.line(true);
        actual = ui.text("", 13, SUB, false);
        actual.setGravity(Gravity.CENTER);
        actual.setVisibility(audio == null ? View.GONE : View.VISIBLE);
    }

    private void open() {
        var scroll = new SwipeScroll(ui, dialog);
        var body = ui.line(true);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        var background = ui.box(PANEL, 0, 0);
        float r = ui.dp(26);
        background.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        scroll.setBackground(background);
        scroll.setClipToOutline(true);
        ui.pad(body, 16, 14);
        var handle = new View(ui.activity);
        handle.setBackground(ui.box(LINE, 3, 0));
        body.addView(handle, ui.dp(44), ui.dp(4));
        ui.gap(body, 14);
        ui.add(body, ui.centeredTitle("Устройства звука", 20), 36);
        ui.add(body, rows, 0);
        ui.gap(body, 10);
        ui.add(body, actual, 0);
        var hint = ui.text("Android может связать микрофон и наушники в одну пару.", 13, SUB, false);
        hint.setGravity(Gravity.CENTER);
        ui.pad(hint, 10, 10);
        ui.add(body, hint, 0);
        scroll.addView(body);
        dialog.setContentView(scroll);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> {
            manager.unregisterAudioDeviceCallback(this);
            actual.removeCallbacks(monitor);
        });
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM);
        refresh();
        dialog.show();
        window.setLayout(Math.min(ui.dp(560), ui.activity.getResources().getDisplayMetrics().widthPixels), -2);
        manager.registerAudioDeviceCallback(this, null);
        if (audio != null) monitor.run();
    }

    private final Runnable monitor = new Runnable() {
        @Override public void run() {
            if (!dialog.isShowing()) return;
            var input = audio.devices.routed(true);
            var output = audio.devices.routed(false);
            String current = "Выход · " + (output == null ? "неактивен" : AudioDevices.label(output))
                    + "\nВход · " + (input == null ? "нет записи" : AudioDevices.label(input));
            if (!current.contentEquals(actual.getText())) actual.setText(current);
            actual.postDelayed(this, 650);
        }
    };

    private void refresh() {
        rows.removeAllViews();
        var prefs = ui.activity.getSharedPreferences("voice", 0);
        var settings = new SoundSettings(prefs);
        section(false, settings.output);
        section(true, settings.input);
    }

    private void section(boolean input, String preference) {
        ui.gap(rows, 10);
        var header = ui.label(input ? "МИКРОФОН" : "ВЫВОД ЗВУКА");
        ui.pad(header, 10, 0);
        ui.add(rows, header, 32);
        var devices = AudioDevices.available(manager, input);
        var selection = AudioDevices.find(devices, preference);
        option(input, null, selection == null);
        for (var device : devices) option(input, device, device == selection);
    }

    private void option(boolean input, AudioDeviceInfo device, boolean selected) {
        var row = ui.line(false);
        ui.pad(row, 10, 4);
        row.setBackground(ui.touch(selected ? ACTIVE : PANEL, 18));
        int icon = device == null ? input ? R.drawable.mic : R.drawable.wave : AudioDevices.icon(device.getType());
        String name = device == null ? input ? "Вместе с выходом" : "Автоматически" : AudioDevices.label(device);
        row.addView(ui.image(icon, selected ? ACCENT : TEXT, 24), ui.dp(24), ui.dp(24));
        ui.gap(row, 14);
        ui.fill(row, ui.oneLine(name, 16, TEXT, false));
        var check = new RadioButton(ui.activity);
        check.setChecked(selected);
        check.setClickable(false);
        check.setFocusable(false);
        check.setButtonTintList(ColorStateList.valueOf(selected ? 0xff46e5a1 : SUB));
        check.jumpDrawablesToCurrentState();
        row.addView(check);
        row.setFocusable(true);
        row.setSelected(selected);
        row.setOnClickListener(v -> {
            AudioDevices.choose(ui.activity.getSharedPreferences("voice", 0), manager, input, device);
            apply.run();
            refresh();
        });
        ui.add(rows, row, 54);
    }

    @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { refresh(); }
    @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { refresh(); }

    /** Claim only a downward gesture that starts at the top. Ordinary list scrolling stays native. */
    @android.annotation.SuppressLint("ViewConstructor")
    static final class SwipeScroll extends ScrollView {
        private final Dialog dialog;
        private final int slop;
        private float startX, startY;
        private boolean eligible, dragging;

        SwipeScroll(Ui ui, Dialog dialog) {
            super(ui.activity);
            this.dialog = dialog;
            slop = ViewConfiguration.get(ui.activity).getScaledTouchSlop();
            setOverScrollMode(OVER_SCROLL_NEVER);
            setContentDescription("Смахните вниз, чтобы закрыть");
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                animate().cancel();
                startX = event.getRawX();
                startY = event.getRawY();
                eligible = !canScrollVertically(-1);
                dragging = false;
            }
            float distance = event.getRawY() - startY;
            if (eligible && action == MotionEvent.ACTION_MOVE && !dragging) {
                if (distance < -slop || event.getPointerCount() > 1) eligible = false;
                else if (distance > slop && distance > Math.abs(event.getRawX() - startX)) {
                    dragging = true;
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
            }
            if (!dragging) return super.dispatchTouchEvent(event);
            if (action == MotionEvent.ACTION_MOVE) setTranslationY(Math.max(0, distance));
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                long elapsed = event.getEventTime() - event.getDownTime();
                boolean close = action == MotionEvent.ACTION_UP && (distance > getHeight() * .22f
                        || distance > slop * 4 && distance > elapsed * getResources().getDisplayMetrics().density);
                animate().translationY(close ? getHeight() : 0).setDuration(170)
                        .withEndAction(close ? dialog::dismiss : null).start();
            }
            return true;
        }
    }
}
