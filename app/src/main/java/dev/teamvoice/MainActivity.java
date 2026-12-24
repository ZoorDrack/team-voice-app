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
    private static final int AUDIO = 1, IMPORT = 2;
    private Ui ui;
    private SharedPreferences prefs;
    private VoiceService service;
    private LinearLayout root;
    private ScrollView login;
    private EditText address, nickname, password;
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

    @Override public void refresh() {
        if (service != null && service.rooms != null) {
            if (panel == null) {
                root.removeAllViews();
                panel = new ChannelPanel(ui, service, this::sound);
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
            boolean busy = service != null && service.active();
            address.setEnabled(!busy);
            nickname.setEnabled(!busy);
            password.setEnabled(!busy);
            connect.setEnabled(service != null && service.ready());
            connect.setAlpha(connect.isEnabled() ? 1 : .5f);
            connect.setText(busy ? "Отменить подключение" : "Подключиться");
            connect.setCompoundDrawables(null, null, busy ? null : ui.icon(R.drawable.arrow, BG, 22), null);
            identity.setText(service == null ? "Подготовка…" : service.identityLabel);
            identity.setEnabled(!busy && service != null && !service.identityBusy);
            status.setText(service == null ? "" : service.status);
            status.setTextColor(busy ? MINT : RED);
        }
    }

    @Override public void meter() { if (panel != null) panel.meter(); }
    @Override public void notice(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    private ScrollView buildLogin() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = ui.line(true);
        ui.pad(page, 24, 14);
        page.setFocusableInTouchMode(true);
        page.requestFocus();
        scroll.addView(page);
        LinearLayout top = ui.line(false);
        ui.fill(top, ui.text("TeamVoice", 21, TEXT, true));
        top.addView(ui.action(R.drawable.tune, "Настройки звука", TEXT, v -> sound()),
                ui.dp(46), ui.dp(46));
        ui.add(page, top, 0);
        ui.gap(page, 8);
        ui.add(page, ui.waveform(), 108);
        ui.gap(page, 14);
        ui.add(page, ui.text("Подключение", 29, TEXT, true), 0);
        ui.gap(page, 6);
        ui.add(page, ui.text("Укажите данные сервера TeamSpeak", 15, SUB, false), 0);
        ui.gap(page, 26);
        address = input(page, "АДРЕС СЕРВЕРА", "voice.example.org:9987", R.drawable.server,
                InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(prefs.getString("address", ""));
        nickname = input(page, "НИКНЕЙМ", "Ваше имя", R.drawable.person, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        nickname.setFilters(new InputFilter[]{new InputFilter.LengthFilter(30)});
        nickname.setText(prefs.getString("name", ""));
        password = input(page, "ПАРОЛЬ СЕРВЕРА", "Если требуется", R.drawable.lock,
                InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setImeOptions(EditorInfo.IME_ACTION_DONE);
        password.setOnEditorActionListener((v, action, key) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            submit();
            return true;
        });
        ui.gap(page, 6);
        connect = ui.button("Подключиться", MINT, BG, v -> submit());
        ui.pad(connect, 18, 15);
        ui.add(page, connect, 0);
        status = ui.text("", 14, RED, false);
        status.setGravity(Gravity.CENTER);
        status.setMinHeight(ui.dp(36));
        ui.add(page, status, 0);
        ui.add(page, ui.label("ИДЕНТИФИКАТОР TEAMSPEAK"), 28);
        identity = ui.oneLine("", 13, SUB, false);
        identity.setCompoundDrawables(ui.icon(R.drawable.fingerprint, MINT, 22), null,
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

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == IMPORT && result == RESULT_OK && data != null && data.getData() != null && service != null) {
            service.loadIdentity(data.getData());
            refresh();
        }
    }

    private void submit() {
        if (service == null || !service.ready()) return;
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
        String secret = password.getText().toString();
        password.setText("");
        service.connect(endpoint, name, secret);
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
