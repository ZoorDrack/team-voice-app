package dev.teamvoice;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import static dev.teamvoice.Ui.*;

public final class MainActivity extends Activity implements VoiceService.Listener {
    private static final int AUDIO = 1, IMPORT = 2, PHOTO = 3;
    private String photoScope;
    private Ui ui;
    private SharedPreferences prefs;
    private VoiceService service;
    private LinearLayout root;
    private ScrollView login;
    private EditText address, nickname;
    private PasswordField password;
    private boolean wasActive;
    private TextView connect, identity, status;
    private ChannelPanel panel;
    private boolean visible;

    private final ServiceConnection binding = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((VoiceService.Local) binder).service();
            if (visible) service.listen(MainActivity.this);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            refresh();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        if (state != null) photoScope = state.getString("photoScope");
        prefs = getSharedPreferences("voice", MODE_PRIVATE);
        root = ui.line(true);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(BG);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        setContentView(root);
        login = buildLogin();
        bindPassword();
        refresh();
        bindService(new Intent(this, VoiceService.class), binding, Context.BIND_AUTO_CREATE);
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (service != null) service.listen(this);
    }

    @Override protected void onPause() {
        if (service != null) service.hold(false);
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus && service != null) service.hold(false);
    }

    @Override protected void onStop() {
        visible = false;
        if (service != null) service.listen(null);
        super.onStop();
    }

    @Override protected void onDestroy() {
        unbindService(binding);
        super.onDestroy();
    }

    private void bindPassword() {
        if (service != null && service.active()) return;
        try { password.bind(Endpoint.parse(address.getText().toString()).scope()); }
        catch (IllegalArgumentException invalid) { password.bind(""); }
    }

    private void updateButton() {
        connect.setEnabled(service != null && service.ready() && password.ready());
        connect.setAlpha(connect.isEnabled() ? 1 : .5f);
    }

    @Override public void refresh() {
        boolean busy = service != null && service.active();
        if (busy && !wasActive) password.bind("");
        if (!busy && wasActive) bindPassword();
        wasActive = busy;
        if (service != null && service.rooms != null) {
            if (panel == null) {
                root.removeAllViews();
                panel = new ChannelPanel(ui, service, this::sound, this::pickPhoto);
                ui.fill(root, panel.body);
                setVolumeControlStream(AudioManager.STREAM_VOICE_CALL);
            }
            panel.refresh();
        } else {
            if (root.getChildAt(0) != login) {
                panel = null;
                root.removeAllViews();
                int width = getResources().getConfiguration().screenWidthDp > 560 ? ui.dp(540) : -1;
                root.addView(login, width, -1);
                setVolumeControlStream(AudioManager.USE_DEFAULT_STREAM_TYPE);
            }

            address.setEnabled(!busy);
            nickname.setEnabled(!busy);
            password.enable(!busy);
            updateButton();
            connect.setText(busy ? "Отменить подключение" : "Подключиться");
            connect.setCompoundDrawables(null, null, busy ? null : ui.icon(R.drawable.arrow, TEXT, 22), null);
            identity.setText(service == null ? "Подготовка…" : service.identityLabel);
            identity.setEnabled(!busy && service != null && !service.identityBusy);
            status.setText(service == null ? "" : service.status);
            status.setTextColor(busy ? ACCENT : RED);
        }
    }

    @Override public void meter() { if (panel != null) panel.meter(); }
    @Override public void notice(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    private ScrollView buildLogin() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = ui.line(true);
        ui.pad(page, 20, 12);
        page.setFocusableInTouchMode(true);
        page.requestFocus();
        scroll.addView(page);
        LinearLayout top = ui.line(false);
        ui.brand(top);
        top.addView(ui.action(R.drawable.tune, "Настройки звука", TEXT, v -> sound()),
                ui.dp(46), ui.dp(46));
        ui.add(page, top, 0);
        ui.gap(page, 14);
        LinearLayout hero = ui.line(true);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setBackground(ui.artwork.builtIn(0, 16));
        ui.pad(hero, 18, 16);
        TextView heading = ui.text("Подключение", 26, TEXT, true);
        ui.shadow(heading);
        ui.add(hero, heading, 0);
        TextView subtitle = ui.text("Голосовой сервер TeamSpeak", 14, TEXT, false);
        ui.shadow(subtitle);
        ui.add(hero, subtitle, 0);
        ui.add(page, hero, 110);
        ui.gap(page, 22);
        address = input(page, "АДРЕС СЕРВЕРА", "voice.example.org:9987", R.drawable.server,
                InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(prefs.getString("address", ""));
        nickname = input(page, "НИКНЕЙМ", "Ваше имя", R.drawable.person, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        nickname.setFilters(new InputFilter[]{new InputFilter.LengthFilter(30)});
        nickname.setText(prefs.getString("name", ""));
        ui.add(page, ui.label("ПАРОЛЬ СЕРВЕРА"), 0);
        ui.gap(page, 7);
        password = new PasswordField(ui, page, "Если требуется");
        password.onReady = this::updateButton;
        address.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) { bindPassword(); }
        });
        password.input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        password.input.setOnEditorActionListener((v, action, key) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            submit();
            return true;
        });
        ui.gap(page, 6);
        connect = ui.button("Подключиться", BLUE, TEXT, v -> submit());
        ui.pad(connect, 18, 15);
        ui.add(page, connect, 0);
        status = ui.text("", 14, RED, false);
        status.setGravity(Gravity.CENTER);
        status.setMinHeight(ui.dp(36));
        ui.add(page, status, 0);
        ui.add(page, ui.label("ИДЕНТИФИКАТОР TEAMSPEAK"), 28);
        identity = ui.oneLine("", 13, SUB, false);
        identity.setCompoundDrawables(ui.icon(R.drawable.fingerprint, ACCENT, 22), null,
                ui.icon(R.drawable.next, SUB, 19), null);
        identity.setCompoundDrawablePadding(ui.dp(10));
        identity.setBackground(ui.touch(PANEL, 14));
        identity.setOnClickListener(v -> showIdentity());
        ui.pad(identity, 14, 15);
        ui.add(page, identity, 0);
        return scroll;
    }

    private EditText input(LinearLayout page, String label, String hint, int icon, int type) {
        ui.add(page, ui.label(label), 0);
        ui.gap(page, 7);
        EditText input = ui.field(hint, icon, type);
        ui.add(page, input, 0);
        ui.gap(page, 17);
        return input;
    }

    private void showIdentity() {
        new AlertDialog.Builder(this).setTitle("Идентификатор TeamSpeak")
                .setMessage(service.identityLabel + "\n\nМожно импортировать свой файл .ini из TeamSpeak. " +
                        "Текущий локальный идентификатор будет заменён. Храните исходный файл в тайне.")
                .setPositiveButton("Импортировать", (d, which) -> {
                    Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                    startActivityForResult(open, IMPORT);
                }).setNegativeButton("Закрыть", null).show();
    }

    private void pickPhoto(String scope) {
        photoScope = scope;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PHOTO);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("photoScope", photoScope);
        super.onSaveInstanceState(out);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PHOTO && photoScope != null) {
            String scope = photoScope;
            photoScope = null;
            if (result == RESULT_OK && data != null && data.getData() != null) {
                ui.artwork.importPhoto(scope, data.getData(), ok -> {
                    if (isDestroyed()) return;
                    if (ok) refresh();
                    else notice("Не удалось открыть изображение. Выберите файл до 20 МБ.");
                });
            }
        }
        if (request == IMPORT && result == RESULT_OK && data != null && data.getData() != null && service != null) {
            service.loadIdentity(data.getData());
            refresh();
        }
    }

    private void submit() {
        if (service == null || !service.ready() || !password.ready()) return;
        if (service.active()) {
            service.disconnect("");
            return;
        }
        String host = address.getText().toString().trim(), name = nickname.getText().toString().trim();
        Endpoint endpoint;
        try { endpoint = Endpoint.parse(host); }
        catch (IllegalArgumentException e) {
            address.setError("Введите домен или IP и при необходимости порт");
            address.requestFocus();
            return;
        }
        if (name.length() < 3) {
            nickname.setError("Не менее трёх символов");
            nickname.requestFocus();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(Build.VERSION.SDK_INT >= 33 ?
                    new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS} :
                    new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO);
            return;
        }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        prefs.edit().putString("name", name).putString("address", host).apply();
        service.connect(endpoint, name, password.take());
        if (!service.active()) bindPassword();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != AUDIO) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) submit();
        else notice("Для голосовой связи нужен доступ к микрофону");
    }

    private void sound() {
        new SoundDialog(ui, prefs, () -> { if (service != null) service.applySettings(); });
    }
}
