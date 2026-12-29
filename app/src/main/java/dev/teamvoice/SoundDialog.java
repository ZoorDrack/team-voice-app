package dev.teamvoice;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import static dev.teamvoice.Ui.*;

final class SoundDialog {
    private final Ui ui;
    private final LinearLayout body;
    private LinearLayout identityCard;
    private TextView identityValue;
    final AlertDialog dialog;

    SoundDialog(Ui ui, SharedPreferences prefs, AudioEngine audio, Runnable apply, Runnable eventSounds,
                Runnable identity, Runnable blockedUsers, Runnable revokeConsent) {
        this.ui = ui;
        body = ui.line(true);
        ui.pad(body, 22, 12);
        SoundSettings s = new SoundSettings(prefs);
        if (identity != null) addIdentity(identity);
        var sounds = ui.button("Звуки событий", ACTIVE, ACCENT, v -> eventSounds.run());
        sounds.setCompoundDrawables(ui.icon(R.drawable.wave, ACCENT, 21), null,
                ui.icon(R.drawable.next, ACCENT, 18), null);
        ui.pad(sounds, 15, 11);
        ui.add(body, sounds, 0);
        ui.gap(body, 8);
        var blocked = ui.button("Чёрный список", PANEL, TEXT, v -> blockedUsers.run());
        blocked.setCompoundDrawables(ui.icon(R.drawable.block, SUB, 21), null,
                ui.icon(R.drawable.next, SUB, 18), null);
        ui.pad(blocked, 15, 11);
        ui.add(body, blocked, 0);
        ui.gap(body, 8);
        var about = ui.button("О приложении", PANEL, TEXT, v -> Legal.about(ui, revokeConsent));
        about.setCompoundDrawables(ui.icon(R.drawable.info, SUB, 21), null,
                ui.icon(R.drawable.next, SUB, 18), null);
        ui.pad(about, 15, 11);
        ui.add(body, about, 0);
        ui.gap(body, 10);
        ui.add(body, ui.label("МИКРОФОН"), 32);
        RadioGroup group = new RadioGroup(ui.activity);
        String[] labels = {"Удерживать кнопку", "Активация голосом", "Всегда включён"};
        for (int i = 0; i < labels.length; i++) {
            RadioButton option = new RadioButton(ui.activity);
            option.setId(View.generateViewId());
            option.setText(labels[i]);
            option.setTextColor(TEXT);
            option.setMinHeight(ui.dp(44));
            group.addView(option);
        }
        group.check(group.getChildAt(s.mode).getId());
        ui.add(body, group, 0);
        SeekBar threshold = slider("Порог", -70, -15, s.threshold, " дБ");
        View thresholdRow = (View) threshold.getParent();
        thresholdRow.setVisibility(s.mode == VoiceGate.VOICE ? View.VISIBLE : View.GONE);
        group.setOnCheckedChangeListener((g, id) -> thresholdRow.setVisibility(
                id == group.getChildAt(VoiceGate.VOICE).getId() ? View.VISIBLE : View.GONE));
        SeekBar gain = slider("Усиление", 0, 250, s.gain, "%");
        Switch noise = toggle("Шумоподавление", s.noise, NoiseSuppressor.isAvailable());
        Switch echo = toggle("Эхоподавление", s.echo, AcousticEchoCanceler.isAvailable());
        Switch agc = toggle("Автоусиление", s.agc, AutomaticGainControl.isAvailable());
        ui.gap(body, 16);
        ui.add(body, ui.label("ВОСПРОИЗВЕДЕНИЕ"), 32);
        SeekBar volume = slider("Громкость", 0, 100, s.volume, "%");
        ui.add(body, ui.button("Устройства звука", TILE, TEXT, v -> DeviceSheet.show(ui, audio, apply)), 0);
        ui.gap(body, 12);
        ui.add(body, ui.label("ТЕКСТОВЫЕ УВЕДОМЛЕНИЯ"), 32);
        Switch events = toggle("События подключения", prefs.getBoolean(SessionEvents.ENABLED, true), true);
        Switch mine = toggle("Моя связь и смена комнаты", prefs.getBoolean(SessionEvents.SELF, true), true);
        Switch members = toggle("Вход и выход с сервера", prefs.getBoolean(SessionEvents.MEMBERS, true), true);
        Switch moves = toggle("Переходы в мою комнату и из неё", prefs.getBoolean(SessionEvents.ROOM, true), true);
        Runnable visibility = () -> {
            for (Switch option : new Switch[]{mine, members, moves})
                option.setVisibility(events.isChecked() ? View.VISIBLE : View.GONE);
        };
        events.setOnCheckedChangeListener((button, on) -> visibility.run());
        visibility.run();
        ui.gap(body, 10);
        ui.add(body, ui.button("Уведомления Android", TILE, TEXT, v -> {
            var intent = new android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ui.activity.getPackageName());
            try { ui.activity.startActivity(intent); }
            catch (android.content.ActivityNotFoundException ignored) {
                android.widget.Toast.makeText(ui.activity, "Откройте настройки уведомлений TeamVoice в Android",
                        android.widget.Toast.LENGTH_LONG).show();
            }
        }), 0);
        dialog = ui.dialog(identity == null ? "Настройки звука" : "Настройки", body, () -> {
            prefs.edit().putInt("mode", group.indexOfChild(group.findViewById(group.getCheckedRadioButtonId())))
                    .putInt("threshold", threshold.getProgress()).putInt("gain", gain.getProgress())
                    .putInt("volume", volume.getProgress()).putBoolean("noise", noise.isChecked())
                    .putBoolean("echo", echo.isChecked()).putBoolean("agc", agc.isChecked())
                    .putBoolean(SessionEvents.ENABLED, events.isChecked()).putBoolean(SessionEvents.SELF, mine.isChecked())
                    .putBoolean(SessionEvents.MEMBERS, members.isChecked()).putBoolean(SessionEvents.ROOM, moves.isChecked())
                    .apply();
            apply.run();
        }, "Применить");
    }

    private void addIdentity(Runnable open) {
        identityCard = ui.line(true);
        identityCard.setBackground(ui.touch(PANEL, 15));
        ui.pad(identityCard, 14, 12);
        var title = ui.text("Идентификатор TeamSpeak", 15, TEXT, true);
        title.setCompoundDrawables(ui.icon(R.drawable.fingerprint, ACCENT, 21), null,
                ui.icon(R.drawable.next, SUB, 18), null);
        title.setCompoundDrawablePadding(ui.dp(9));
        ui.add(identityCard, title, 0);
        ui.gap(identityCard, 6);
        identityValue = ui.text("", 12, SUB, false);
        ui.add(identityCard, identityValue, 0);
        identityCard.setFocusable(true);
        identityCard.setOnClickListener(v -> open.run());
        ui.add(body, identityCard, 0);
        ui.gap(body, 10);
    }

    void updateIdentity(VoiceService service, boolean loading) {
        if (identityCard == null) return;
        identityCard.setVisibility(service != null && service.active() ? View.GONE : View.VISIBLE);
        boolean ready = service != null && !service.identityBusy && !loading;
        identityCard.setEnabled(ready);
        identityCard.setAlpha(ready ? 1f : .6f);
        identityValue.setText(service == null ? "Подготовка…" : service.identityLabel);
    }

    private SeekBar slider(String title, int min, int max, int value, String unit) {
        LinearLayout row = ui.line(true);
        TextView text = ui.text(title + "   " + value + unit, 15, TEXT, false);
        ui.add(row, text, 32);
        SeekBar bar = new SeekBar(ui.activity);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(value);
        bar.setContentDescription(title);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int v, boolean user) {
                text.setText(ui.activity.getString(R.string.setting_value, title, v, unit));
            }
        });
        ui.add(row, bar, 42);
        ui.add(body, row, 0);
        return bar;
    }

    private Switch toggle(String label, boolean on, boolean available) {
        Switch toggle = new Switch(ui.activity);
        toggle.setText(label);
        toggle.setTextColor(available ? TEXT : SUB);
        toggle.setEnabled(available);
        toggle.setChecked(on && available);
        toggle.setMinHeight(ui.dp(46));
        ui.add(body, toggle, 0);
        return toggle;
    }
}
