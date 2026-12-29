package dev.teamvoice;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.Toast;

import java.util.ArrayList;

import static dev.teamvoice.Ui.*;

/** The saved list stays editable even after either participant has disconnected. */
final class BlockDialog {
    private static final int[] TYPES = {BlockList.VOICE, BlockList.WHISPER, BlockList.MESSAGES, BlockList.POKES};
    private static final String[] LABELS = {"Голос в комнате", "Шёпот", "Сообщения", "Толчки"};

    static String summary(int mask) {
        if (mask == BlockList.ALL) return "Все виды общения";
        var parts = new ArrayList<String>();
        for (int i = 0; i < TYPES.length; i++) if ((mask & TYPES[i]) != 0) parts.add(LABELS[i]);
        return String.join(" · ", parts);
    }

    static void show(Ui ui, VoiceService service) {
        var body = ui.line(true);
        ui.pad(body, 18, 12);
        render(ui, service, body);
        var scroll = new ScrollView(ui.activity);
        scroll.addView(body);
        ui.alert().setTitle("Чёрный список").setView(scroll).setPositiveButton("Готово", null).show();
    }

    private static void render(Ui ui, VoiceService service, LinearLayout body) {
        body.removeAllViews();
        var blocks = service.blocks(ui.activity);
        var entries = blocks.entries();
        if (entries.isEmpty()) {
            ui.add(body, ui.text("Список пуст", 17, TEXT, true), 0);
            ui.gap(body, 8);
            ui.add(body, ui.text("Чтобы ограничить общение, нажмите на имя участника в канале и выберите «Добавить в чёрный список».", 15, SUB, false), 0);
            return;
        }
        ui.add(body, ui.text("Нажмите на участника, чтобы изменить ограничения или снять блокировку.", 14, SUB, false), 0);
        ui.gap(body, 12);
        for (var entry : entries) {
            var row = ui.line(true);
            row.setBackground(ui.touch(PANEL, 14));
            ui.pad(row, 14, 12);
            var name = ui.oneLine(entry.name, 16, TEXT, true);
            name.setCompoundDrawables(ui.icon(R.drawable.block, RED, 18), null, ui.icon(R.drawable.next, SUB, 16), null);
            name.setCompoundDrawablePadding(ui.dp(8));
            ui.add(row, name, 0);
            ui.gap(row, 4);
            ui.add(row, ui.oneLine(entry.server, 14, SUB, false), 0);
            ui.add(row, ui.text(summary(blocks.mask(entry.key)), 13, ACCENT, false), 0);
            row.setFocusable(true);
            row.setOnClickListener(v -> edit(ui, service, entry, () -> render(ui, service, body)));
            ui.add(body, row, 0);
            ui.gap(body, 8);
        }
    }

    static void edit(Ui ui, VoiceService service, BlockList.Entry entry, Runnable changed) {
        int initial = service.blocks(ui.activity).mask(entry.key);
        var body = ui.line(true);
        ui.pad(body, 20, 12);
        ui.add(body, ui.oneLine(entry.name, 18, TEXT, true), 0);
        ui.add(body, ui.oneLine(entry.server, 14, ACCENT, false), 0);
        ui.gap(body, 10);
        ui.add(body, ui.text("Выберите, что блокировать от этого участника. Ограничения действуют только у вас на этом сервере.", 14, SUB, false), 0);
        ui.gap(body, 10);
        var options = new Switch[TYPES.length];
        for (int i = 0; i < TYPES.length; i++) {
            var toggle = new Switch(ui.activity);
            toggle.setText(LABELS[i]);
            toggle.setTextSize(16);
            toggle.setTextColor(TEXT);
            toggle.setMinHeight(ui.dp(48));
            toggle.setChecked(initial == 0 || (initial & TYPES[i]) != 0);
            ui.add(body, toggle, 0);
            options[i] = toggle;
        }
        ui.gap(body, 8);
        ui.add(body, ui.text("Сообщения включают личную переписку, чат комнаты и чат сервера. Уведомления о заблокированных действиях не придут.", 13, SUB, false), 0);
        var scroll = new ScrollView(ui.activity);
        scroll.addView(body);
        var dialog = ui.alert().setTitle("Чёрный список").setView(scroll)
                .setPositiveButton("Сохранить", null).setNegativeButton("Отмена", null).create();
        if (initial != 0) {
            ui.gap(body, 16);
            ui.add(body, ui.button("Снять блокировку", TILE, TEXT,
                    v -> apply(service, entry, 0, dialog, changed)), 0);
        }
        dialog.show();
        var save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Runnable update = () -> {
            int mask = selected(options);
            save.setEnabled(mask != initial);
            save.setText(mask == 0 ? "Разблокировать" : "Сохранить");
        };
        for (var toggle : options) toggle.setOnCheckedChangeListener((v, checked) -> update.run());
        update.run();
        save.setOnClickListener(v -> apply(service, entry, selected(options), dialog, changed));
    }

    private static int selected(Switch[] options) {
        int mask = 0;
        for (int i = 0; i < TYPES.length; i++) if (options[i].isChecked()) mask |= TYPES[i];
        return mask;
    }

    private static void apply(VoiceService service, BlockList.Entry entry, int mask,
                              AlertDialog dialog, Runnable changed) {
        if (!service.changeBlock(entry, mask)) {
            Toast.makeText(dialog.getContext(), "Не удалось изменить блокировку. Повторите ещё раз.", Toast.LENGTH_SHORT).show();
            return;
        }
        dialog.dismiss();
        changed.run();
    }
}
