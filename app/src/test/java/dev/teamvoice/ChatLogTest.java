package dev.teamvoice;

import org.junit.Test;
import static org.junit.Assert.*;

public class ChatLogTest {
    @Test public void roomsAndServerDoNotShareHistoryOrDrafts() {
        ChatLog log = new ChatLog();
        log.receive(0, "A", "Общий");
        log.receive(31, "B", "Приватная комната");
        log.conversation(31).draft = "Черновик";
        assertEquals(1, log.conversation(0).unread);
        assertEquals("Общий", log.conversation(0).messages.get(0).text);
        assertEquals("", log.conversation(0).draft);
        assertEquals("Черновик", log.conversation(31).draft);
        assertEquals(0, log.conversation(32).messages.size());
        for (int i = 0; i < 250; i++) log.receive(31,"C","Строка " + i);
        assertEquals(200, log.conversation(31).messages.size());
        assertEquals("Строка 50", log.conversation(31).messages.get(0).text);
        log.clear();
        assertTrue(log.conversation(0).messages.isEmpty());
        assertEquals("", log.conversation(31).draft);
    }

    @Test public void confirmationsResolveOnlyMatchingSends() {
        ChatLog log = new ChatLog();
        long first = log.outgoing(1, "Тест комнаты");
        long second = log.outgoing(0, "Тест сервера");
        var room = log.conversation(1).messages.get(0);
        var server = log.conversation(0).messages.get(0);
        assertNull(room.error);
        assertNull(server.error);
        log.result(second, "Нет прав", false);
        assertTrue(server.failed());
        assertNull(room.error);
        log.result(first, "", false);
        log.result(first, "timeout", true);
        assertEquals("", room.error);
        assertEquals(0, log.conversation(1).unread);
        log.clear();
        long next = log.outgoing(1, "Заново");
        log.result(first, "timeout", true);
        assertNull(log.conversation(1).messages.get(0).error);
        log.result(next, "timeout", true);
        assertTrue(log.conversation(1).messages.get(0).failed());
        log.result(next, "", false);
        assertFalse(log.conversation(1).messages.get(0).failed());
    }

    @Test public void rejectsEmptyOrOversizeWithoutSplittingUnicode() {
        assertNotNull(ChatLog.validate("  \n "));
        assertNotNull(ChatLog.validate("x\0y"));
        assertNull(ChatLog.validate("Я".repeat(512)));
        assertNotNull(ChatLog.validate("Я".repeat(513)));
        assertNull(ChatLog.validate("🎧".repeat(256)));
        assertNotNull(ChatLog.validate("🎧".repeat(257)));
    }
}
