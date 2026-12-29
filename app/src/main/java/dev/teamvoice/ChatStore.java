package dev.teamvoice;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;

/** One authenticated snapshot per server, identity and conversation. IO never runs on the audio thread. */
final class ChatStore {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PasswordStore.KeySource keys;
    private final File folder;
    private final SharedPreferences bots;

    ChatStore(Context context) {
        this(context, () -> IdentityStore.key("TeamVoice.chats"));
    }

    ChatStore(Context context, PasswordStore.KeySource keys) {
        this.keys = keys;
        folder = new File(context.getNoBackupFilesDir(), "chats");
        bots = context.getSharedPreferences("history", Context.MODE_PRIVATE);
    }

    private static String hash(String key) {
        try {
            byte[] data = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    static String scope(String endpoint, String identity, Rooms rooms, long channel) {
        if (identity.isEmpty() || rooms.uid.isEmpty()) return null;
        Rooms.Channel current = rooms.channels.get(channel);
        if (channel != 0 && current == null) return null;
        String chat = channel == 0 ? "server:" + rooms.uid : rooms.scope(current);
        return hash(endpoint) + "." + hash(identity + ":" + chat);
    }

    String bot(String scope) { return bots.getString(scope, ""); }

    void setBot(String scope, String uid) {
        if (uid.isEmpty()) bots.edit().remove(scope).apply();
        else bots.edit().putString(scope, uid).apply();
    }

    void forget(String endpoint) {
        String prefix = hash(endpoint) + ".";
        var edit = bots.edit();
        for (String key : bots.getAll().keySet()) if (key.startsWith(prefix)) edit.remove(key);
        edit.apply();
        IO.execute(() -> {
            File[] files = folder.listFiles(f -> f.getName().startsWith(prefix));
            if (files != null) for (File file : files) file.delete();
        });
    }

    void bind(ChatLog log, long channel, String scope, Runnable loaded, Runnable error) {
        if (scope == null) return;
        ChatLog.Conversation chat = log.bind(channel, scope);
        if (chat == null) return;
        chat.bot = bot(scope);
        chat.loading = true;
        IO.execute(() -> {
            try {
                List<ChatLog.Message> saved = read(scope);
                main.post(() -> {
                    boolean changed = !chat.messages.isEmpty() || chat.queuedHistory != null;
                    log.restore(chat, saved);
                    chat.save = () -> {
                        List<ChatLog.Message> snapshot = new ArrayList<>();
                        for (var m : chat.messages) if ("".equals(m.error)) snapshot.add(m);
                        IO.execute(() -> {
                            try { write(scope, snapshot); }
                            catch (Exception e) { main.post(error); }
                        });
                    };
                    if (changed) chat.save.run();
                    loaded.run();
                });
            } catch (Exception e) {
                main.post(() -> {
                    log.restore(chat, new ArrayList<>());
                    loaded.run();
                    error.run();
                });
            }
        });
    }

    static List<ChatLog.Message> parse(byte[] bytes, int limit) throws Exception {
        JSONArray array = new JSONArray(new String(bytes, StandardCharsets.UTF_8));
        if (array.length() > limit) throw new IllegalArgumentException();
        List<ChatLog.Message> result = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject row = array.getJSONObject(i);
            String author = row.getString("author"), text = row.getString("text");
            long time = row.getLong("time");
            if (author.length() > 256 || text.length() > 4096 || time <= 0 || time > 253402300799999L)
                throw new IllegalArgumentException();
            String uid = row.isNull("uid") ? "" : row.optString("uid");
            if (uid.length() > 128) throw new IllegalArgumentException();
            result.add(ChatLog.Message.saved(row.getBoolean("mine"), author, text, time, uid));
        }
        return result;
    }

    List<ChatLog.Message> read(String scope) throws Exception {
        AtomicFile file = new AtomicFile(new File(folder, scope));
        if (!file.getBaseFile().exists() && !new File(folder, scope + ".bak").exists()) return new ArrayList<>();
        byte[] raw = file.readFully();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, keys.get(), new GCMParameterSpec(128, raw, 0, 12));
        cipher.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
        return parse(cipher.doFinal(raw, 12, raw.length - 12), ChatLog.MAX_MESSAGES);
    }

    void write(String scope, List<ChatLog.Message> messages) throws Exception {
        JSONArray rows = new JSONArray();
        for (var m : messages) {
            rows.put(new JSONObject().put("mine", m.mine()).put("time", m.time)
                    .put("uid", m.uid).put("author", m.author).put("text", m.text));
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, keys.get());
        cipher.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
        byte[] data = cipher.doFinal(rows.toString().getBytes(StandardCharsets.UTF_8));
        AtomicFile file = new AtomicFile(new File(folder, scope));
        FileOutputStream out = file.startWrite();
        try {
            out.write(cipher.getIV());
            out.write(data);
            file.finishWrite(out);
        } catch (Exception e) {
            file.failWrite(out);
            throw e;
        }
        File[] files = folder.listFiles(File::isFile);
        if (files != null && files.length > 128) {
            Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            for (int i = 128; i < files.length; i++) files[i].delete();
        }
    }
}
