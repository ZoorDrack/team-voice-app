package dev.teamvoice;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Session memory on the service's main thread. Zero is reserved for the server chat. */
final class ChatLog {
    static final long SERVER = 0;
    static final int LIMIT = 1024;
    static final int MAX_MESSAGES = 200;
    private static final int MAX_ROOMS = 16;

    static final class Message {
        final long serial, time;
        final String author, text, uid;
        boolean unread;
        // null while awaiting the TS command result, empty on success.
        String error;

        Message(long serial, String author, String text) {
            this(serial, author, text, System.currentTimeMillis(), "");
        }

        private Message(long serial, String author, String text, long time, String uid) {
            this.serial = serial;
            this.uid = uid;
            this.author = author;
            this.text = text;
            this.time = time;
            error = serial > 0 ? null : "";
        }

        static Message saved(boolean mine, String author, String text, long time) {
            return saved(mine, author, text, time, "");
        }

        static Message saved(boolean mine, String author, String text, long time, String uid) {
            return new Message(mine ? -1 : 0, mine ? "Вы" : author, text, time, uid);
        }

        boolean mine() { return serial != 0; }
        boolean failed() { return error != null && !error.isEmpty(); }
    }

    static final class Conversation {
        final long channel;
        final List<Message> messages = new ArrayList<>();
        String draft = "";
        String scope;
        String bot = "";
        String status = "";
        boolean synced;
        boolean loading;
        List<Message> queuedHistory;
        Runnable save = () -> {};
        int unread, revision;

        Conversation(long channel) { this.channel = channel; }

        void add(Message message) {
            if (messages.size() == MAX_MESSAGES && messages.remove(0).unread) unread--;
            messages.add(message);
            if (!message.mine()) {
                message.unread = true;
                unread++;
            }
            revision++;
        }

        void markRead() {
            for (Message message : messages) message.unread = false;
            unread = 0;
        }
    }

    private final LinkedHashMap<Long, Conversation> rooms = new LinkedHashMap<>(16, .75f, true);
    private Conversation server = new Conversation(SERVER);
    private Set<String> blocked = java.util.Collections.emptySet();
    private long serial;
    int revision;

    void filter(Set<String> ids) {
        if (blocked.equals(ids)) return;
        blocked = ids;
        var all = new ArrayList<>(rooms.values());
        all.add(server);
        for (Conversation chat : all) {
            for (Message m : chat.messages) if (m.unread && hidden(m)) {
                m.unread = false;
                chat.unread--;
            }
            chat.revision++;
        }
        revision++;
    }

    boolean hidden(Message m) { return !m.mine() && blocked.contains(m.uid); }
    boolean unknownArchiveAuthor(Message m) {
        return !blocked.isEmpty() && !m.mine() && m.uid.isEmpty();
    }

    Conversation conversation(long channel) {
        if (channel == SERVER) return server;
        Conversation room = rooms.computeIfAbsent(channel, Conversation::new);
        if (rooms.size() > MAX_ROOMS) rooms.remove(rooms.keySet().iterator().next());
        return room;
    }

    Conversation bind(long channel, String scope) {
        Conversation chat = conversation(channel);
        if (scope.equals(chat.scope)) return null;
        if (chat.scope != null) {
            chat = new Conversation(channel);
            if (channel == SERVER) server = chat;
            else rooms.put(channel, chat);
            revision++;
        }
        chat.scope = scope;
        return chat;
    }

    void restore(Conversation chat, List<Message> previous) {
        // These are strictly earlier sessions. Never fold two genuine repetitions.
        int first = Math.max(0, previous.size() + chat.messages.size() - MAX_MESSAGES);
        chat.messages.addAll(0, previous.subList(first, previous.size()));
        chat.loading = false;
        if (chat.queuedHistory != null) {
            merge(chat, chat.queuedHistory);
            chat.queuedHistory = null;
        }
        chat.revision++;
        revision++;
    }

    static String validate(String text) {
        if (text.trim().isEmpty()) return "Введите сообщение";
        if (text.indexOf(0) >= 0) return "Недопустимый символ";
        if (text.getBytes(StandardCharsets.UTF_8).length > LIMIT) return "Сообщение длиннее 1024 байт";
        return null;
    }

    void receive(long channel, String author, String text) {
        receive(channel, author, text, "");
    }

    void receive(long channel, String author, String text, String uid) {
        if (blocked.contains(uid)) return;
        Conversation chat = conversation(channel);
        chat.add(new Message(0, author, text, System.currentTimeMillis(), uid));
        chat.save.run();
        revision++;
    }

    // A TeamSpeak text event has no message ID or server timestamp. Pair overlapping
    // copies one-to-one, so a repeated line from the same person stays repeated.
    void merge(Conversation chat, List<Message> history) {
        if (chat.loading) {
            chat.queuedHistory = history;
            return;
        }
        boolean[] used = new boolean[chat.messages.size()];
        List<Message> added = new ArrayList<>();
        for (Message old : history) {
            if (hidden(old) || unknownArchiveAuthor(old)) continue;
            int match = -1;
            long best = 30_001;
            for (int i = 0; i < used.length; i++) {
                Message local = chat.messages.get(i);
                long delta = Math.abs(local.time - old.time);
                if (!used[i] && delta < best && !local.failed() && local.mine() == old.mine()
                        && (old.uid.isEmpty() || local.uid.isEmpty() || old.uid.equals(local.uid))
                        && local.author.equals(old.author) && local.text.equals(old.text)) {
                    match = i;
                    best = delta;
                }
            }
            if (match < 0) added.add(old);
            else used[match] = true;
        }
        if (added.isEmpty()) return;
        chat.messages.addAll(added);
        chat.messages.sort(Comparator.comparingLong(m -> m.time));
        if (chat.messages.size() > MAX_MESSAGES) {
            var expired = chat.messages.subList(0, chat.messages.size() - MAX_MESSAGES);
            for (var m : expired) if (m.unread) chat.unread--;
            expired.clear();
        }
        chat.revision++;
        revision++;
        chat.save.run();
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
            if (error.isEmpty()) chat.save.run();
            chat.revision++;
            revision++;
            return true;
        }
        return false;
    }

    void clear() {
        blocked = java.util.Collections.emptySet();
        rooms.clear();
        server = new Conversation(SERVER);
        // Keep serials unique across sessions so old timeouts cannot affect a new send.
        revision++;
    }
}
