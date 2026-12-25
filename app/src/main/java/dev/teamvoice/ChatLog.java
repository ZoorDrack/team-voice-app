package dev.teamvoice;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Session memory on the service's main thread. Zero is reserved for the server chat. */
final class ChatLog {
    static final long SERVER = 0;
    static final int LIMIT = 1024;
    private static final int MAX_MESSAGES = 200;
    private static final int MAX_ROOMS = 16;

    static final class Message {
        final long serial, time;
        final String author, text;
        // null while awaiting the TS command result, empty on success.
        String error;

        Message(long serial, String author, String text) {
            this.serial = serial;
            this.author = author;
            this.text = text;
            time = System.currentTimeMillis();
            error = serial == 0 ? "" : null;
        }

        boolean mine() { return serial != 0; }
        boolean failed() { return error != null && !error.isEmpty(); }
    }

    static final class Conversation {
        final long channel;
        final List<Message> messages = new ArrayList<>();
        String draft = "";
        int unread, revision;

        Conversation(long channel) { this.channel = channel; }

        void add(Message message) {
            if (messages.size() == MAX_MESSAGES) messages.remove(0);
            messages.add(message);
            if (!message.mine()) unread = Math.min(unread + 1, messages.size());
            revision++;
        }
    }

    private final LinkedHashMap<Long, Conversation> rooms = new LinkedHashMap<>(16, .75f, true);
    private Conversation server = new Conversation(SERVER);
    private long serial;
    int revision;

    Conversation conversation(long channel) {
        if (channel == SERVER) return server;
        Conversation room = rooms.computeIfAbsent(channel, Conversation::new);
        if (rooms.size() > MAX_ROOMS) rooms.remove(rooms.keySet().iterator().next());
        return room;
    }

    static String validate(String text) {
        if (text.trim().isEmpty()) return "Введите сообщение";
        if (text.indexOf(0) >= 0) return "Недопустимый символ";
        if (text.getBytes(StandardCharsets.UTF_8).length > LIMIT) return "Сообщение длиннее 1024 байт";
        return null;
    }

    void receive(long channel, String author, String text) {
        conversation(channel).add(new Message(0, author, text));
        revision++;
    }

    long outgoing(long channel, String text) {
        Conversation chat = conversation(channel);
        chat.add(new Message(++serial, "Вы", text));
        chat.draft = "";
        revision++;
        return serial;
    }

    void result(long token, String error, boolean timeout) {
        if (token <= 0) return;
        if (resolve(server, token, error, timeout)) return;
        for (Conversation chat : rooms.values()) if (resolve(chat, token, error, timeout)) return;
    }

    private boolean resolve(Conversation chat, long token, String error, boolean timeout) {
        for (int i = chat.messages.size() - 1; i >= 0; i--) {
            Message m = chat.messages.get(i);
            if (m.serial != token) continue;
            if (timeout && m.error != null) return true;
            m.error = error;
            chat.revision++;
            revision++;
            return true;
        }
        return false;
    }

    void clear() {
        rooms.clear();
        server = new Conversation(SERVER);
        // Keep serials unique across sessions so old timeouts cannot affect a new send.
        revision++;
    }
}
