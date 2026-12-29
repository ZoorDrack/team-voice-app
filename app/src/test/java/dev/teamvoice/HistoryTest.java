package dev.teamvoice;

import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.Shadows;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.crypto.KeyGenerator;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class HistoryTest {
    private static final String BOT = Base64.getEncoder().encodeToString(new byte[32]);

    private static Rooms rooms() throws Exception {
        return new Rooms(new JSONObject("""
                {"uid":"uid1","name":"Server","me":1,"room":2,"canTalk":true,
                "channels":[{"id":2,"parent":0,"order":0,"name":"A","locked":false,"codec":"OpusVoice","guid":"abc"}],
                "clients":[{"id":2,"db":20,"channel":2,"name":"bot","muted":true,"deaf":true,"away":false,
                            "uid":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}]}
                """));
    }

    private static void await(BooleanSupplier done) throws Exception {
        for (int i = 0; i < 250 && !done.getAsBoolean(); i++) {
            Thread.sleep(10);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        assertTrue(done.getAsBoolean());
    }

    @Test public void encryptedHistorySurvivesReconnectionWithoutDraftsOrFailedMessages() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var key = KeyGenerator.getInstance("AES").generateKey();
        var store = new ChatStore(app, () -> key);
        var log = new ChatLog();
        var state = rooms();
        String scope = ChatStore.scope("host", "person", state, 2);
        assertNotEquals(scope, ChatStore.scope("host", "person", state, 0));
        assertNotEquals(scope, ChatStore.scope("host", "other", state, 2));
        assertNotEquals(scope, ChatStore.scope("host2", "person", state, 2));
        store.setBot(scope, BOT);
        store.bind(log, 2, scope, () -> {}, () -> fail("storage"));
        log.receive(2, "Кирилл", "local-message", "stable-id");
        var chat = log.conversation(2);
        await(() -> !chat.loading);
        log.result(log.outgoing(2, "Успех"), "", false);
        log.result(log.outgoing(2, "Ошибка"), "Нет прав", false);
        log.outgoing(2, "Отправка");
        chat.draft = "Не сохранять";
        log.clear();
        var fresh = new ChatLog();
        var reopened = new ChatStore(app, () -> key);
        reopened.bind(fresh, 2, scope, () -> {}, () -> fail("reload"));
        fresh.receive(2, "Кирилл", "Новое");
        var loaded = fresh.conversation(2);
        await(() -> !loaded.loading);
        assertEquals(BOT, loaded.bot);
        assertEquals("", loaded.draft);
        assertEquals(1, loaded.unread);
        assertEquals(3, loaded.messages.size());
        assertEquals("local-message", loaded.messages.get(0).text);
        assertEquals("stable-id", loaded.messages.get(0).uid);
        fresh.filter(java.util.Set.of("stable-id"));
        assertTrue(fresh.hidden(loaded.messages.get(0)));
        assertFalse(fresh.hidden(loaded.messages.get(2)));
        assertTrue(loaded.messages.get(1).mine());
        assertEquals("Новое", loaded.messages.get(2).text);
        File file = new File(new File(app.getNoBackupFilesDir(), "chats"), scope);
        assertFalse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).contains("local-message"));
        reopened.forget("host");
        await(() -> !file.exists());
        assertEquals("", reopened.bot(scope));
    }

    @Test public void onlyAcceptCompleteArchiveFromSelectedUidAndActiveRequest() throws Exception {
        var log = new ChatLog();
        var state = rooms();
        var chat = log.conversation(2);
        chat.bot = BOT;
        assertTrue(HistorySync.validUid(BOT));
        assertFalse(HistorySync.validUid("not a uid"));
        var sync = new HistorySync(log);
        String[] outgoing = {""};
        sync.start(state, chat, (peer, text) -> outgoing[0] = text);
        assertTrue(outgoing[0].endsWith(" 2"));
        String header = "!tvh1 " + outgoing[0].split(" ")[1];
        String line = "До подключения 🎧";
        var row = new JSONObject().put("text", line).put("time", 1234567L)
                .put("author", "Кирилл").put("mine", false);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(
                new JSONArray().put(row).toString().getBytes(StandardCharsets.UTF_8));
        String first = header + " 0 2 " + encoded.substring(0, 40);
        String last = header + " 1 2 " + encoded.substring(40);
        assertFalse(sync.accept(state, BOT, "Личное сообщение"));
        sync.accept(state, "wrong", first);
        sync.accept(state, BOT, first);
        assertTrue(chat.messages.isEmpty());
        sync.accept(state, BOT, last);
        assertTrue(chat.synced);
        assertEquals(line, chat.messages.get(0).text);
        assertTrue(log.conversation(0).messages.isEmpty());
        assertEquals(0, chat.unread);
        sync.accept(state, BOT, first);
        sync.accept(state, BOT, last);
        assertEquals(1, chat.messages.size());
        sync.cancel(chat);
        sync.start(state, chat, (peer, text) -> outgoing[0] = text);
        sync.accept(state, BOT, "!tvh1 " + outgoing[0].split(" ")[1] + " 0 999 " + encoded);
        assertFalse(chat.synced);
        assertEquals(1, chat.messages.size());
        assertFalse(chat.status.isEmpty());
    }

    @Test public void overlappingRemoteAndLocalHistoryKeepRealRepetitions() {
        var log = new ChatLog();
        var chat = log.conversation(7);
        var old = ChatLog.Message.saved(false, "А", "Тест", 1234567L);
        var repeat = ChatLog.Message.saved(false, "А", "Тест", 1234578L);
        chat.loading = true;
        log.merge(chat, List.of(old, repeat));
        log.restore(chat, List.of(old));
        assertEquals(2, chat.messages.size());
        log.merge(chat, List.of(old, repeat));
        assertEquals(2, chat.messages.size());
        assertEquals(0, chat.unread);
    }
}
