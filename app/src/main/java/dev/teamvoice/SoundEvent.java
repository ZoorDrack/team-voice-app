package dev.teamvoice;

import java.util.LinkedHashSet;
import java.util.Set;

/** Stable preference IDs and matching names in the TeamSpeak desktop sound pack. */
enum SoundEvent {
    CONNECTED("Соединение", "Вы подключились к серверу", "connected"),
    DISCONNECTED("Соединение", "Вы отключились от сервера", "disconnected"),
    FAILED("Соединение", "Не удалось подключиться", "error"),
    LOST("Соединение", "Соединение потеряно", "connection_lost"),
    SERVER_IN("Соединение", "Вход на сервер в другую комнату", "mic_click_on"),
    SERVER_OUT("Соединение", "Выход с сервера из другой комнаты", "mic_click_off"),

    ROOM_IN("Комната", "Участник подключился к вашей комнате", "neutral_connection_connected_currentchannel"),
    ROOM_OUT("Комната", "Участник отключился от вашей комнаты", "neutral_connection_disconnected_currentchannel"),
    MOVED("Комната", "Вы сменили комнату", "channel_switched"),
    MOVED_IN("Комната", "Участник перешёл в вашу комнату", "neutral_switched_tocurrentchannel"),
    MOVED_OUT("Комната", "Участник покинул вашу комнату", "neutral_switched_awayfromcurrentchannel"),

    ROOM_MESSAGE("Сообщения", "Сообщение в комнате", "chat_message_inbound"),
    SERVER_MESSAGE("Сообщения", "Сообщение на сервере", "chat_message_inbound"),
    PRIVATE_MESSAGE("Сообщения", "Личное сообщение", "chat_message_inbound"),
    SENT("Сообщения", "Сообщение отправлено", "chat_message_outbound"),
    POKE("Сообщения", "Вас толкнули", "you_were_poked"),
    WHISPER("Сообщения", "Вам шепчут", "whisper_notify"),

    MIC_OFF("Статус", "Микрофон выключен", "mic_muted"),
    MIC_ON("Статус", "Микрофон включён", "mic_activated"),
    DEAF("Статус", "Прослушивание выключено", "sound_muted"),
    HEARING("Статус", "Прослушивание включено", "sound_resumed"),
    AWAY("Статус", "Вы отошли", "away_activated"),
    BACK("Статус", "Вы вернулись", "away_deactivated"),

    GROUP_ADDED("Права и запись", "Вам назначили серверную группу", "servergroup_assigned"),
    GROUP_REMOVED("Права и запись", "У вас сняли серверную группу", "servergroup_revoked"),
    GROUP_CHANGED("Права и запись", "Изменилась ваша группа комнаты", "channelgroup_changed"),
    RECORD_START("Права и запись", "В комнате началась запись", "neutral_recording_started_currentchannel"),
    RECORD_STOP("Права и запись", "В комнате завершилась запись", "neutral_recording_stopped_currentchannel"),
    RECORD_ACTIVE("Права и запись", "В комнате уже идёт запись", "neutral_recording_active_currentchannel");

    final String group, label, file;

    SoundEvent(String group, String label, String file) {
        this.group = group;
        this.label = label;
        this.file = file + ".wav";
    }

    boolean confirmsLocalStatus() {
        return switch (this) {
            case MIC_OFF, MIC_ON, DEAF, HEARING, AWAY, BACK -> true;
            default -> false;
        };
    }

    private static boolean same(Rooms.Peer a, Rooms.Peer b) {
        return a != null && b != null && a.db == b.db && a.uid.equals(b.uid);
    }

    static Set<SoundEvent> changes(Rooms before, Rooms now) {
        // Coalesce identical announcements in a burst, without merging distinct kinds of events.
        Set<SoundEvent> cues = new LinkedHashSet<>();
        boolean initial = before == null || !before.uid.equals(now.uid) || before.me != now.me;
        boolean moved = !initial && before.room != now.room;
        if (initial) cues.add(CONNECTED);
        else {
            if (moved) cues.add(MOVED);
            Rooms.Peer own = now.peers.get(now.me), old = before.peers.get(before.me);
            if (same(own, old) && own.away != old.away) cues.add(own.away ? AWAY : BACK);
            if (!before.groups.containsAll(now.groups)) cues.add(GROUP_ADDED);
            if (!now.groups.containsAll(before.groups)) cues.add(GROUP_REMOVED);
            if (!moved && before.channelGroup != now.channelGroup) cues.add(GROUP_CHANGED);
            for (var peer : before.peers.values()) {
                if (peer.id == before.me) continue;
                var current = now.peers.get(peer.id);
                if (!same(peer, current)) cues.add(peer.channel == before.room ? ROOM_OUT : SERVER_OUT);
                else if (!moved && peer.channel == now.room && current.channel != now.room) cues.add(MOVED_OUT);
            }
        }
        for (var peer : now.peers.values()) {
            if (peer.id == now.me) continue;
            var old = initial ? null : before.peers.get(peer.id);
            boolean known = same(old, peer);
            boolean here = peer.channel == now.room;
            if (!initial && !known) cues.add(here ? ROOM_IN : SERVER_IN);
            if (!here) continue;
            if (!moved && known && old.channel != now.room) cues.add(MOVED_IN);
            if (moved || !known || old.channel != now.room) {
                if (peer.recording) cues.add(RECORD_ACTIVE);
            } else if (old.recording != peer.recording) cues.add(peer.recording ? RECORD_START : RECORD_STOP);
        }
        return cues;
    }
}
