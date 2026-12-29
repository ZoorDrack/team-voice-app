package dev.teamvoice;

import android.Manifest;
import android.app.NotificationManager;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayDeque;
import java.util.List;

import static dev.teamvoice.BlockList.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class BlockListTest {
    private static Rooms state(String server, String name, int number) throws Exception {
        var state = new JSONObject("""
                {"name":"Орбита","me":1,"room":7,"canTalk":true,
                "channels":[],"clients":[
                  {"uid":"author","db":121,"channel":7,"muted":false,"deaf":false,"away":false},
                  {"uid":"other","id":9,"name":"Лиса","db":122,"channel":7,"muted":false,"deaf":false,"away":false}]}
                """);
        state.getJSONArray("clients").getJSONObject(0).put("name", name).put("id", number);
        return new Rooms(state.put("uid", server));
    }

    private static VoiceService client() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var service = new VoiceService();
        service.rooms = state("one", "Лиса", 2);
        service.chats.filter(service.blocks(app).messageIds("one"));
        ReflectionHelpers.setField(service, "alerts", new CallAlerts(app));
        return service;
    }

    private static void deliver(VoiceService service, JSONObject event) {
        ReflectionHelpers.callInstanceMethod(service, "event",
                ReflectionHelpers.ClassParameter.from(JSONObject.class, event));
    }

    private static JSONObject event(String type) throws Exception {
        return new JSONObject().put("type", type).put("channel", 7).put("server", "one")
                .put("uid", "author").put("from", "Лиса").put("text", "Проверка").put("poke", false);
    }

    @Test public void stableKeySurvivesRejoinAndDoesNotFollowNicknameOrConnectionNumber() throws Exception {
        var service = client();
        var entry = Entry.from(service.rooms, service.rooms.peers.get(2));
        assertTrue(service.changeBlock(entry, VOICE | POKES));
        var stored = new BlockList(RuntimeEnvironment.getApplication());
        var next = state("one", "Сова", 4);
        assertEquals(VOICE | POKES, stored.mask(Entry.from(next, next.peers.get(4)).key));
        assertEquals(VOICE, stored.audio().getInt(entry.key));
        assertFalse(stored.blocked("two", "author", POKES));
        assertFalse(stored.blocked("one", "other", POKES));
        assertEquals(0, stored.mask(Entry.from(next, next.peers.get(9)).key));
        service.rooms = null;
        assertTrue(service.changeBlock(stored.entries().get(0), 0));
        assertTrue(stored.entries().isEmpty());
        assertEquals(0, stored.audio().length());
    }

    @Test public void blockedEventsNeverReachChatUnreadNotificationsOrDeferredNotices() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        var notifications = shadowOf(app.getSystemService(NotificationManager.class));
        var service = client();
        var entry = Entry.from(service.rooms, service.rooms.peers.get(2));
        service.changeBlock(entry, ALL);
        service = client();
        ArrayDeque<String> missed = ReflectionHelpers.getField(service, "missed");
        deliver(service, event("chat"));
        deliver(service, event("chat").put("channel", 0));
        deliver(service, event("message"));
        deliver(service, event("message").put("poke", true));
        deliver(service, event("speakers").put("ids", new JSONArray("[2,-2,9,-9]")));
        assertEquals(java.util.Set.of(9, -9), service.speakers);
        assertTrue(missed.isEmpty());
        for (long channel : new long[]{0, 7}) {
            assertEquals(0, service.chats.conversation(channel).unread);
            assertTrue(service.chats.conversation(channel).messages.isEmpty());
        }
        for (int id : new int[]{CallAlerts.POKE, CallAlerts.ROOM, CallAlerts.SERVER})
            assertNull(notifications.getNotification(id));
        deliver(service, event("chat").put("uid", "other"));
        assertNotNull(notifications.getNotification(CallAlerts.ROOM));
        assertEquals(1, service.chats.conversation(7).unread);
        service.changeBlock(entry, MESSAGES | WHISPER);
        deliver(service, event("message").put("poke", true));
        deliver(service, event("message"));
        deliver(service, event("speakers").put("ids", new JSONArray("[2,-2]")));
        assertEquals(java.util.Set.of(2), service.speakers);
        assertEquals(1, missed.size());
        assertNotNull(notifications.getNotification(CallAlerts.POKE));
        service.changeBlock(entry, POKES);
        deliver(service, event("message").put("poke", true));
        deliver(service, event("message"));
        assertEquals(2, missed.size());
        deliver(service, event("chat").put("channel", 0));
        assertEquals(1, service.chats.conversation(0).unread);
        assertNotNull(notifications.getNotification(CallAlerts.SERVER));
        service.changeBlock(entry, 0);
        deliver(service, event("message").put("poke", true));
        assertEquals(3, missed.size());
    }

    @Test public void historyDoesNotBypassRulesOrDependOnNickname() throws Exception {
        var service = client();
        var entry = Entry.from(service.rooms, service.rooms.peers.get(2));
        var log = service.chats;
        var chat = log.conversation(7);
        deliver(service, event("chat"));
        deliver(service, event("chat").put("uid", "other"));
        assertEquals(2, chat.unread);
        service.changeBlock(entry, MESSAGES);
        assertTrue(log.hidden(chat.messages.get(0)));
        assertFalse(log.hidden(chat.messages.get(1)));
        assertEquals(1, chat.unread);
        var archive = List.of(ChatLog.Message.saved(false, "Сова", "Запрещено", 1, "author"),
                ChatLog.Message.saved(false, "Лиса", "Разрешено", 2, "other"),
                ChatLog.Message.saved(false, "Старый бот", "Нет UID", 3),
                ChatLog.Message.saved(true, "Я", "Отправлено", 4));
        chat.loading = true;
        log.merge(chat, archive);
        log.restore(chat, List.of());
        assertEquals(4, chat.messages.size());
        assertEquals("Разрешено", chat.messages.get(0).text);
        assertTrue(chat.messages.get(1).mine());
        service.changeBlock(entry, 0);
        assertFalse(log.hidden(chat.messages.get(2)));
        assertEquals(1, chat.unread);
    }
}
