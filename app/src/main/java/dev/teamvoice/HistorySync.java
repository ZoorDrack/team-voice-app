package dev.teamvoice;

import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

/** TeamVoice History uses private text frames. A nonce ties a response to one open chat. */
final class HistorySync {
    private static final String PREFIX = "!tvh1 ";
    private final Map<Long, Request> pending = new HashMap<>();
    private final ChatLog log;

    private static final class Request {
        final String token = UUID.randomUUID().toString().replace("-", "");
        final ChatLog.Conversation chat;
        final String bot;
        long expires = SystemClock.elapsedRealtime() + 150_000;
        int count, index;
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        Request(ChatLog.Conversation chat) {
            this.chat = chat;
            bot = chat.bot;
        }
    }

    HistorySync(ChatLog log) { this.log = log; }

    static boolean validUid(String uid) {
        try {
            byte[] raw = Base64.getDecoder().decode(uid);
            return (raw.length == 20 || raw.length == 32) && Base64.getEncoder().encodeToString(raw).equals(uid);
        } catch (IllegalArgumentException ex) { return false; }
    }

    private void status(ChatLog.Conversation chat, String text) {
        chat.status = text;
        log.revision++;
    }

    void reset() { pending.clear(); }

    void cancel(ChatLog.Conversation chat) {
        pending.remove(chat.channel);
        chat.synced = false;
        status(chat, "");
    }

    void tick() {
        long now = SystemClock.elapsedRealtime();
        pending.values().removeIf(r -> {
            if (r.expires > now) return false;
            status(r.chat, "Архив не ответил. Проверьте UID и права на личные сообщения.");
            return true;
        });
    }

    void start(Rooms rooms, ChatLog.Conversation chat, BiConsumer<Rooms.Peer, String> send) {
        if (chat == null || chat.bot.isEmpty() || chat.synced || pending.containsKey(chat.channel)
                || (chat.channel != 0 && chat.channel != rooms.room)) return;
        for (Rooms.Peer peer : rooms.peers.values()) {
            if (peer.id == rooms.me || !chat.bot.equals(peer.uid) || peer.db == 0
                    || (chat.channel != 0 && peer.channel != chat.channel)) continue;
            Request job = new Request(chat);
            pending.put(chat.channel, job);
            status(chat, "Загрузка истории…");
            send.accept(peer, PREFIX + job.token + " " + chat.channel);
            return;
        }
        status(chat, "Бот архива недоступен. Проверьте его UID и комнату.");
    }

    boolean accept(Rooms rooms, String uid, String message) {
        if (!message.startsWith(PREFIX)) return false;
        if (rooms == null || message.length() > 1024) return true;
        String[] parts = message.split(" ", 5);
        if (parts.length != 5) return true;
        Request job = null;
        for (Request r : pending.values()) {
            if (r.token.equals(parts[1]) && r.bot.equals(uid)) job = r;
        }
        if (job == null) return true;
        ChatLog.Conversation chat = job.chat;
        if ((chat.channel != 0 && chat.channel != rooms.room) || chat != log.conversation(chat.channel)) {
            pending.remove(chat.channel);
            return true;
        }
        try {
            int index = Integer.parseInt(parts[2]), count = Integer.parseInt(parts[3]);
            if (count < 1 || count > 128 || index != job.index || (index > 0 && job.count != count)
                    || parts[4].length() > 900) throw new IllegalArgumentException();
            job.count = count;
            job.data.write(Base64.getUrlDecoder().decode(parts[4]));
            if (++job.index < count) {
                job.expires = SystemClock.elapsedRealtime() + 20_000;
                return true;
            }
            var rows = ChatStore.parse(job.data.toByteArray(), 50);
            log.merge(chat, rows);
            chat.synced = true;
            status(chat, rows.stream().anyMatch(log::unknownArchiveAuthor)
                    ? "Часть архива скрыта. Для фильтрации по автору обновите TeamVoice History." : "");
        } catch (Exception e) {
            status(chat, "Не удалось получить историю целиком. Повторите запрос.");
        }
        pending.remove(chat.channel);
        return true;
    }
}
