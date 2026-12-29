package dev.teamvoice;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import static dev.teamvoice.Ui.*;

public final class MainActivity extends Activity implements VoiceService.Listener {
    private static final int AUDIO = 1, IMPORT = 2, PHOTO = 3, SOUND = 100;
    private SoundDialog settingsDialog;
    private EventDialog eventDialog;
    private String photoScope;
    private Ui ui;
    private SharedPreferences prefs;
    private VoiceService service;
    private LinearLayout root;
    private ServerBook book;
    private PasswordStore secrets;
    private ServerEditor editor;
    private Login pendingLogin;
    private boolean launch, loading, bound;
    private int generation;
    private ChannelPanel panel;
    private boolean visible;

    private final ServiceConnection binding = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!Legal.accepted(MainActivity.this)) return;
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
        setContentView(root);
        // Installing the decor reads navigation contrast from the theme, overwriting earlier calls.
        configureSystemBars();
        launch = state == null && !getIntent().hasExtra(CallAlerts.SESSION);
        if (!Legal.accepted(this)) {
            screen(Legal.welcome(ui, this::startClient));
            return;
        }
        startClient();
    }

    private void startClient() {
        if (book != null || !Legal.accepted(this)) return;
        book = new ServerBook(prefs);
        secrets = new PasswordStore(this);
        refresh();
        bound = bindService(new Intent(this, VoiceService.class), binding, Context.BIND_AUTO_CREATE);
    }

    private void revokeConsent() {
        Legal.revoke(this);
        generation++;
        launch = false;
        pendingLogin = null;
        if (settingsDialog != null) settingsDialog.dialog.dismiss();
        if (service != null) {
            service.listen(null);
            if (service.active()) service.disconnect("");
        }
        recreate();
    }

    private void configureSystemBars() {
        var window = getWindow();
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 28) window.setNavigationBarDividerColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        } else {
            // Reserve bar space in the content, keeping both system bars visible.
            window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                applyInsets(safe.left, safe.top, safe.right, safe.bottom,
                        insets.isVisible(WindowInsets.Type.ime()));
            } else {
                int bottom = insets.getSystemWindowInsetBottom();
                // Before API 30 adjustResize reports the keyboard in the bottom system inset.
                applyInsets(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), bottom,
                        bottom > Math.max(ui.dp(80), insets.getStableInsetBottom()));
            }
            return insets;
        });
    }

    private void applyInsets(int left, int top, int right, int bottom, boolean keyboard) {
        View content = root.getChildAt(0);
        int nav = keyboard ? 0 : bottom;
        boolean connected = panel != null && content == panel.body;
        if (connected) {
            panel.navigationInset(nav);
            // Edge-to-edge windows show our top inset behind the clock and system icons.
            // The connected screen already draws its own bottom shade inside DockLayout.
            if (top == 0) root.setForeground(null);
            else if (root.getForeground() == null || root.getForeground().getIntrinsicHeight() != top) {
                var status = new GradientDrawable();
                status.setColor(PANEL);
                status.setSize(-1, top);
                root.setForeground(status);
            }
        }
        if (content instanceof ScrollView scroll) {
            // Bookmarks and the server editor also scroll behind the buttons.
            scroll.setClipToPadding(false);
            if (scroll.getPaddingBottom() != nav) {
                scroll.setPadding(0, 0, 0, nav);
                if (nav > 0) {
                    // The shade belongs to the window. A ScrollView foreground moves with its rows.
                    var shade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[]{NAV_SHADE & 0x00ffffff, NAV_SHADE, NAV_SHADE, NAV_SHADE});
                    shade.setSize(-1, nav + nav / 2);
                    root.setForeground(shade);
                } else root.setForeground(null);
            }
        }
        int padding = connected || content instanceof ScrollView ? bottom - nav : bottom;
        root.setPadding(left, top, right, padding);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openAlert();
    }

    private void openAlert() {
        if (!visible || service == null || panel == null || !getIntent().hasExtra(CallAlerts.SESSION)) return;
        Intent intent = getIntent();
        if (service.sessionId.equals(intent.getStringExtra(CallAlerts.SESSION))) {
            panel.showChat(intent.getLongExtra(CallAlerts.CHAT, -1));
        }
        intent.removeExtra(CallAlerts.SESSION);
        intent.removeExtra(CallAlerts.CHAT);
    }

    @Override public boolean reading(long channel) {
        return visible && hasWindowFocus() && panel != null && panel.reading(channel);
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (service != null) service.listen(this);
    }

    @Override protected void onPause() {
        if (service != null) service.hold(false);
        if (editor != null) editor.hideSecrets();
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus && service != null) service.hold(false);
        if (focus && panel != null) panel.clearVisibleAlert();
    }

    @Override protected void onStop() {
        visible = false;
        if (service != null) service.listen(null);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (eventDialog != null) eventDialog.dismiss();
        if (settingsDialog != null) settingsDialog.dialog.dismiss();
        if (bound) unbindService(binding);
        super.onDestroy();
    }

    private void screen(View content) {
        if (root.getChildAt(0) == content) return;
        boolean connected = panel != null && content == panel.body;
        if (Build.VERSION.SDK_INT < 35) getWindow().setStatusBarColor(connected ? PANEL : BG);
        root.setForeground(null);
        root.setForegroundGravity((connected ? Gravity.TOP : Gravity.BOTTOM) | Gravity.FILL_HORIZONTAL);
        root.removeAllViews();
        int width = getResources().getConfiguration().screenWidthDp > 600 ? ui.dp(560) : -1;
        root.addView(content, width, -1);
        root.requestApplyInsets();
    }

    @Override public void refresh() {
        if (book == null || !Legal.accepted(this)) return;
        if (settingsDialog != null) settingsDialog.updateIdentity(service, loading);
        if (service != null && service.active()) {
            launch = false;
            editor = null;
            if (service.rooms != null) {
                if (panel == null) {
                    panel = new ChannelPanel(ui, service, () -> settings(null), this::pickPhoto);
                    screen(panel.body);
                    setVolumeControlStream(AudioManager.STREAM_VOICE_CALL);
                }
                panel.refresh();
                openAlert();
            } else {
                panel = null;
                LinearLayout progress = ui.line(true);
                ui.pad(progress, 24, 24);
                progress.setGravity(Gravity.CENTER);
                progress.addView(new android.widget.ProgressBar(this));
                ui.gap(progress, 20);
                ui.add(progress, ui.centeredTitle(service.status, 18), 0);
                ui.gap(progress, 24);
                ui.add(progress, ui.button("Отменить подключение", TILE, TEXT, v -> service.disconnect("")), 0);
                screen(progress);
            }
            return;
        }
        panel = null;
        setVolumeControlStream(AudioManager.USE_DEFAULT_STREAM_TYPE);
        if (editor != null) {
            editor.update(service);
            screen(editor.body);
            return;
        }
        if (visible && launch && service != null && service.ready()) {
            launch = false;
            for (ServerBook.Profile p : book.all()) if (p.auto) {
                open(p);
                return;
            }
        }
        screen(home());
    }

    @Override public void meter() { if (panel != null) panel.meter(); }
    @Override public void notice(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    private ScrollView home() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = ui.line(true);
        ui.pad(page, 17, 14);
        scroll.addView(page);
        LinearLayout bar = ui.line(false);
        ui.brand(bar);
        bar.addView(ui.action(R.drawable.tune, "Настройки", TEXT, v -> settings(this::showIdentity)), ui.dp(44), ui.dp(44));
        ui.add(page, bar, 0);
        ui.gap(page, 24);
        LinearLayout heading = ui.line(false);
        ui.fill(heading, ui.text("Мои серверы", 25, TEXT, true));
        android.widget.ImageView add = ui.action(R.drawable.add, "Добавить сервер", TEXT, v -> edit(null));
        add.setBackground(ui.touch(BLUE, 14));
        heading.addView(add, ui.dp(44), ui.dp(44));
        ui.add(page, heading, 0);
        ui.gap(page, 14);
        var profiles = book.all();
        if (profiles.isEmpty()) {
            LinearLayout empty = ui.line(true);
            empty.setBackground(ui.box(PANEL, 18, 0));
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            ui.pad(empty, 20, 32);
            empty.addView(ui.image(R.drawable.bookmark, ACCENT, 40), ui.dp(40), ui.dp(40));
            ui.gap(empty, 16);
            ui.add(empty, ui.centeredTitle("Первое подключение", 18), 0);
            ui.gap(empty, 6);
            TextView detail = ui.text("Сохраните адрес TeamSpeak и ник, чтобы входить одним нажатием.", 14, SUB, false);
            detail.setGravity(Gravity.CENTER);
            ui.add(empty, detail, 0);
            ui.gap(empty, 24);
            ui.add(empty, ui.button("Добавить сервер", BLUE, TEXT, v -> edit(null)), 0);
            ui.add(page, empty, 0);
        }
        for (ServerBook.Profile p : profiles) {
            var card = new ServerCard(ui, p);
            card.body.setOnClickListener(v -> open(p));
            card.body.setFocusable(true);
            card.body.setOnLongClickListener(v -> { edit(p); return true; });
            card.action(R.drawable.edit, "Изменить " + p.label(), TEXT, v -> edit(p));
            ui.add(page, card.body, 0);
            ui.gap(page, 10);
        }
        if (!profiles.isEmpty()) {
            TextView hint = ui.text(loading ? "Загрузка данных…" : "Нажмите на сервер для подключения", 13, SUB, false);
            hint.setGravity(Gravity.CENTER);
            ui.add(page, hint, 36);
        }
        if (service != null && !service.status.isEmpty()) {
            TextView status = ui.text(service.status, 14, RED, false);
            status.setGravity(Gravity.CENTER);
            ui.pad(status, 2, 8);
            ui.add(page, status, 0);
        }
        return scroll;
    }

    private void edit(ServerBook.Profile profile) {
        if (loading) return;
        launch = false;
        editor = new ServerEditor(ui, book, profile, this::homeScreen, () -> delete(profile),
                this::showIdentity, this::save);
        refresh();
    }

    private void homeScreen() {
        if (loading) return;
        editor = null;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        refresh();
    }

    @Override public void onBackPressed() {
        if (panel != null && panel.closeChat()) return;
        if (editor != null) homeScreen();
        else super.onBackPressed();
    }

    private void delete(ServerBook.Profile profile) {
        if (profile == null || loading) return;
        ui.alert().setTitle("Удалить сервер?")
                .setMessage(profile.label() + ", пароли и локальная история чатов будут удалены с устройства.")
                .setPositiveButton("Удалить", (d,w) -> save(null, false))
                .setNegativeButton("Отмена", null).show();
    }

    private void save(Login login, boolean connect) {
        if (loading || editor == null) return;
        ServerBook.Profile before = editor.original;
        loading = true;
        editor.saving(true);
        secrets.editProfile(before, login, () -> {
            book.save(before, login == null ? null : login.profile);
            if (before != null && (login == null || !before.key().equals(login.profile.key())))
                new ChatStore(this).forget(before.key());
            if (isDestroyed()) return;
            loading = false;
            if (service != null) service.status = "";
            homeScreen();
            if (connect && login != null && visible) connect(login);
        }, () -> {
            if (isDestroyed()) return;
            loading = false;
            if (editor != null) editor.saving(false);
            notice("Не удалось сохранить пароли. Проверьте хранилище Android и идентификатор сервера.");
        });
    }

    private void open(ServerBook.Profile profile) {
        if (loading) return;
        if (service == null || !service.ready()) {
            notice("Идентификатор ещё не готов");
            return;
        }
        if (profile.prompt || profile.promptRoom) {
            edit(profile);
            notice("Для входа введите несохранённый пароль");
            return;
        }
        loading = true;
        int token = ++generation;
        screen(home());
        secrets.open(profile, login -> {
            if (token != generation || isDestroyed()) return;
            loading = false;
            if (visible) connect(login);
        }, () -> {
            if (token != generation || isDestroyed()) return;
            loading = false;
            notice("Не удалось прочитать пароль. Измените запись сервера.");
            edit(profile);
        });
    }

    private void connect(Login login) {
        if (!Legal.accepted(this)) return;
        if (service == null || !service.ready() || service.active()) return;
        if (!login.matches()) {
            notice("Проверьте сохранённые пароли и идентификатор сервера");
            edit(login.profile);
            return;
        }
        var missing = new java.util.ArrayList<String>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            missing.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("askedAlerts", false)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
            prefs.edit().putBoolean("askedAlerts", true).apply();
        }
        if (!missing.isEmpty()) {
            pendingLogin = login;
            requestPermissions(missing.toArray(new String[0]), AUDIO);
            return;
        }
        service.connect(login);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != AUDIO || pendingLogin == null) return;
        Login login = pendingLogin;
        pendingLogin = null;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) connect(login);
        else {
            notice("Для голосовой связи нужен доступ к микрофону");
            refresh();
        }
    }

    private void settings(Runnable identity) {
        var options = new SoundDialog(ui, prefs, service == null ? null : service.audio,
                () -> { if (service != null) service.applySettings(); },
                () -> eventDialog = new EventDialog(ui, this::pickSound, () -> eventDialog = null),
                identity, () -> {
                    if (service != null) BlockDialog.show(ui, service);
                    else notice("Служба ещё запускается. Попробуйте снова.");
                }, this::revokeConsent);
        settingsDialog = options;
        options.updateIdentity(service, loading);
        options.dialog.setOnDismissListener(d -> {
            if (settingsDialog == options) settingsDialog = null;
        });
    }

    private void pickSound(SoundEvent event) {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"), SOUND + event.ordinal());
        } catch (android.content.ActivityNotFoundException ex) {
            notice("В системе нет приложения для выбора аудио");
        }
    }

    private void importSound(SoundEvent event, android.net.Uri uri) {
        var pack = new SoundPack(this);
        new Thread(() -> {
            try {
                pack.importClip(event, uri);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    if (eventDialog != null) eventDialog.refresh(event);
                    notice("Звук сохранён · " + event.label);
                });
            } catch (java.io.IOException | RuntimeException e) {
                runOnUiThread(() -> {
                    if (!isDestroyed()) notice("Выберите аудиофайл до 10 секунд и 5 МБ. Прежний звук сохранён.");
                });
            }
        }, "Import notification sound").start();
    }

    private void showIdentity() {
        if (service == null || service.active() || service.identityBusy || loading) return;
        ui.alert().setTitle("Идентификатор TeamSpeak")
                .setMessage(service.identityLabel + "\n\nЭтот идентификатор используется для всех серверов. Можно импортировать свой файл .ini из TeamSpeak. " +
                        "Текущий локальный идентификатор будет заменён. Храните исходный файл в тайне.")
                .setNeutralButton("Вставить вручную", (d, w) -> pasteIdentity())
                .setPositiveButton("Из файла", (d, which) -> {
                    Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                    startActivityForResult(open, IMPORT);
                }).setNegativeButton("Закрыть", null).show();
    }

    private void pasteIdentity() {
        LinearLayout body = ui.line(true);
        ui.pad(body, 20, 12);
        ui.add(body, ui.text("Вставьте значение identity или весь экспорт INI. Публичный UID для входа не подходит. После проверки ключ будет заменён для всех серверов.", 14, SUB, false), 0);
        ui.gap(body, 14);
        var key = ui.field("Ключ TeamSpeak", R.drawable.fingerprint,
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        key.setSingleLine(false);
        key.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        key.setMaxLines(5);
        key.setSaveEnabled(false);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(65536)});
        ui.add(body, key, 0);
        var dialog = ui.dialog("Вставить идентификатор", body, () -> {
            if (service != null) service.loadIdentity(null, key.getText().toString());
            refresh();
        }, "Импортировать");
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d -> key.getText().clear());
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
        if (request >= SOUND && request < SOUND + SoundEvent.values().length) {
            if (result == RESULT_OK && data != null && data.getData() != null)
                importSound(SoundEvent.values()[request - SOUND], data.getData());
            return;
        }
        if (request == PHOTO && photoScope != null) {
            String scope = photoScope;
            photoScope = null;
            if (result == RESULT_OK && data != null && data.getData() != null) {
                if (scope.startsWith("avatar:")) {
                    if (service != null && scope.equals("avatar:" + service.sessionId))
                        service.uploadAvatar(service.sessionId, data.getData());
                    else notice("Подключение изменилось. Выберите аватар ещё раз.");
                    return;
                }
                ui.artwork.importPhoto(scope, data.getData(), ok -> {
                    if (isDestroyed()) return;
                    if (ok) refresh();
                    else notice("Не удалось открыть изображение. Выберите файл до 20 МБ.");
                });
            }
        }
        if (request == IMPORT && result == RESULT_OK && data != null && data.getData() != null && service != null) {
            service.loadIdentity(data.getData(), null);
            refresh();
        }
    }

}
