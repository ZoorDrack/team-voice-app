package dev.teamvoice;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Diffs only consecutive snapshots from a connected session. Never replay a roster as joins. */
final class SessionEvents {
    static final String ENABLED = "events", SELF = "events.self", MEMBERS = "events.members",
            ROOM = "events.room", SOUND = "events.sound";

    static final class Change {
        final String text;
        final boolean entering;
        Change(String text, boolean entering) { this.text = text; this.entering = entering; }
    }

    private static boolean same(Rooms.Peer a, Rooms.Peer b) {
        return a != null && b != null && a.db == b.db && a.uid.equals(b.uid);
    }

    static Change compare(Rooms previous, Rooms current, SharedPreferences prefs) {
        if (!prefs.getBoolean(ENABLED, true)) return null;
        if (previous == null || !previous.uid.equals(current.uid) || previous.me != current.me) {
            return prefs.getBoolean(SELF, true) ? new Change("Подключено к «" + current.server + "»", true) : null;
        }
        boolean moved = previous.room != current.room;
        if (moved && prefs.getBoolean(SELF, true)) {
            Rooms.Channel room = current.channels.get(current.room);
            if (room != null) return new Change("Вы в комнате «" + room.name + "»", true);
        }
        boolean members = prefs.getBoolean(MEMBERS, true);
        boolean room = !moved && prefs.getBoolean(ROOM, true);
        List<Change> changes = new ArrayList<>();
        for (Rooms.Peer peer : previous.peers.values()) {
            if (peer.id == previous.me) continue;
            Rooms.Peer now = current.peers.get(peer.id);
            if (!same(peer, now)) {
                if (members) changes.add(new Change(peer.name + " отключился от сервера", false));
            } else if (room && peer.channel == current.room && now.channel != current.room) {
                changes.add(new Change(peer.name + " вышел из вашей комнаты", false));
            }
        }
        for (Rooms.Peer peer : current.peers.values()) {
            if (peer.id == current.me) continue;
            Rooms.Peer before = previous.peers.get(peer.id);
            if (!same(before, peer)) {
                if (members) changes.add(new Change(peer.name + " подключился к серверу", true));
            } else if (room && peer.channel == current.room && before.channel != current.room) {
                changes.add(new Change(peer.name + " вошёл в вашу комнату", true));
            }
        }
        if (changes.isEmpty()) return null;
        if (changes.size() == 1) return changes.get(0);
        int joined = 0;
        for (Change c : changes) if (c.entering) joined++;
        return new Change("Вошли " + joined + "  ·  Вышли " + (changes.size() - joined), joined > 0);
    }
}
