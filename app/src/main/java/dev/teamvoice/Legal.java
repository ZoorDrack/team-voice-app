package dev.teamvoice;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.Html;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Date;

import static dev.teamvoice.Ui.*;

/** Offline first-run documents and their public counterparts use the same HTML files. */
final class Legal {
    static final String EMAIL = "teamvoice-dev@yandex.ru";
    static final String SITE = "https://zoordrack.github.io/team-voice-app/";
    enum Document {
        PRIVACY("Политика конфиденциальности", "privacy.html"),
        TERMS("Пользовательское соглашение", "terms.html"),
        CONSENT("Согласие на обработку данных", "consent.html");

        final String title, file;
        Document(String title, String file) {
            this.title = title;
            this.file = file;
        }
    }

    private Legal() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("legal", Context.MODE_PRIVATE);
    }

    static boolean accepted(Context context) {
        var state = prefs(context);
        return BuildConfig.DOCUMENT_REVISION.equals(state.getString("revision", ""))
                && state.getLong("acceptedAt", 0) > 0;
    }

    static void accept(Context context) {
        prefs(context).edit().putString("revision", BuildConfig.DOCUMENT_REVISION)
                .putLong("acceptedAt", System.currentTimeMillis()).apply();
    }

    static void revoke(Context context) {
        prefs(context).edit().clear().apply();
    }

    static ScrollView welcome(Ui ui, Runnable proceed) {
        var page = ui.line(true);
        ui.pad(page, 20, 18);
        var brand = ui.line(false);
        ui.brand(brand);
        ui.add(page, brand, 0);
        ui.gap(page, 18);
        ui.add(page, ui.text("Перед началом работы", 24, TEXT, true), 0);
        ui.gap(page, 10);
        ui.add(page, ui.text("Вы сами выбираете сервер. Через него проходят голос и сообщения. Во время разговора микрофон может работать и в фоне.", 15, SUB, false), 0);
        ui.gap(page, 20);
        documents(ui, page);
        ui.gap(page, 14);
        var terms = check(ui, page, "Принимаю пользовательское соглашение");
        var consent = check(ui, page, "Даю согласие на обработку персональных данных");
        ui.gap(page, 16);
        var next = ui.button("Продолжить", BLUE, TEXT, v -> {
            if (!terms.isChecked() || !consent.isChecked()) return;
            v.setEnabled(false);
            accept(ui.activity);
            proceed.run();
        });
        Runnable update = () -> {
            boolean ready = terms.isChecked() && consent.isChecked();
            next.setEnabled(ready);
            next.setBackground(ui.touch(ready ? BLUE : TILE, 15));
            next.setTextColor(ready ? TEXT : SUB);
        };
        terms.setOnCheckedChangeListener((button, on) -> update.run());
        consent.setOnCheckedChangeListener((button, on) -> update.run());
        update.run();
        ui.add(page, next, 0);
        ui.add(page, ui.button("Выйти", 0, ACCENT, v -> ui.activity.finish()), 0);
        return scroll(ui, page);
    }

    private static CheckBox check(Ui ui, LinearLayout page, String text) {
        var box = new CheckBox(ui.activity);
        box.setText(text);
        box.setTextColor(TEXT);
        box.setTextSize(15);
        box.setMinHeight(ui.dp(54));
        ui.pad(box, 8, 6);
        ui.add(page, box, 0);
        return box;
    }

    private static ScrollView scroll(Ui ui, View content) {
        var scroll = new ScrollView(ui.activity);
        scroll.addView(content);
        return scroll;
    }

    private static TextView row(Ui ui, String label, View.OnClickListener action) {
        var view = ui.button(label, PANEL, TEXT, action);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        view.setTextSize(15);
        ui.pad(view, 14, 12);
        view.setCompoundDrawables(null, null, ui.icon(R.drawable.next, ACCENT, 17), null);
        view.setCompoundDrawablePadding(ui.dp(6));
        return view;
    }

    private static void documents(Ui ui, LinearLayout parent) {
        var card = ui.line(true);
        card.setBackground(ui.box(PANEL, 16, 0));
        for (var doc : Document.values()) {
            if (card.getChildCount() != 0) {
                var divider = new View(ui.activity);
                divider.setBackgroundColor(LINE);
                card.addView(divider, -1, 1);
            }
            ui.add(card, row(ui, doc.title, v -> document(ui, doc)), 0);
        }
        ui.add(parent, card, 0);
    }

    static void about(Ui ui, Runnable revoke) {
        var body = ui.line(true);
        ui.pad(body, 18, 10);
        var heading = ui.line(false);
        ui.brand(heading);
        heading.addView(ui.text(BuildConfig.VERSION_NAME, 16, ACCENT, true));
        ui.add(body, heading, 0);
        ui.add(body, ui.text("Неофициальный клиент для серверов TeamSpeak.", 14, SUB, false), 0);
        ui.gap(body, 14);
        ui.add(body, ui.text("Разработчик · Степан Чаусенко", 15, TEXT, true), 0);
        ui.gap(body, 6);
        var contact = row(ui, EMAIL, v -> open(ui, new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + EMAIL))
                .putExtra(Intent.EXTRA_SUBJECT, "TeamVoice " + BuildConfig.VERSION_NAME), EMAIL));
        contact.setContentDescription("Связаться с разработчиком, " + EMAIL);
        contact.setTextColor(ACCENT);
        ui.add(body, contact, 0);
        ui.gap(body, 14);
        documents(ui, body);
        ui.gap(body, 8);
        ui.add(body, row(ui, "Лицензии компонентов", v -> licenses(ui)), 0);
        ui.gap(body, 16);
        long time = prefs(ui.activity).getLong("acceptedAt", 0);
        var date = android.text.format.DateFormat.getDateFormat(ui.activity);
        ui.add(body, ui.text("Согласие дано " + date.format(new Date(time)), 14, SUB, false), 0);
        var dialog = ui.alert().setTitle("О приложении").setView(scroll(ui, body))
                .setNegativeButton("Отозвать согласие", null)
                .setPositiveButton("Закрыть", null).show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> ui.alert()
                .setTitle("Отозвать согласие?")
                .setMessage("Текущий сеанс завершится. Сохранённые серверы, история и идентификатор останутся на устройстве. Чтобы снова подключиться, потребуется ваше согласие.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Отозвать", (d, which) -> {
                    dialog.dismiss();
                    revoke.run();
                }).show());
    }

    private static void open(Ui ui, Intent intent, String address) {
        try {
            ui.activity.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            var fallback = ui.text(address, 16, ACCENT, false);
            fallback.setTextIsSelectable(true);
            ui.pad(fallback, 20, 16);
            ui.alert().setTitle("Скопируйте адрес").setView(fallback).setPositiveButton("Закрыть", null).show();
        }
    }

    static String read(Context context, String file) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(context.getAssets().open(file),
                StandardCharsets.UTF_8))) {
            StringBuilder out = new StringBuilder();
            char[] chunk = new char[8192];
            for (int n; (n = reader.read(chunk)) != -1;) out.append(chunk, 0, n);
            return out.toString();
        }
    }

    private static void document(Ui ui, Document doc) {
        String address = SITE + doc.file;
        var text = ui.text("", 16, TEXT, false);
        ui.pad(text, 20, 14);
        text.setLineSpacing(ui.dp(3), 1f);
        text.setTextIsSelectable(true);
        try {
            String html = read(ui.activity, doc.file);
            int begin = html.indexOf("<article>");
            int end = html.indexOf("</article>");
            if (begin < 0 || end <= begin) throw new IOException();
            text.setText(Html.fromHtml(html.substring(begin + 9, end), Html.FROM_HTML_MODE_LEGACY));
        } catch (IOException e) {
            text.setText("Не удалось прочитать документ. Откройте его в браузере.");
        }
        ui.alert().setTitle(doc.title).setView(scroll(ui, text))
                .setNegativeButton("В браузере", (d, w) -> open(ui,
                        new Intent(Intent.ACTION_VIEW, Uri.parse(address)), address))
                .setPositiveButton("Закрыть", null).show();
    }

    private static void licenses(Ui ui) {
        try {
            var text = ui.text(read(ui.activity, "NOTICE.txt"), 14, TEXT, false);
            ui.pad(text, 20, 12);
            text.setTextIsSelectable(true);
            ui.alert().setTitle("Лицензии компонентов").setView(scroll(ui, text))
                    .setPositiveButton("Закрыть", null).show();
        } catch (IOException e) {
            Toast.makeText(ui.activity, "Не удалось открыть лицензии", Toast.LENGTH_SHORT).show();
        }
    }
}
