package dev.teamvoice;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.function.BiConsumer;

import static dev.teamvoice.Ui.*;

final class ServerEditor {
    final ScrollView body;
    final ServerBook.Profile original;
    private final ServerBook book;
    private final Ui ui;
    private final EditText title, address, nick, channel;
    private final PasswordField password, roomPassword;
    private final TextView save, join, identity;
    private final Switch auto, muted;
    private final LinearLayout roomSecret;
    private final BiConsumer<Login, Boolean> onSave;
    private boolean ready, saving;

    ServerEditor(Ui ui, ServerBook book, ServerBook.Profile original, Runnable close, Runnable remove,
                 Runnable importIdentity, BiConsumer<Login, Boolean> onSave) {
        this.ui = ui;
        this.book = book;
        this.original = original;
        this.onSave = onSave;
        ServerBook.Profile p = original == null ? new ServerBook.Profile() : original;
        body = new ScrollView(ui.activity);
        LinearLayout page = ui.line(true);
        ui.pad(page, 14, 14);
        page.setFocusableInTouchMode(true);
        page.requestFocus();
        body.addView(page);
        LinearLayout bar = ui.line(false);
        bar.addView(ui.action(R.drawable.back, "Назад", TEXT, v -> close.run()), ui.dp(44), ui.dp(44));
        ui.gap(bar, 12);
        ui.fill(bar, ui.oneLine(original == null ? "Новый сервер" : "Изменить сервер", 21, TEXT, true));
        if (original != null) bar.addView(ui.action(R.drawable.bin, "Удалить сервер", RED, v -> remove.run()),
                ui.dp(44), ui.dp(44));
        ui.add(page, bar, 0);
        ui.gap(page, 4);

        LinearLayout connection = card(page);
        title = field(connection, "Название", "Как на сервере", 0);
        title.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        title.setText(p.title);
        address = field(connection, "Адрес", "Домен или IP:порт", InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(p.address);
        password = secret(connection, "Пароль сервера");

        LinearLayout user = card(page);
        identity = ui.oneLine("Идентификатор TeamSpeak", 14, TEXT, true);
        identity.setCompoundDrawables(ui.icon(R.drawable.fingerprint, ACCENT, 21), null,
                ui.icon(R.drawable.next, SUB, 18), null);
        identity.setCompoundDrawablePadding(ui.dp(9));
        identity.setBackground(ui.touch(PANEL, 9));
        identity.setOnClickListener(v -> importIdentity.run());
        ui.add(user, identity, 40);
        nick = field(user, "Ник", "Ваше имя", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        nick.setFilters(new InputFilter[]{new InputFilter.LengthFilter(30)});
        nick.setText(p.nick);

        LinearLayout prefs = card(page);
        auto = toggle(prefs, "Подключаться при запуске", p.auto);
        muted = toggle(prefs, "Выключать микрофон при входе", p.muted);
        if (book.all().stream().anyMatch(other -> other.auto && (original == null || !original.key().equals(other.key())))) {
            ui.add(prefs, ui.text("Автоподключение заменит выбранный ранее сервер.", 12, SUB, false), 0);
        }
        LinearLayout destination = card(page);
        ui.add(destination, ui.text("Исходный канал", 14, TEXT, true), 28);
        LinearLayout row = ui.line(false);
        channel = compactInput("По умолчанию", 0);
        ui.fill(row, channel);
        channel.setText(p.channel);
        ImageView choose = ui.action(R.drawable.pin, "Выбрать канал", ACCENT, v -> channels());
        choose.setBackground(ui.touch(PANEL, 9));
        row.addView(choose, ui.dp(44), ui.dp(44));
        ui.add(destination, row, 0);
        roomSecret = ui.line(true);
        ui.add(destination, roomSecret, 0);
        roomPassword = secret(roomSecret, "Пароль канала");
        roomPassword.remember.setText("Запомнить пароль канала");

        ui.gap(page, 16);
        LinearLayout actions = ui.line(false);
        save = ui.button("Сохранить", TILE, TEXT, v -> submit(false));
        join = ui.button("Сохранить и войти", BLUE, TEXT, v -> submit(true));
        save.setTextSize(14);
        join.setTextSize(14);
        ui.pad(save, 14, 12);
        actions.addView(save);
        ui.gap(actions, 8);
        ui.fill(actions, join);
        ui.add(page, actions, 0);
        ui.gap(page, 8);
        password.onReady = roomPassword.onReady = this::buttons;
        TextWatcher watch = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { bind(); }
        };
        address.addTextChangedListener(watch);
        channel.addTextChangedListener(watch);
        bind();
    }

    private LinearLayout card(LinearLayout page) {
        LinearLayout card = ui.line(true);
        card.setBackground(ui.box(PANEL, 15, 0));
        ui.pad(card, 14, 7);
        ui.gap(page, 11);
        ui.add(page, card, 0);
        return card;
    }

    private Switch toggle(LinearLayout card, String label, boolean on) {
        Switch toggle = new Switch(ui.activity);
        toggle.setText(label);
        toggle.setTextSize(14);
        toggle.setTextColor(TEXT);
        toggle.setMinHeight(ui.dp(44));
        toggle.setSwitchPadding(ui.dp(6));
        toggle.setChecked(on);
        ui.add(card, toggle, 0);
        return toggle;
    }

    private void style(EditText input) {
        input.setCompoundDrawables(null, null, null, null);
        input.setBackground(ui.box(0xff263148, 12, 0));
        input.setTextSize(14);
        input.setMinHeight(ui.dp(40));
        input.setHintTextColor(0xffa4b3cc);
        ui.pad(input, 10, 7);
    }

    private EditText compactInput(String hint, int type) {
        EditText input = ui.field(hint, R.drawable.server, type);
        style(input);
        return input;
    }

    private EditText field(LinearLayout parent, String name, String hint, int type) {
        LinearLayout row = ui.line(false);
        row.addView(ui.text(name, 14, TEXT, true), ui.dp(84), -2);
        EditText input = compactInput(hint, type);
        ui.fill(row, input);
        ui.add(parent, row, 47);
        return input;
    }

    private PasswordField secret(LinearLayout container, String hint) {
        LinearLayout row = ui.line(false);
        row.addView(ui.text("Пароль", 14, TEXT, true), ui.dp(84), -2);
        PasswordField field = new PasswordField(ui, null, hint);
        style(field.input);
        ui.fill(row, field.input);
        ImageView eye = ui.action(R.drawable.hidden, "Показать пароль", SUB, v -> {});
        eye.setBackground(ui.touch(PANEL, 9));
        row.addView(eye, ui.dp(42), ui.dp(44));
        field.visibility(eye, ui);
        ui.add(container, row, 47);
        field.remember.setTextSize(13);
        field.remember.setTextColor(SUB);
        ui.add(container, field.remember, 38);
        return field;
    }

    private String endpoint() {
        try { return Endpoint.parse(value(address)).scope(); }
        catch (IllegalArgumentException invalid) { return ""; }
    }

    private void bind() {
        String key = endpoint();
        password.bind(key);
        roomPassword.bind(ServerBook.Profile.roomKey(key, value(channel)));
        roomSecret.setVisibility(value(channel).isEmpty() ? View.GONE : View.VISIBLE);
        buttons();
    }

    private void channels() {
        String[] names = book.paths(endpoint());
        if (names.length == 0) {
            new AlertDialog.Builder(ui.activity).setTitle("Исходный канал")
                    .setMessage("Введите путь, например Игры/Команда, или номер в формате /12. После первого подключения здесь появится список каналов.")
                    .setPositiveButton("Понятно", null).show();
            return;
        }
        String[] labels = new String[names.length + 1];
        labels[0] = "По умолчанию";
        System.arraycopy(names, 0, labels, 1, names.length);
        new AlertDialog.Builder(ui.activity).setTitle("Исходный канал")
                .setItems(labels, (d,i) -> channel.setText(i == 0 ? "" : labels[i])).show();
    }

    void update(VoiceService service) {
        ready = service != null && service.ready();
        String id = service == null ? "Подготовка…" : service.identityLabel;
        identity.setText(ui.activity.getString(R.string.identity, id));
        identity.setEnabled(service != null && !service.identityBusy);
        buttons();
    }

    private void buttons() {
        boolean enabled = !saving && password.ready() && roomPassword.ready();
        save.setEnabled(enabled);
        join.setEnabled(enabled && ready);
        save.setAlpha(save.isEnabled() ? 1f : .45f);
        join.setAlpha(join.isEnabled() ? 1f : .45f);
    }

    void saving(boolean active) { saving = active; buttons(); }
    void hideSecrets() { password.hide(); roomPassword.hide(); }
    private static String value(EditText input) { return input.getText().toString().trim(); }

    private void submit(boolean connect) {
        if (saving || !password.ready() || !roomPassword.ready()) return;
        ServerBook.Profile p = new ServerBook.Profile();
        p.address = value(address);
        p.nick = value(nick);
        p.title = value(title);
        p.channel = value(channel);
        p.auto = auto.isChecked();
        p.muted = muted.isChecked();
        if (endpoint().isEmpty()) {
            address.setError("Проверьте адрес и порт");
            address.requestFocus();
            return;
        }
        if (original != null && original.key().equals(p.key())) {
            p.server = original.server;
            p.uid = original.uid;
        } else if (book.find(p.key()) != null) {
            address.setError("Этот сервер уже есть в списке");
            address.requestFocus();
            return;
        }
        if (p.nick.length() < 3) {
            nick.setError("Не менее трёх символов");
            nick.requestFocus();
            return;
        }
        Login login = new Login(p, password.current(), roomPassword.current());
        p.prompt = !login.server.remember && !login.server.password.isEmpty();
        p.promptRoom = !login.channel.remember && !login.channel.password.isEmpty();
        if (p.auto && (p.prompt || p.promptRoom)) {
            new AlertDialog.Builder(ui.activity).setTitle("Автоподключение")
                    .setMessage("Для автоматического входа отметьте сохранение введённых паролей или отключите автоподключение.")
                    .setPositiveButton("Понятно", null).show();
            return;
        }
        onSave.accept(login, connect);
    }
}
