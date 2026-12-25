package dev.teamvoice;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Keystore operations and preference commits run serially, outside the UI and audio threads. */
final class PasswordStore {
    interface KeySource { SecretKey get() throws Exception; }

    static final class Entry {
        final String scope, password, pin;
        final boolean remember;
        Entry(String scope, String password, String pin, boolean remember) {
            this.scope = scope;
            this.password = password;
            this.pin = pin;
            this.remember = remember;
        }
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;
    private final KeySource keys;

    PasswordStore(Context context) {
        this(context, () -> IdentityStore.key("TeamVoice.passwords"));
    }

    PasswordStore(Context context, KeySource source) {
        prefs = context.getSharedPreferences("passwords", Context.MODE_PRIVATE);
        keys = source;
    }

    void load(String scope, Consumer<Entry> result, Runnable error) {
        Handler main = new Handler(Looper.getMainLooper());
        IO.execute(() -> {
            try {
                Entry entry = read(scope);
                main.post(() -> result.accept(entry));
            } catch (Exception e) { main.post(error); }
        });
    }

    void save(Entry entry, String serverUid, Runnable error) {
        IO.execute(() -> {
            try { write(entry, serverUid); }
            catch (Exception e) { new Handler(Looper.getMainLooper()).post(error); }
        });
    }

    void forget(String scope) {
        IO.execute(() -> prefs.edit().remove(scope).apply());
    }

    Entry read(String scope) throws Exception {
        String saved = prefs.getString(scope, null);
        if (saved == null) return null;
        JSONObject blob = new JSONObject(saved);
        byte[] iv = Base64.decode(blob.getString("iv"), Base64.NO_WRAP);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, keys.get(), new GCMParameterSpec(128, iv));
        cipher.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
        byte[] plaintext = cipher.doFinal(Base64.decode(blob.getString("data"), Base64.NO_WRAP));
        JSONObject value = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
        return new Entry(scope, value.getString("password"), value.getString("uid"), true);
    }

    void write(Entry entry, String serverUid) throws Exception {
        if (!entry.remember || entry.password.isEmpty()) return;
        if (serverUid.isEmpty() || (!entry.pin.isEmpty() && !entry.pin.equals(serverUid))) {
            throw new GeneralSecurityException("Server identity changed");
        }
        if (!prefs.edit().putString(entry.scope, encrypt(entry, serverUid)).commit()) {
            throw new IllegalStateException("Cannot persist password");
        }
    }

    private String encrypt(Entry entry, String serverUid) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, keys.get());
        cipher.updateAAD(entry.scope.getBytes(StandardCharsets.UTF_8));
        JSONObject value = new JSONObject().put("password", entry.password).put("uid", serverUid);
        byte[] data = cipher.doFinal(value.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject blob = new JSONObject().put("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .put("data", Base64.encodeToString(data, Base64.NO_WRAP));
        return blob.toString();
    }

    private Entry loadOrEmpty(String key) throws Exception {
        Entry value = key.isEmpty() ? null : read(key);
        return value != null ? value : new Entry(key, "", "", false);
    }

    void open(ServerBook.Profile profile, Consumer<Login> result, Runnable error) {
        Handler main = new Handler(Looper.getMainLooper());
        IO.execute(() -> {
            try {
                Login login = new Login(profile, loadOrEmpty(profile.key()), loadOrEmpty(profile.roomKey()));
                main.post(() -> result.accept(login));
            } catch (Exception e) { main.post(error); }
        });
    }

    // Explicit bookmark saves may precede the first connection. A verified pin is
    // retained across edits, and added to new credentials after the first login.
    void editProfile(ServerBook.Profile before, Login after, Runnable success, Runnable error) {
        Handler main = new Handler(Looper.getMainLooper());
        IO.execute(() -> {
            try {
                var edit = prefs.edit();
                if (before != null) {
                    edit.remove(before.key());
                    if (!before.roomKey().isEmpty()) edit.remove(before.roomKey());
                }
                if (after != null) {
                    if (!after.matches()) throw new GeneralSecurityException();
                    for (Entry entry : new Entry[]{after.server, after.channel}) {
                        if (entry.scope.isEmpty()) continue;
                        if (entry.remember && !entry.password.isEmpty()) {
                            edit.putString(entry.scope, encrypt(entry, after.pin()));
                        } else edit.remove(entry.scope);
                    }
                }
                if (!edit.commit()) throw new IllegalStateException();
                main.post(success);
            } catch (Exception e) { main.post(error); }
        });
    }
}
