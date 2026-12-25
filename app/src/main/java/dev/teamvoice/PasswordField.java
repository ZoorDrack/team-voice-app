package dev.teamvoice;

import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Toast;

final class PasswordField {
    final EditText input;
    final CheckBox remember;
    private final PasswordStore store;
    private String scope = "", pin = "";
    private int generation;
    private boolean restoring, shown, restored;
    private final boolean editing;
    private ImageView eye;
    private boolean enabled = true;
    private boolean loading;
    Runnable onReady = () -> {};

    PasswordField(Ui ui, LinearLayout parent, String hint) {
        this(ui, parent, hint, new PasswordStore(ui.activity));
    }

    PasswordField(Ui ui, LinearLayout parent, String hint, PasswordStore store) {
        this.store = store;
        this.editing = parent == null;
        input = ui.field(hint, R.drawable.lock, InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if (parent != null) ui.add(parent, input, 0);
        remember = new CheckBox(ui.activity);
        remember.setText("Запомнить пароль");
        remember.setTextColor(Ui.TEXT);
        remember.setTextSize(14);
        remember.setPadding(ui.dp(6), 0, 0, 0);
        remember.setOnCheckedChangeListener((box, checked) -> {
            if (!restoring && !checked && !scope.isEmpty()) {
                if (!editing) store.forget(scope);
                if (restored) input.setText("");
                restored = false;
                pin = "";
            }
        });
        if (parent != null) ui.add(parent, remember, 46);
    }

    void bind(String key) {
        if (scope.equals(key)) return;
        int token = ++generation;
        scope = key;
        pin = "";
        restored = false;
        hide();
        input.setText("");
        restoring = true;
        remember.setChecked(false);
        restoring = false;
        loading = !scope.isEmpty();
        enable(enabled);
        onReady.run();
        if (!loading) return;
        store.load(scope, entry -> {
            if (token != generation) return;
            if (entry != null) {
                restored = true;
                pin = entry.pin;
                input.setText(entry.password);
                remember.setChecked(true);
            }
            finishLoad();
        }, () -> {
            if (token != generation) return;
            Toast.makeText(input.getContext(), "Не удалось прочитать сохранённый пароль", Toast.LENGTH_LONG).show();
            finishLoad();
        });
    }

    private void finishLoad() {
        loading = false;
        enable(enabled);
        onReady.run();
    }

    boolean ready() { return !loading; }

    void enable(boolean value) {
        enabled = value;
        input.setEnabled(value && !loading);
        remember.setEnabled(value && !loading);
    }

    void visibility(ImageView toggle, Ui ui) {
        toggle.setOnClickListener(v -> {
            shown = !shown;
            input.setTransformationMethod(shown ? null : android.text.method.PasswordTransformationMethod.getInstance());
            input.setSelection(input.length());
            toggle.setImageDrawable(ui.icon(shown ? R.drawable.eye : R.drawable.hidden, Ui.SUB, 20));
            toggle.setContentDescription(shown ? "Скрыть пароль" : "Показать пароль");
        });
        eye = toggle;
    }

    void hide() {
        if (shown && eye != null) eye.performClick();
    }

    PasswordStore.Entry current() {
        return new PasswordStore.Entry(scope, input.getText().toString(), pin, remember.isChecked());
    }

    PasswordStore.Entry take() {
        PasswordStore.Entry entry = current();
        bind("");
        return entry;
    }
}
