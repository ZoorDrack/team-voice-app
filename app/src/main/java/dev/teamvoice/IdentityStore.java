package dev.teamvoice;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class IdentityStore {
    private static final String ALIAS = "TeamVoice.identity";
    private final SharedPreferences prefs;

    IdentityStore(Context context) {
        prefs = context.getSharedPreferences("identity", Context.MODE_PRIVATE);
    }

    static synchronized SecretKey key(String alias) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(alias)) return (SecretKey) store.getKey(alias, null);
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    synchronized JSONObject load() throws Exception {
        String saved = prefs.getString("data", null);
        if (saved == null) return replace("");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(ALIAS),
                new GCMParameterSpec(128, Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)));
        byte[] clear = cipher.doFinal(Base64.decode(saved, Base64.NO_WRAP));
        return new JSONObject(new String(clear, StandardCharsets.UTF_8));
    }

    synchronized void save(JSONObject identity) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(ALIAS));
        byte[] data = cipher.doFinal(identity.toString().getBytes(StandardCharsets.UTF_8));
        if (!prefs.edit().putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("data", Base64.encodeToString(data, Base64.NO_WRAP)).commit()) {
            throw new IllegalStateException("Не удалось сохранить идентификатор");
        }
    }

    private JSONObject replace(String data) throws Exception {
        String result = Bridge.identity(data);
        if (result == null) throw new IllegalArgumentException();
        JSONObject identity = new JSONObject(result);
        save(identity);
        return identity;
    }

    synchronized JSONObject readExport(InputStream in) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[1024];
        int n;
        while ((n = in.read(chunk)) != -1) {
            if (buffer.size() + n > 65536) throw new IllegalArgumentException();
            buffer.write(chunk, 0, n);
        }
        return replace(parseExport(buffer.toString("UTF-8")));
    }

    static String parseExport(String data) {
        if (data.length() > 65536) throw new IllegalArgumentException();
        String ini = data.replace("\ufeff", "").trim();
        Matcher match = Pattern.compile("(?im)^\\s*identity\\s*=\\s*\"?([A-Za-z0-9+/=]+)\"?\\s*$").matcher(ini);
        String key = match.find() ? match.group(1) : ini;
        if (!key.matches("[A-Za-z0-9+/=]{40,1024}")) throw new IllegalArgumentException();
        return key;
    }
}
