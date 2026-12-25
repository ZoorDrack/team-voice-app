package dev.teamvoice;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import static dev.teamvoice.Ui.*;

final class HistoryDialog {
    static void show(Ui ui, VoiceService service, ChatLog.Conversation chat) {
        Rooms rooms = service.rooms;
        if (rooms == null) return;
        LinearLayout page = ui.line(true);
        ui.pad(page, 20, 12);
        ui.add(page, ui.text("На телефоне хранятся до 200 сообщений этого чата в зашифрованном виде.",
                14, SUB, false), 0);
        ui.gap(page, 18);
        ui.add(page, ui.text("Архив за время отсутствия", 16, TEXT, true), 0);
        ui.gap(page, 6);
        String which = chat.channel == 0 ? "первого бота из списка комнат" : "бота этой комнаты";
        ui.add(page, ui.text("Для загрузки истории укажите UID " + which +
                " из журнала TeamVoice History. Оставьте поле пустым, чтобы отключить загрузку.", 14, SUB, false), 0);
        ui.gap(page, 10);
        EditText bot = ui.field("UID бота", R.drawable.history, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        bot.setTextSize(14);
        bot.setText(chat.bot);
        ui.add(page, bot, 0);
        ui.gap(page, 18);
        ui.add(page, ui.text("Данные для настройки службы", 16, TEXT, true), 0);
        ui.add(page, ui.text("Нажмите на значение, чтобы скопировать.", 13, SUB, false), 0);
        Rooms.Peer own = rooms.peers.get(rooms.me);
        if (own != null) copyField(ui, page, "Мой UID на сервере", own.uid);
        copyField(ui, page, "UID сервера", rooms.uid);
        if (rooms.room > 0) copyField(ui, page, "ID текущей комнаты", Long.toString(rooms.room));
        ScrollView scroll = new ScrollView(ui.activity);
        scroll.addView(page);
        scroll.setFocusableInTouchMode(true);
        scroll.requestFocus();
        AlertDialog dialog = new AlertDialog.Builder(ui.activity).setTitle("История чата").setView(scroll)
                .setPositiveButton("Применить", null).setNegativeButton("Отмена", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String uid = bot.getText().toString().trim();
            if (!uid.isEmpty() && (!HistorySync.validUid(uid) || (own != null && uid.equals(own.uid)))) {
                bot.setError("Нужен UID бота из журнала службы");
                return;
            }
            if (!service.configureHistory(chat, uid))
                Toast.makeText(ui.activity, "Откройте чат заново", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        });
    }

    private static void copyField(Ui ui, LinearLayout page, String name, String value) {
        if (value.isEmpty()) return;
        ui.gap(page, 10);
        ui.add(page, ui.text(name, 13, SUB, true), 0);
        var field = ui.text(value, 14, ACCENT, false);
        field.setBackground(ui.touch(PANEL, 10));
        ui.pad(field, 10, 10);
        field.setOnClickListener(v -> {
            ui.activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(name, value));
            if (android.os.Build.VERSION.SDK_INT < 33)
                Toast.makeText(ui.activity, "Скопировано", Toast.LENGTH_SHORT).show();
        });
        ui.add(page, field, 0);
    }
}
