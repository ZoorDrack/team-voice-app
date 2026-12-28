package dev.teamvoice;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.function.Consumer;

import static dev.teamvoice.Ui.*;

final class EventDialog {
    private final Ui ui;
    private final SoundPack pack;
    private final EventPlayer player;
    private final Consumer<SoundEvent> picker;
    private final TextView warning;
    private final EnumMap<SoundEvent, TextView> sources = new EnumMap<>(SoundEvent.class);
    private final AlertDialog dialog;

    EventDialog(Ui ui, Consumer<SoundEvent> picker, Runnable dismissed) {
        this.ui = ui;
        this.picker = picker;
        pack = new SoundPack(ui.activity);
        player = new EventPlayer(ui.activity, pack);
        var page = ui.line(true);
        ui.pad(page, 14, 6);
        var options = ui.line(true);
        options.setBackground(ui.box(PANEL, 17, 0));
        ui.pad(options, 14, 7);
        warning = ui.text("", 13, AMBER, false);
        ui.pad(warning, 0, 5);
        var master = toggle("Включить звуки", pack.master());
        master.setOnCheckedChangeListener((v, on) -> {
            pack.prefs.edit().putBoolean(SessionEvents.SOUND, on).apply();
            if (!on) player.stop();
            updateWarning();
        });
        ui.add(options, master, 0);
        var silent = toggle("Звуки в беззвучном режиме и при вибрации", pack.inSilentMode());
        silent.setOnCheckedChangeListener((v, on) -> {
            pack.prefs.edit().putBoolean(SoundPack.IN_SILENT_MODE, on).apply();
            updateWarning();
        });
        ui.add(options, silent, 0);
        ui.add(options, warning, 0);
        updateWarning();
        volume(options);
        if (pack.hasVoices()) voices(options);
        ui.gap(options, 6);
        ui.add(page, options, 0);

        String group = "";
        LinearLayout card = null;
        for (var event : SoundEvent.values()) {
            if (!event.group.equals(group)) {
                group = event.group;
                ui.gap(page, 12);
                var heading = ui.label(group.toUpperCase(new Locale("ru")));
                ui.pad(heading, 6, 0);
                ui.add(page, heading, 36);
                card = ui.line(true);
                card.setBackground(ui.box(PANEL, 17, 0));
                ui.pad(card, 14, 5);
                ui.add(page, card, 0);
            } else {
                View line = new View(ui.activity);
                line.setBackgroundColor(0x80455371);
                ui.add(card, line, 1);
            }
            row(card, event);
        }
        var hint = ui.text("Изменения сохраняются сразу. Нажмите на название звука, чтобы заменить его.", 13, SUB, false);
        ui.pad(hint, 6, 12);
        ui.add(page, hint, 0);
        var scroll = new ScrollView(ui.activity);
        scroll.addView(page);
        dialog = ui.alert().setTitle("Звуки событий").setView(scroll).setPositiveButton("Готово", null).show();
        page.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            if (focused) updateWarning();
        });
        dialog.setOnDismissListener(d -> {
            player.stop();
            dismissed.run();
        });
    }

    void dismiss() { dialog.dismiss(); }

    private void updateWarning() {
        String reason = pack.muteReason();
        warning.setText(reason);
        warning.setVisibility(reason == null ? View.GONE : View.VISIBLE);
    }

    private Switch toggle(String text, boolean checked) {
        Switch sw = new Switch(ui.activity);
        sw.setText(text);
        sw.setTextSize(15);
        sw.setTextColor(TEXT);
        sw.setChecked(checked);
        sw.setMinimumHeight(ui.dp(46));
        sw.setSwitchPadding(ui.dp(10));
        ui.pad(sw, 0, 5);
        return sw;
    }

    private void volume(LinearLayout options) {
        var value = ui.text("", 14, SUB, false);
        ui.add(options, value, 25);
        var volume = new SeekBar(ui.activity);
        volume.setMax(100);
        volume.setContentDescription("Громкость уведомлений");
        volume.setProgress(pack.volume());
        Runnable update = () -> value.setText(ui.activity.getString(R.string.setting_value,
                "Громкость", volume.getProgress(), "%"));
        update.run();
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int n, boolean user) {
                update.run();
                pack.prefs.edit().putInt(SoundPack.VOLUME, n).apply();
                updateWarning();
            }
        });
        ui.add(options, volume, 42);
    }

    private void voices(LinearLayout options) {
        var line = ui.line(false);
        line.setBackground(ui.box(BG, 12, 0));
        ui.pad(line, 3, 3);
        var female = ui.centeredTitle("Женский", 14);
        var male = ui.centeredTitle("Мужской", 14);
        Runnable update = () -> {
            boolean selected = pack.prefs.getBoolean(SoundPack.MALE, false);
            female.setSelected(!selected);
            male.setSelected(selected);
            female.setBackground(ui.touch(selected ? BG : BLUE, 10));
            male.setBackground(ui.touch(selected ? BLUE : BG, 10));
        };
        for (TextView choice : new TextView[]{female, male}) {
            choice.setMinHeight(ui.dp(40));
            choice.setFocusable(true);
            choice.setOnClickListener(v -> {
                pack.prefs.edit().putBoolean(SoundPack.MALE, v == male).apply();
                update.run();
                player.stop();
            });
            ui.fill(line, choice);
        }
        update.run();
        ui.add(options, line, 46);
    }

    private void row(LinearLayout card, SoundEvent event) {
        var toggle = toggle(event.label, pack.enabled(event));
        toggle.setOnCheckedChangeListener((button, on) -> pack.enable(event, on));
        ui.add(card, toggle, 0);
        var actions = ui.line(false);
        actions.setBaselineAligned(false);
        var play = ui.oneLine("Слушать", 14, ACCENT, true);
        play.setContentDescription("Слушать · " + event.label);
        play.setCompoundDrawables(ui.icon(R.drawable.wave, ACCENT, 18), null, null, null);
        play.setCompoundDrawablePadding(ui.dp(7));
        play.setGravity(Gravity.CENTER_VERTICAL);
        play.setMinHeight(ui.dp(44));
        play.setBackground(ui.touch(PANEL, 10));
        play.setOnClickListener(v -> player.preview(event));
        play.setFocusable(true);
        actions.addView(play);
        ui.gap(actions, 12);
        var edit = ui.line(false);
        edit.setContentDescription("Заменить · " + event.label);
        edit.setBackground(ui.touch(PANEL, 10));
        edit.setMinimumHeight(ui.dp(44));
        edit.setOnClickListener(v -> choose(event));
        edit.setFocusable(true);
        var source = ui.text(pack.label(event), 13, SUB, false);
        source.setMaxLines(1);
        source.setEllipsize(android.text.TextUtils.TruncateAt.END);
        source.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ui.fill(edit, source);
        ui.gap(edit, 6);
        edit.addView(ui.image(R.drawable.edit, SUB, 16), ui.dp(16), ui.dp(16));
        ui.fill(actions, edit);
        sources.put(event, source);
        ui.add(card, actions, 0);
    }

    void refresh(SoundEvent event) {
        if (dialog.isShowing()) sources.get(event).setText(pack.label(event));
    }

    private void choose(SoundEvent event) {
        player.stop();
        var items = new ArrayList<String>();
        items.add("Файл с устройства · до 10 с и 5 МБ");
        items.add("Звук другого события");
        if (pack.changed(event)) items.add("Вернуть стандартный звук");
        ui.alert().setTitle(event.label).setItems(items.toArray(new String[0]), (d, index) -> {
            if (index == 0) picker.accept(event);
            else if (index == 1) chooseStandard(event);
            else assign(event, event);
        }).setNegativeButton("Отмена", null).show();
    }

    private void chooseStandard(SoundEvent event) {
        var files = new HashSet<String>();
        var candidates = new ArrayList<SoundEvent>();
        var labels = new ArrayList<String>();
        for (var sample : SoundEvent.values()) {
            if (sample.file.equals(event.file) || !files.add(sample.file)) continue;
            candidates.add(sample);
            labels.add(sample.label);
        }
        ui.alert().setTitle("Стандартные звуки")
                .setItems(labels.toArray(new String[0]), (d, index) -> assign(event, candidates.get(index)))
                .setNegativeButton("Отмена", null).show();
    }

    private void assign(SoundEvent event, SoundEvent sample) {
        pack.assign(event, sample);
        refresh(event);
        player.preview(event);
    }
}
